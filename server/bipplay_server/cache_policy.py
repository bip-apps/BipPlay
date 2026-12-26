"""Conservative, local-only instant-play plan. Ordinary recommendations are suggestions, not downloads."""
from __future__ import annotations

from typing import Any
from .prefetch import MAX_DURATION_S, video_id
from .series import SeriesFinder, parse_episode, series_in_history

RECENT_MS = 7 * 86400 * 1000
MAX_RESUME = 2
MAX_ACTIVE_SERIES = 2
MAX_PER_PROFILE = 6


def _rating(entry: dict) -> int:
    # Historical likes without a rating were positive. A current zero is neutral, not a like.
    return int(entry.get("rating", 1) or 0) if not entry.get("deleted") else 0


def _eligible(item: dict) -> bool:
    duration = int(item.get("durationSec") or 0)
    return bool(video_id(item.get("url"))) and item.get("kind", "video") == "video" and not item.get("isLive") \
        and not item.get("isShort") and 60 <= duration <= MAX_DURATION_S


def profile_candidates(history: dict[str, dict], likes: dict[str, dict], feed: list[dict],
                       finder: SeriesFinder, now_ms: int, speculative: int = 0) -> tuple[list[dict], set[str]]:
    """One profile: resume, one verified next episode, two if signal is strong.

    Only recent meaningful activity creates a download. A generic feed remains visible, with no
    speculative download by default. Existing opt-in feed count still works.
    """
    cutoff = now_ms - RECENT_MS
    history = {u: h for u, h in history.items() if video_id(u) and not h.get("deleted")}
    finished, _ = playback_states(history)
    positive = {u for u, e in likes.items() if _rating(e) > 0}
    disliked = {video_id(u) for u, e in likes.items() if _rating(e) < 0}
    # Recognize URL aliases; never re-download a completed or disliked video merely because its URL changed.
    completed = {vid for vid in finished if vid}
    recent = {u: h for u, h in history.items() if (h.get("updatedAt") or 0) >= cutoff
              and video_id(u) not in disliked}
    for u, e in likes.items():
        if u in positive and u not in recent and video_id(u) and (e.get("updatedAt") or 0) >= cutoff:
            recent[u] = {**e, **history.get(u, {}), "updatedAt": e["updatedAt"]}
    output: list[dict] = []
    seen: set[str] = set()

    def add(item: dict, *, resume: bool = False) -> bool:
        vid = video_id(item.get("url"))
        if not vid or vid in seen or vid in disliked or (vid in completed and not resume) or not _eligible(item):
            return False
        seen.add(vid)
        output.append(item)
        return True

    # Resume the two most-recent meaningful unfinished videos, not every video clicked.
    for u, h in sorted(recent.items(), key=lambda pair: pair[1].get("updatedAt") or 0, reverse=True):
        dur, pos = h.get("durationMs") or 0, h.get("positionMs") or 0
        if dur and max(30_000, dur * .05) <= pos < dur * .9:
            add({"url": u, "title": h.get("title", ""), "uploader": h.get("uploader", ""),
                 "uploaderUrl": h.get("uploaderUrl"), "durationSec": dur // 1000,
                 "reason": "Continue watching"}, resume=True)
        if len(output) >= MAX_RESUME:
            break

    active = 0
    for last in series_in_history(recent, positive):
        if active >= MAX_ACTIVE_SERIES or len(output) >= MAX_PER_PROFILE:
            break
        if not last["finished"] or not last.get("uploader"):
            continue
        # Strong signal = explicit like or another recently completed episode in this same series.
        same = set()
        for u, h in recent.items():
            ep = parse_episode(h.get("title", ""))
            dur, pos = h.get("durationMs") or 0, h.get("positionMs") or 0
            if ep and ep["key"] == last["key"] and (h.get("uploader") or "").casefold() == last["uploader"].casefold() \
                    and (dur > 0 and pos >= dur * .9 or u in positive):
                same.add((ep["season"], ep["episode"]))
        count = 2 if last["url"] in positive or len(same) >= 2 else 1
        active += 1
        previous = last
        for _ in range(count):
            nxt = finder.strict_next_episode(previous, feed)
            if not nxt or not add({**nxt, "reason": "Next episode · matched series and channel"}):
                break
            ep = parse_episode(nxt.get("title", ""))
            if not ep or len(output) >= MAX_PER_PROFILE:
                break
            previous = {**ep, "uploader": nxt.get("uploader", ""), "uploaderUrl": nxt.get("uploaderUrl"), "url": nxt.get("url")}

    # Explicit optional legacy feed setting, bounded per profile; never download generic suggestions by default.
    generic = 0
    for item in feed:
        if generic >= max(0, speculative) or len(output) >= MAX_PER_PROFILE:
            break
        if add({**item, "reason": item.get("reason") or "For you"}):
            generic += 1
    return output, completed


def playback_states(history: dict[str, dict]) -> tuple[set[str], set[str]]:
    """Latest non-deleted progress per video ID; a URL alias must not undo a newer resume."""
    latest = {}
    for url, item in history.items():
        vid = video_id(url)
        if not vid or item.get("deleted"):
            continue
        if vid not in latest or (item.get("updatedAt") or 0) > (latest[vid].get("updatedAt") or 0):
            latest[vid] = item
    finished, unfinished = set(), set()
    for vid, item in latest.items():
        duration, position = item.get("durationMs") or 0, item.get("positionMs") or 0
        if duration > 0 and position >= duration * .9:
            finished.add(vid)
        elif position > 0:
            unfinished.add(vid)
    return finished, unfinished


def finished_for_cleanup(histories: dict[str, dict], reservations: dict[str, set[str]]) -> set[str]:
    """A completed disposable copy may go unless another profile is resuming or expects it."""
    completed = {}
    unfinished = set()
    for profile, history in histories.items():
        completed[profile], partial = playback_states(history)
        unfinished.update(partial)
    candidates = set().union(*completed.values()) if completed else set()
    return {vid for vid in candidates - unfinished
            if all(vid in completed.get(profile, set()) or profile not in histories
                   for profile in reservations.get(vid, set()))}
