"""Series autopilot: recognise episodes in titles and find what to watch next.

  "Sultan Achour S1 EP3 | عاشور العاشر الموسم 1 الحلقة 3"  -> season 1, episode 3
  "Bluey - Season 2 Episode 14"                            -> season 2, episode 14
  "Les Rois Maudits - Partie 2", "Ep. 7", "الحلقة ١٢" ...  ("#12" alone is not trusted: mixes use it too)

A series is identified by its title with the episode markers removed, plus the channel.
From a profile's history the server knows, per series, the last episode watched and whether
it was finished; then either "continue where you stopped" or "next episode" is offered, the
next one being found in the channel's latest videos or by a targeted search.
"""

from __future__ import annotations

import re
import threading
import time
from typing import Any, Callable

_ARABIC_DIGITS = str.maketrans("٠١٢٣٤٥٦٧٨٩", "0123456789")
_NUM = r"(\d{1,4})"

# (pattern, has season group). Order matters: most specific first.
_PATTERNS = [
    (re.compile(r"\bs(?:eason|aison)?\s*" + _NUM + r"\s*[,.:\-|–—/]*\s*(?:e|ep|ép|episode|épisode)\.?\s*" + _NUM + r"\b", re.I), True),
    (re.compile(r"(?:الموسم|موسم)\s*" + _NUM + r".{0,12}?(?:الحلقة|حلقة)\s*" + _NUM), True),
    (re.compile(r"\b(?:episode|épisode|ep|épi)\.?\s*#?\s*" + _NUM + r"\b", re.I), False),
    (re.compile(r"(?:الحلقة|حلقة)\s*" + _NUM), False),
    (re.compile(r"\b(?:part|partie|parte|chapter|chapitre)\s*" + _NUM + r"\b", re.I), False),
    (re.compile(r"(?:الجزء)\s*" + _NUM), False),
]
_NOISE = re.compile(r"[\|\-–—:•·,()\[\]【】\"'“”]+")


def parse_episode(title: str) -> dict[str, Any] | None:
    """{"key", "base", "season", "episode"} if the title looks like an episode, else None."""
    t = (title or "").translate(_ARABIC_DIGITS)
    for pattern, has_season in _PATTERNS:
        m = pattern.search(t)
        if not m:
            continue
        season, episode = (int(m.group(1)), int(m.group(2))) if has_season else (1, int(m.group(1)))
        if not 0 < episode < 2000 or not 0 < season < 100:
            continue
        # Base name: the text before the first marker (series names come first), else the rest.
        before = t[:m.start()]
        base = before if len(re.sub(r"\W", "", before)) >= 3 else t[m.end():]
        for p, _ in _PATTERNS:                      # drop any other episode markers
            base = p.sub(" ", base)
        base = _NOISE.sub(" ", base)
        base = re.sub(r"\s+", " ", base).strip()
        if len(re.sub(r"\W", "", base)) < 3:
            continue
        key = re.sub(r"[^\w]+", " ", base.casefold()).strip()
        return {"key": key, "base": base, "season": season, "episode": episode}
    return None


def _order(ep: dict[str, Any]) -> tuple[int, int]:
    return ep["season"], ep["episode"]


def series_in_history(history: dict[str, dict[str, Any]], liked: set[str] = frozenset()) -> list[dict[str, Any]]:
    """Per series (base + channel): the most recent episode watched and how far. A liked
    episode counts as finished (you liked it, so you watched it)."""
    series: dict[tuple[str, str], dict[str, Any]] = {}
    for url, h in history.items():
        if h.get("deleted"):
            continue
        ep = parse_episode(h.get("title", ""))
        if not ep:
            continue
        dur, pos = h.get("durationMs") or 0, h.get("positionMs") or 0
        entry = {**ep, "url": url, "title": h.get("title", ""), "uploader": h.get("uploader", ""),
                 "thumbnail": h.get("thumbnail"), "uploaderUrl": h.get("uploaderUrl"), "durationMs": dur, "positionMs": pos,
                 "finished": (dur > 0 and pos >= dur * 0.9) or url in liked, "updatedAt": h.get("updatedAt", 0)}
        k = (ep["key"], (h.get("uploader") or "").casefold())
        best = series.get(k)
        # Furthest episode wins; on the same episode the latest activity wins.
        if best is None or _order(entry) > _order(best) or (_order(entry) == _order(best) and entry["updatedAt"] > best["updatedAt"]):
            series[k] = entry
    return sorted(series.values(), key=lambda e: e["updatedAt"], reverse=True)


def is_next(candidate: dict[str, Any], last: dict[str, Any]) -> bool:
    ep = parse_episode(candidate.get("title", ""))
    if not ep or ep["key"] != last["key"]:
        return False
    return (ep["season"], ep["episode"]) in ((last["season"], last["episode"] + 1), (last["season"] + 1, 1))


class SeriesFinder:
    """Finds the next episode of a series (cached, so repeated requests don't hit YouTube)."""

    TTL_S = 6 * 3600

    def __init__(self, search: Callable[[str, int], list[dict[str, Any]]]):
        self.search = search
        self.cache: dict[tuple, tuple[float, dict | None]] = {}
        self.lock = threading.Lock()

    def next_episode(self, last: dict[str, Any], extra_candidates: list[dict[str, Any]] = ()) -> dict[str, Any] | None:
        key = (last["key"], last.get("uploader", "").casefold(), last["season"], last["episode"])
        now = time.time()
        with self.lock:
            hit = self.cache.get(key)
            if hit and now - hit[0] < self.TTL_S:
                return hit[1]
        found = None
        same_channel = lambda v: not last.get("uploader") or (v.get("uploader") or "").casefold() == last["uploader"].casefold()  # noqa: E731
        for v in extra_candidates:
            if is_next(v, last) and same_channel(v):
                found = v
                break
        if found is None:
            n = last["episode"] + 1
            queries = [f"{last['base']} S{last['season']} EP{n}", f"{last['base']} episode {n}"]
            for q in queries:
                try:
                    results = self.search(q, 15)
                except Exception:
                    results = []
                found = next((v for v in results if is_next(v, last) and same_channel(v)), None) or \
                    next((v for v in results if is_next(v, last)), None)
                if found:
                    break
        with self.lock:
            if len(self.cache) > 500:
                self.cache.clear()
            self.cache[key] = (now, found)
        return found

    def strict_next_episode(self, last: dict[str, Any], extra_candidates: list[dict[str, Any]] = ()) -> dict[str, Any] | None:
        """Automatic downloads require exact next episode, same season and verified same channel.
        Unknown channel or uncertain season rollover remains a suggestion, not a download.
        """
        channel = (last.get("uploader") or "").strip().casefold()
        if not channel:
            return None
        expected = (last["season"], last["episode"] + 1)
        key = ("strict", last["key"], channel, last.get("uploaderUrl"), *expected)

        def matches(item):
            ep = parse_episode(item.get("title", ""))
            if not ep or ep["key"] != last["key"] or _order(ep) != expected:
                return False
            if item.get("kind", "video") != "video" or item.get("isLive") or item.get("isShort"):
                return False
            if not 60 <= int(item.get("durationSec") or 0) <= 3 * 3600:
                return False
            a, b = last.get("uploaderUrl"), item.get("uploaderUrl")
            if a and b:
                return a.rstrip("/") == b.rstrip("/")
            return (item.get("uploader") or "").strip().casefold() == channel

        # Prefer a fresh, already ranked local feed over a stale search cache.
        found = next((item for item in extra_candidates if matches(item)), None)
        if found:
            return found
        now = time.time()
        with self.lock:
            hit = self.cache.get(key)
            if hit and now - hit[0] < self.TTL_S:
                return hit[1]
        for query in (f"{last['base']} S{expected[0]} EP{expected[1]}", f"{last['base']} episode {expected[1]}"):
            try:
                found = next((item for item in self.search(query, 15) if matches(item)), None)
            except Exception:
                found = None
            if found:
                break
        with self.lock:
            if len(self.cache) > 500:
                self.cache.clear()
            self.cache[key] = (now, found)
        return found

    def continue_list(self, history: dict[str, dict[str, Any]], feed_items: list[dict[str, Any]],
                      limit: int = 8, liked: set[str] = frozenset()) -> list[dict[str, Any]]:
        """"Continue" row: unfinished episodes to resume, then next episodes of finished ones."""
        out = []
        for last in series_in_history(history, liked)[:limit * 2]:
            if not last["finished"] and last["positionMs"] > 10_000:
                out.append({"url": last["url"], "title": last["title"], "uploader": last["uploader"],
                            "thumbnail": last["thumbnail"], "durationSec": last["durationMs"] // 1000,
                            "views": -1, "positionMs": last["positionMs"], "kind": "video",
                            "reason": f"Continue · S{last['season']} EP{last['episode']}"})
            elif last["finished"]:
                strong = self.strict_next_episode(last, feed_items)
                nxt = strong or self.next_episode(last, feed_items)
                if nxt and nxt.get("url") not in history:
                    ep = parse_episode(nxt["title"]) or last
                    label = "Next episode available" if strong else "Possible next episode · check source"
                    out.append({**nxt, "positionMs": 0,
                                "reason": f"{label} · S{ep['season']} EP{ep['episode']}",
                                "episodeMatch": "strong" if strong else "review"})
            if len(out) >= limit:
                break
        return out
