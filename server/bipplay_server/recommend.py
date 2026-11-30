"""Server-side "For you" feed.

The phone uploads its interest profile (POST /profile); subscriptions, watch history and
likes already arrive through /sync. A background thread rebuilds the feed every
``BIPPLAY_FEED_INTERVAL_MIN`` minutes (and soon after the profile changes), using yt-dlp
for far more searches and channel listings than the phone could afford. The phone then
downloads the finished feed from GET /feed.

Scoring (see ml.py for the machine-learning parts):
  * with the embedding model: relevance = meaning similarity to your picked interests and to
    taste profiles learned from what you liked / finished; a learned ranker (trained on what you
    actually open and watch) is blended in as data grows; Thompson sampling explores sources
  * without it (fallback), the keyword scoring that mirrors the app's on-device Recommender:
  * interest weight: picked = 1, then + watch signals (finished ++, over half +, closed
    in the first seconds -) and likes (+3) / dislikes (-3), decayed over ~30 days
  * score = interest match x freshness + popularity + channel affinity (+ subscription bonus)
  * removes watched / disliked / "not interested" / blocked, max 2 per channel in the top 20
"""

from __future__ import annotations

import json
import logging
import math
import os
from datetime import datetime, timezone
import random
import re
import tempfile
import threading
import time
from typing import Any, Callable

import numpy as np

from .ml import (DIM, FEATURES, EventLog, clean_events, discover_interests, label_examples, language_match,
                 max_sim, mmr_order, model_weight, near_duplicates, predict, taste_profiles, thompson,
                 train_ranker, video_text)

LANGUAGES = ("EN", "FR", "AR", "KAB")

log = logging.getLogger("bipplay.feed")

DAY_S = 86_400.0
MAX_INTERESTS = 100
MAX_QUERIES = 40
MAX_SUB_CHANNELS = 60
MAX_LIKE_SEEDS = 6
FEED_SIZE = 200
PAUSE_S = 0.4  # between yt-dlp calls, to stay polite to YouTube
_BUILD_LOCK = threading.Lock()  # one feed build at a time across all family profiles

_URL = re.compile(r"^https://(www\.|m\.)?(youtube\.com|youtu\.be)/")
_WORD = re.compile(r"[\w']+", re.UNICODE)
_STOP = {"the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "with", "official", "video",
         "le", "la", "les", "de", "des", "du", "et", "en", "un", "une", "pour", "avec", "ft", "feat"}


# --------------------------------------------------------------------------- profile

def _strs(value: Any, max_items: int, max_len: int) -> list[str]:
    if not isinstance(value, list):
        return []
    return [v[:max_len] for v in value[:max_items] if isinstance(v, str) and v.strip()]


def clean_profile(raw: Any) -> dict[str, Any]:
    """Keeps only the expected, size-bounded fields of a profile sent by the phone."""
    if not isinstance(raw, dict):
        raise ValueError("profile must be an object")
    interests = []
    for i in (raw.get("interests") or [])[:MAX_INTERESTS]:
        if not isinstance(i, dict) or not isinstance(i.get("id"), str):
            continue
        interests.append({
            "id": i["id"][:100],
            "label": str(i.get("label") or i["id"])[:100],
            "queries": _strs(i.get("queries"), 6, 200),
            "keywords": [k.lower() for k in _strs(i.get("keywords"), 40, 60)],
        })
    return {
        "interests": interests,
        "notInterested": [u for u in _strs(raw.get("notInterested"), 1000, 500) if _URL.match(u)],
        "blockedChannels": _strs(raw.get("blockedChannels"), 500, 200),
        "languages": [x for x in _strs(raw.get("languages"), 4, 4) if x in LANGUAGES],
        "updatedAt": int(time.time() * 1000),
    }


class JsonFile:
    """Atomic JSON file (same approach as the sync store)."""

    def __init__(self, path: str):
        self.path = path
        self._lock = threading.Lock()
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)

    def load(self, default: Any) -> Any:
        try:
            with open(self.path, encoding="utf-8") as f:
                return json.load(f)
        except (FileNotFoundError, json.JSONDecodeError):
            return default

    def save(self, value: Any) -> None:
        with self._lock:
            directory = os.path.dirname(self.path) or "."
            fd, tmp = tempfile.mkstemp(dir=directory, prefix=".tmp-", suffix=".json")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    json.dump(value, f, ensure_ascii=False)
                os.replace(tmp, self.path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)


# --------------------------------------------------------------------------- scoring

def _live(entries: dict[str, Any]) -> dict[str, Any]:
    return {k: v for k, v in (entries or {}).items() if isinstance(v, dict) and not v.get("deleted")}


def _matches(interest: dict[str, Any], title: str) -> bool:
    return any(k and k in title for k in interest["keywords"])


def learn(profile: dict[str, Any], state: dict[str, Any], now_s: float) -> tuple[dict[str, float], dict[str, float]]:
    """Interest weights and channel affinities from history + likes."""
    interests = profile.get("interests", [])
    weights = {i["id"]: 1.0 for i in interests}
    channels: dict[str, float] = {}

    def credit(title: str, uploader: str, signal: float) -> None:
        t = title.lower()
        for i in interests:
            if _matches(i, t):
                weights[i["id"]] += signal
        if uploader:
            channels[uploader] = channels.get(uploader, 0.0) + signal

    for e in _live(state.get("history", {})).values():
        age_days = (now_s * 1000 - e.get("updatedAt", 0)) / 1000 / DAY_S
        if age_days > 90:
            continue
        decay = math.exp(-age_days / 30.0)
        dur, pos = e.get("durationMs") or 0, e.get("positionMs") or 0
        ratio = pos / dur if dur > 0 else 0.0
        if ratio >= 0.9:
            signal = 2.0
        elif ratio >= 0.5:
            signal = 1.0
        elif dur > 60_000 and 0 < pos <= 10_000:
            signal = -1.0
        else:
            signal = 0.2
        credit(e.get("title", ""), e.get("uploader", ""), signal * decay)

    for e in _live(state.get("likes", {})).values():
        age_days = (now_s * 1000 - e.get("updatedAt", 0)) / 1000 / DAY_S
        decay = math.exp(-age_days / 60.0)  # an explicit like stays meaningful longer
        signal = 3.0 if (e.get("rating") or 1) > 0 else -3.0
        credit(e.get("title", ""), e.get("uploader", ""), signal * decay)

    return {k: max(v, 0.1) for k, v in weights.items()}, channels


LEARNED_TOPIC_MIN = 1.5  # about one recent video watched to the end, or one like


def learned_kid_topics(allowed: list[dict[str, Any]], channels: dict[str, float], top: int = 3) -> set[str]:
    """Topics of the kid's channels the kid actually enjoys (channel affinities from learn())."""
    affinity = {k.strip().casefold(): v for k, v in channels.items()}
    score: dict[str, float] = {}
    for c in allowed:
        w = affinity.get((c.get("name") or "").strip().casefold(), 0.0)
        if w <= 0:
            continue
        for t in c.get("topics", []):
            score[t] = score.get(t, 0.0) + w
    best = sorted((t for t, s in score.items() if s >= LEARNED_TOPIC_MIN), key=lambda t: -score[t])
    return set(best[:top])


def _topic_label(topic: str) -> str:
    from .family import topic_label  # family imports this module
    return topic_label(topic).lower()


def _norm_title(title: str) -> str:
    return "".join(ch for ch in title.lower() if ch.isalnum())


def _keywords(title: str) -> str:
    words = [w for w in _WORD.findall(title.lower()) if len(w) > 2 and w not in _STOP]
    return " ".join(words[:5])


class MLContext:
    """What the ML layer contributes to one feed build (all optional)."""

    def __init__(self, embedder=None, model: dict[str, Any] | None = None,
                 outcomes: dict[str, tuple[int, int]] | None = None, seed: int | None = None):
        self.embedder = embedder if (embedder is not None and embedder.available) else None
        self.model = model
        self.outcomes = outcomes or {}
        self.rng = np.random.default_rng(seed)


def _positive_and_negative(state: dict[str, Any], now_s: float) -> tuple[list[tuple[dict, float]], list[dict]]:
    """What you liked / finished (weighted, recent counts more) and what you rejected."""
    pos: list[tuple[dict, float]] = []
    neg: list[dict] = []
    for url, e in _live(state.get("history", {})).items():
        age_days = (now_s * 1000 - e.get("updatedAt", 0)) / 1000 / DAY_S
        if age_days > 120:
            continue
        dur, p = e.get("durationMs") or 0, e.get("positionMs") or 0
        ratio = p / dur if dur > 0 else 0.0
        item = {"url": url, "title": e.get("title", ""), "uploader": e.get("uploader", ""), "kind": "watched"}
        if ratio >= 0.5:
            pos.append((item, (2.0 if ratio >= 0.9 else 1.0) * math.exp(-age_days / 45.0)))
        elif dur > 60_000 and 0 < p <= 10_000:
            neg.append(item)
    for url, e in _live(state.get("likes", {})).items():
        item = {"url": url, "title": e.get("title", ""), "uploader": e.get("uploader", ""), "kind": "liked"}
        if (e.get("rating") or 1) > 0:
            age_days = (now_s * 1000 - e.get("updatedAt", 0)) / 1000 / DAY_S
            pos.append((item, 3.0 * math.exp(-age_days / 90.0)))
        else:
            neg.append(item)
    return pos, neg


def build_feed_ex(
    profile: dict[str, Any],
    state: dict[str, Any],
    search: Callable[[str, int], list[dict[str, Any]]],
    listing: Callable[[str, int], dict[str, Any]],
    now_s: float | None = None,
    rng: random.Random | None = None,
    pause_s: float = PAUSE_S,
    ml: MLContext | None = None,
    dates: Callable[[list[str]], dict[str, int]] | None = None,
    shown_counts: dict[str, int] | None = None,
) -> dict[str, Any]:
    """Builds the feed. Returns {"items": [...], "suggestions": [...], "stats": {...}}."""
    now_s = now_s or time.time()
    rng = rng or random.Random()
    ml = ml or MLContext()
    allowed = profile.get("allowedChannels") or []
    kid_topics = set(profile.get("kidTopics") or [])
    channel_info: dict[str, dict[str, Any]] = {}
    if allowed:
        # Kid profile: only the channels a parent approved or BipPlay picked for the kid's age
        # (their latest videos), nothing else. Topics the kid likes rank higher.
        state = {**state, "subscriptions": {c["url"]: {"name": c.get("name", ""), "updatedAt": 0} for c in allowed}}
        profile = {**profile, "interests": []}
        for c in allowed:
            channel_info[c["url"].rstrip("/")] = c
            if c.get("name"):
                channel_info[c["name"].strip().casefold()] = c
    interests = profile.get("interests", [])
    weights, channels = learn(profile, state, now_s)
    if allowed:
        # The parent doesn't have to pick topics: what the kid watches to the end and likes
        # teaches them (up to 3 learned topics on top of the chosen ones).
        kid_topics |= learned_kid_topics(allowed, channels)
    max_weight = max(weights.values(), default=1.0)

    history = _live(state.get("history", {}))
    likes = _live(state.get("likes", {}))
    watched = {u for u, e in history.items()
               if (e.get("durationMs") or 0) > 0 and (e.get("positionMs") or 0) > e["durationMs"] * 0.8}
    disliked = {u for u, e in likes.items() if (e.get("rating") or 1) < 0}
    liked = {u for u, e in likes.items() if (e.get("rating") or 1) > 0}
    skip = watched | disliked | liked | set(profile.get("notInterested", []))
    # The same video re-uploaded under the same title counts as already seen.
    seen_titles = {_norm_title(e.get("title", "")) for u, e in {**history, **likes}.items()
                   if u in watched or u in liked or u in disliked} - {""}
    blocked = set(profile.get("blockedChannels", []))

    # ---- 1. collect candidates from every source -------------------------------------------
    found: dict[str, dict[str, Any]] = {}

    def collect(v: dict[str, Any], *, interest=None, reason=None, freshness=0.4,
                group="search", subscription=False, like_seed=False) -> None:
        url = v.get("url") or ""
        if v.get("kind", "video") != "video" or url in skip or v.get("uploader") in blocked:
            return
        if (v.get("durationSec") or 0) <= 0 or _norm_title(v.get("title", "")) in seen_titles:
            return
        c = found.get(url)
        if c is None:
            found[url] = {"v": v, "interest": interest, "reason": reason, "freshness": freshness,
                          "group": group, "subscription": subscription, "like_seed": like_seed}
        else:  # seen from several sources: keep the strongest signals
            c["freshness"] = max(c["freshness"], freshness)
            c["subscription"] |= subscription
            c["like_seed"] |= like_seed
            c["interest"] = c["interest"] or interest
            if subscription:
                c["reason"], c["group"] = reason, group

    def call(fn, *args):
        try:
            return fn(*args)
        except Exception as e:  # one failing search must not stop the feed
            log.warning("feed source failed %s%s: %s", fn.__name__, args[:1], str(e)[:200])
            return None
        finally:
            time.sleep(pause_s)

    ranked = sorted(interests, key=lambda i: weights.get(i["id"], 1.0), reverse=True)
    for interest, query in [(i, q) for i in ranked for q in i["queries"]][:MAX_QUERIES]:
        for v in call(search, query, 20) or []:
            collect(v, interest=interest, group="interest:" + interest["id"])

    for url, sub in list(_live(state.get("subscriptions", {})).items())[:MAX_SUB_CHANNELS]:
        info = channel_info.get(url.rstrip("/"), {})
        liked_topics = [t for t in info.get("topics", []) if t in kid_topics]
        if liked_topics:
            # Channel in the reason too: the feed allows only 2 videos per "why" near the top.
            reason = f"Because you like {_topic_label(liked_topics[0])} · {sub.get('name') or ''}".rstrip(" ·")
        elif info.get("pick"):
            reason = f"Picked for you: {sub.get('name') or 'BipPlay picks'}"
        else:
            reason = None
        for idx, v in enumerate((call(listing, url, 8) or {}).get("entries") or []):
            v.setdefault("uploader", sub.get("name", ""))
            collect(v, reason=reason or f"New from {v.get('uploader') or sub.get('name')}",
                    freshness=math.exp(-idx / 4.0), group="subscriptions", subscription=True)

    recent_likes = [] if allowed else sorted(((u, e) for u, e in likes.items() if (e.get("rating") or 1) > 0),
                                             key=lambda kv: kv[1].get("updatedAt", 0), reverse=True)[:MAX_LIKE_SEEDS]
    for _, like in recent_likes:
        reason = f"Because you liked “{(like.get('title') or '')[:60]}”"
        q = _keywords(like.get("title") or "")
        if q:
            for v in call(search, q, 12) or []:
                collect(v, reason=reason, group="liked", like_seed=True)
        ch = like.get("uploaderUrl")
        if isinstance(ch, str) and _URL.match(ch):
            for idx, v in enumerate((call(listing, ch, 6) or {}).get("entries") or []):
                v.setdefault("uploader", like.get("uploader", ""))
                collect(v, reason=reason, freshness=math.exp(-idx / 4.0), group="liked", like_seed=True)

    cands = list(found.values())
    if allowed:
        names = {c.get("name", "").strip().casefold() for c in allowed}
        urls = {c["url"].rstrip("/") for c in allowed}
        cands = [c for c in cands if (c["v"].get("uploaderUrl") or "").rstrip("/") in urls
                 or (c["v"].get("uploader") or "").strip().casefold() in names or c["subscription"]]
    if not cands:
        return {"items": [], "suggestions": [], "stats": {"candidates": 0}}

    # ---- 2. features ------------------------------------------------------------------------
    n = len(cands)
    languages = set(profile.get("languages") or [])
    verified = dates([c["v"]["url"] for c in cands]) if dates else {}
    shown_counts = shown_counts or {}
    x = np.zeros((n, len(FEATURES)), dtype=np.float64)
    keyword_interest: list[dict | None] = []
    for i, c in enumerate(cands):
        v = c["v"]
        title = (v.get("title") or "").lower()
        match = c["interest"]
        if match is None:
            hits = [it for it in interests if _matches(it, title)]
            match = max(hits, key=lambda it: weights.get(it["id"], 1.0)) if hits else None
        keyword_interest.append(match)
        views = v.get("views") or -1
        x[i, FEATURES.index("keyword")] = (weights.get(match["id"], 1.0) / max_weight) if match else 0.0
        stamp = v.get("uploadedEpochMs") or verified.get(v["url"])
        age_days = max(0.5, (now_s * 1000 - stamp) / 86_400_000) if stamp else None
        # A verified upload date beats the position-in-list guess.
        x[i, FEATURES.index("freshness")] = math.exp(-age_days / 45.0) if age_days else c["freshness"]
        x[i, FEATURES.index("popularity")] = min(math.log10(views + 10) / 7.0, 1.2) if views > 0 else 0.2
        x[i, FEATURES.index("views_per_day")] = (
            min(math.log10(views / age_days + 1) / 5.0, 1.2) if (age_days and views > 0) else 0.0)
        x[i, FEATURES.index("fatigue")] = min(1.0, shown_counts.get(v["url"], 0) / 3.0)
        x[i, FEATURES.index("language")] = language_match(v.get("title") or "", languages)
        x[i, FEATURES.index("channel")] = max(-0.5, min(1.0, channels.get(v.get("uploader", ""), 0.0) / 4.0))
        x[i, FEATURES.index("subscription")] = 1.0 if c["subscription"] else 0.0
        x[i, FEATURES.index("like_seed")] = 1.0 if c["like_seed"] else 0.0
        x[i, FEATURES.index("log_duration")] = math.log1p((v.get("durationSec") or 0) / 60.0)

    suggestions: list[dict[str, Any]] = []
    best_pos_item: list[tuple[float, dict | None]] = [(0.0, None)] * n
    best_interest: list[tuple[float, dict | None]] = [(0.0, None)] * n
    cand_vecs = None
    if ml.embedder is not None:
        emb = ml.embedder
        cand_vecs = emb.embed([video_text(c["v"]) for c in cands])
        pos, neg = _positive_and_negative(state, now_s)
        if interests:
            ivecs = emb.embed([". ".join([i["label"], *i["queries"]]) for i in interests])
            # An interest you engage with counts more (learned weight), within reason.
            boost = np.array([min(1.4, 0.7 + 0.3 * weights.get(i["id"], 1.0)) for i in interests])
            sims = cand_vecs @ ivecs.T
            weighted = sims * boost[None, :]
            x[:, FEATURES.index("sim_interest")] = np.max(weighted, axis=1)
            for i, j in enumerate(np.argmax(sims, axis=1)):
                best_interest[i] = (float(sims[i, j]), interests[j])
        else:
            ivecs = np.zeros((0, DIM), np.float32)
        if pos:
            pvecs = emb.embed([video_text(p) for p, _ in pos])
            pw = np.array([w for _, w in pos])
            centroids, cweights, assign = taste_profiles(pvecs, pw)
            psims = cand_vecs @ pvecs.T
            # Close to a taste profile, or very close to one specific liked / finished video.
            x[:, FEATURES.index("sim_taste")] = np.maximum(max_sim(cand_vecs, centroids),
                                                          0.95 * np.max(psims, axis=1))
            for i, j in enumerate(np.argmax(psims, axis=1)):
                best_pos_item[i] = (float(psims[i, j]), pos[j][0])
            suggestions = discover_interests([p["title"] for p, _ in pos], assign, centroids, cweights, ivecs,
                                             item_vecs=pvecs)
        if neg:
            x[:, FEATURES.index("sim_negative")] = max_sim(cand_vecs, emb.embed([video_text(p) for p in neg]))
        emb.save()

    # ---- 3. score: hand-made, then learned ranker + exploration -----------------------------
    f = {name: x[:, k] for k, name in enumerate(FEATURES)}
    # Shared by both scorers: skipped-again videos sink, other languages sink, fast risers rise.
    context = (0.25 * f["views_per_day"] - 0.6 * f["fatigue"]
               - (0.6 * (1.0 - f["language"]) if languages else 0.0))
    if kid_topics:
        # Kids: videos from channels about the topics the kid likes come first.
        def topics_of(v: dict[str, Any]) -> list[str]:
            c = channel_info.get((v.get("uploaderUrl") or "").rstrip("/")) or                 channel_info.get((v.get("uploader") or "").strip().casefold()) or {}
            return c.get("topics", [])
        context = context + np.array([0.5 if kid_topics & set(topics_of(c["v"])) else 0.0 for c in cands])
    if cand_vecs is not None:
        relevance = np.maximum(f["sim_interest"], f["sim_taste"])
        hand = (2.0 * relevance * (0.55 + 0.45 * f["freshness"]) + 0.35 * f["popularity"]
                + 0.5 * f["channel"] + 0.4 * f["subscription"] + 0.3 * f["like_seed"]
                - 1.5 * np.clip(f["sim_negative"] - 0.55, 0, None) + context)
    else:  # keyword fallback (same as before ML)
        kw = np.array([weights.get(m["id"], 1.0) if m else 0.0 for m in keyword_interest])
        base = np.where(kw > 0, kw, np.where(f["subscription"] > 0, 1.0, 0.3))
        hand = (base * (0.55 + 0.45 * f["freshness"]) + 0.35 * f["popularity"] + 0.5 * f["channel"]
                + 0.4 * f["subscription"] + 0.3 * f["like_seed"] + context)
    pct = np.argsort(np.argsort(hand)) / max(n - 1, 1)  # rank percentile, scale-free
    learned = predict(ml.model, x)
    alpha = model_weight(ml.model["n"]) if (ml.model and learned is not None) else 0.0
    final = (1 - alpha) * pct + (alpha * learned if learned is not None else 0.0)
    explore = thompson([c["group"] for c in cands], ml.outcomes, ml.rng)
    final = final * np.array([0.8 + 0.4 * explore[c["group"]] for c in cands])
    final = final + np.array([rng.random() * 0.02 for _ in cands])

    # ---- 4. explain, de-duplicate, diversify --------------------------------------------------
    items = []
    for i, c in enumerate(cands):
        v = c["v"]
        reason = c["reason"]
        if reason is None:
            sim_item, item = best_pos_item[i]
            sim_int, interest = best_interest[i]
            kw_match = keyword_interest[i]
            if item is not None and sim_item >= 0.62:
                verb = "liked" if item["kind"] == "liked" else "watched"
                reason = f"Because you {verb} “{item['title'][:60]}”"
            elif f["channel"][i] > 0.3:
                reason = f"From {v.get('uploader')}, a channel you watch"
            elif interest is not None and sim_int >= 0.4:
                reason = f"Because you like {interest['label']}"
            elif kw_match is not None and (cand_vecs is None or _matches(kw_match, (v.get("title") or "").lower())):
                # Without the meaning model, the search that found it is the best hint;
                # with it, only claim an interest the title really mentions.
                reason = f"Because you like {kw_match['label']}"
            else:
                reason = "Suggested for you"
        # Listings (search, channel pages) usually come without a date; the exact date looked up
        # for ranking is shown under the video too, not only used for scoring.
        dated = {}
        if not v.get("uploadedEpochMs") and verified.get(v["url"]):
            stamp = int(verified[v["url"]])
            dated = {"uploadedEpochMs": stamp,
                     "uploadedText": datetime.fromtimestamp(stamp / 1000, timezone.utc).date().isoformat()}
        items.append({**v, **dated, "reason": reason, "score": round(float(final[i]), 4), "group": c["group"],
                      "features": [round(float(val), 4) for val in x[i]]})

    # Variety by meaning (MMR) when the model is available, else plain score order.
    order = mmr_order(final, cand_vecs) if cand_vecs is not None else list(np.argsort(-final))
    dropped = near_duplicates(cand_vecs, order) if cand_vecs is not None else set()
    ranked_items = [items[i] for i in order if i not in dropped]
    stats = {"candidates": n, "duplicates": len(dropped), "embeddings": cand_vecs is not None,
             "datedCandidates": int(sum(1 for c in cands if c["v"].get("uploadedEpochMs") or verified.get(c["v"]["url"]))),
             "otherLanguage": int(np.sum(f["language"] < 1)), "fatigued": int(np.sum(f["fatigue"] > 0)),
             "modelWeight": round(alpha, 2), "modelExamples": (ml.model or {}).get("n", 0)}
    return {"items": diversify(ranked_items)[:FEED_SIZE], "suggestions": suggestions, "stats": stats}


def build_feed(profile, state, search, listing, now_s=None, rng=None, pause_s=PAUSE_S, ml=None):
    """Feed items only (see build_feed_ex)."""
    return build_feed_ex(profile, state, search, listing, now_s, rng, pause_s, ml)["items"]


def diversify(ranked: list[dict[str, Any]], top: int = 20, per_channel: int = 2,
              per_topic: int = 2, window: int = 40) -> list[dict[str, Any]]:
    """Keeps the top of the feed varied: at most `per_channel` videos per channel in the first
    `top`, and at most `per_topic` per "why" in the first `window` (so 20 picked
    interests don't collapse into the 2-3 that return the most search results)."""
    head, rest = [], []
    channels: dict[Any, int] = {}
    topics: dict[str, int] = {}
    for c in ranked:
        ch = c.get("uploader")
        topic = c.get("reason", "")  # what it is about (meaning), not which search found it
        ok_channel = len(head) >= top or channels.get(ch, 0) < per_channel
        ok_topic = not topic or len(head) >= window or topics.get(topic, 0) < per_topic
        if ok_channel and ok_topic:
            head.append(c)
            channels[ch] = channels.get(ch, 0) + 1
            topics[topic] = topics.get(topic, 0) + 1
        else:
            rest.append(c)
    return head + rest


# --------------------------------------------------------------------------- background builder

class FeedService:
    """Owns profile.json, feed.json, the event log, the feature store and the learned ranker,
    and rebuilds the feed in the background at low CPU priority."""

    MAX_FEATURES = 20_000

    def __init__(self, data_dir: str, load_state: Callable[[], dict[str, Any]],
                 search: Callable, listing: Callable, interval_min: float = 90.0,
                 min_gap_s: float = 120.0, start_thread: bool = True, embedder=None,
                 known_dates: Callable | None = None, enrich_dates: Callable | None = None):
        self.profile_file = JsonFile(os.path.join(data_dir, "profile.json"))
        self.feed_file = JsonFile(os.path.join(data_dir, "feed.json"))
        self.features_file = JsonFile(os.path.join(data_dir, "features.json"))
        self.model_file = JsonFile(os.path.join(data_dir, "ranker.json"))
        self.events = EventLog(os.path.join(data_dir, "events.jsonl"))
        self.embedder = embedder
        self.known_dates = known_dates      # verified upload dates already cached (no network)
        self.enrich_dates = enrich_dates    # looks up a few more after each build, for next time
        self.load_state = load_state
        self.search, self.listing = search, listing
        self.interval_s = interval_min * 60
        self.min_gap_s = min_gap_s
        self.building = False
        self.last_build = 0.0
        self._wake = threading.Event()
        self._lock = threading.Lock()
        if start_thread:
            threading.Thread(target=self._loop, daemon=True).start()

    def save_profile(self, raw: Any) -> dict[str, Any]:
        profile = clean_profile(raw)
        self.profile_file.save(profile)
        self.request_rebuild()
        return profile

    def add_events(self, raw: Any) -> int:
        return self.events.append(clean_events(raw, int(time.time() * 1000)))

    def feed(self) -> dict[str, Any]:
        stored = self.feed_file.load({"generatedAt": 0, "items": []})
        return {**stored, "building": self.building}

    def request_rebuild(self) -> None:
        self._wake.set()

    def shown_not_opened(self) -> dict[str, int]:
        """How often each recommendation was shown without being opened (for fatigue)."""
        shown: dict[str, int] = {}
        opened: set[str] = set()
        for e in self.events.load()[-20_000:]:
            if e.get("type") == "shown":
                shown[e.get("url")] = shown.get(e.get("url"), 0) + 1
            elif e.get("type") == "open":
                opened.add(e.get("url"))
        return {u: n for u, n in shown.items() if u not in opened}

    def train(self, profile: dict[str, Any], state: dict[str, Any]) -> tuple[dict | None, dict[str, tuple[int, int]]]:
        """Trains the ranker on shown recommendations and what happened to them."""
        labels = label_examples(self.events.load(), state, profile, int(time.time() * 1000))
        store = self.features_file.load({})
        rows, ys, outcomes = [], [], {}
        for url, y in labels.items():
            entry = store.get(url)
            if not entry or len(entry.get("f", [])) != len(FEATURES):
                continue
            rows.append(entry["f"])
            ys.append(y)
            good, bad = outcomes.get(entry.get("g", "search"), (0, 0))
            outcomes[entry.get("g", "search")] = (good + y, bad + (1 - y))
        model = None
        if rows:
            model = train_ranker(np.array(rows, dtype=np.float64), np.array(ys, dtype=np.float64))
        if model:
            self.model_file.save(model)
            log.info("ranker trained on %d examples (%d good), AUC %.2f", model["n"], model["positives"], model["auc"])
        else:
            model = self.model_file.load(None)  # keep the previous model until there is enough new data
        return model, outcomes

    def rebuild_now(self) -> int:
        profile = self.profile_file.load(None)
        if not profile or not (profile.get("interests") or profile.get("allowedChannels")):
            return 0
        with self._lock, _BUILD_LOCK:
            self.building = True
            started = time.time()
            try:
                state = self.load_state()
                model, outcomes = self.train(profile, state)
                ml = MLContext(self.embedder, model, outcomes)
                result = build_feed_ex(profile, state, self.search, self.listing, ml=ml,
                                       dates=self.known_dates, shown_counts=self.shown_not_opened())
                items = result["items"]
                # Remember each recommendation's features, to learn from what happens to it.
                store = self.features_file.load({})
                now_ms = int(time.time() * 1000)
                for it in items:
                    store[it["url"]] = {"f": it["features"], "g": it["group"], "t": now_ms}
                if len(store) > self.MAX_FEATURES:
                    store = dict(sorted(store.items(), key=lambda kv: kv[1]["t"])[-self.MAX_FEATURES:])
                self.features_file.save(store)
                public = [{k: v for k, v in it.items() if k not in ("features", "group")} for it in items]
                shelves = []
                if self.embedder is not None and self.embedder.available:
                    # Moods (Chill, Learn, Laugh, ...) for shelves on TV and chips on the phone.
                    try:
                        from .moods import MoodClassifier, mood_shelves
                        for it, mood in zip(public, MoodClassifier(self.embedder).classify([i.get("title", "") for i in public])):
                            if mood:
                                it["mood"] = mood
                        shelves = mood_shelves(public)
                    except Exception as e:
                        log.warning("mood shelves skipped: %s", e)
                self.feed_file.save({"generatedAt": now_ms, "items": public, "shelves": shelves,
                                     "suggestions": result["suggestions"], "stats": result["stats"]})
                log.info("feed rebuilt: %d items in %.0fs %s", len(items), time.time() - started, result["stats"])
                if self.enrich_dates:
                    # Fill in dates of the best undated picks (bounded, cached) for the next build.
                    undated = [it for it in items[:40] if not it.get("uploadedEpochMs")]
                    try:
                        self.enrich_dates(undated, limit=15, wait_s=30)
                    except Exception as e:
                        log.warning("date enrichment skipped: %s", e)
                return len(items)
            finally:
                self.building = False
                self.last_build = time.time()

    def _loop(self) -> None:
        try:
            os.nice(10)  # Linux: lowers only this thread, so cameras/photos/etc. keep priority
        except (AttributeError, OSError):
            pass
        time.sleep(5)
        while True:
            woke = self._wake.wait(timeout=self.interval_s)
            self._wake.clear()
            if woke:
                # Changes come in bursts (profile + sync): wait a bit, never rebuild back-to-back.
                time.sleep(max(10.0, self.min_gap_s - (time.time() - self.last_build)))
                self._wake.clear()
            try:
                self.rebuild_now()
            except Exception as e:
                log.warning("feed rebuild failed: %s", e)
