"""Machine learning for the "For you" feed. Small, CPU-only, private (runs on the home server).

Stage 1, meaning:
  * A multilingual sentence-embedding model (paraphrase-multilingual-MiniLM-L12-v2 via
    fastembed/ONNX, ~220 MB, no GPU) turns "title · channel" into a 384-number vector, so
    "Les trous noirs expliqués" matches a liked English "black holes documentary".
  * Taste profiles: weighted spherical k-means over what you liked / finished.
  * Near-duplicate removal and discovery of interests you never picked.

Stage 2, learning:
  * The app reports which recommendations were shown and opened (POST /events); watch time and
    likes come from /sync. Each shown video becomes a training example (opened + watched = 1,
    ignored twice / closed at once / disliked = 0).
  * A small logistic-regression ranker is trained on those examples (numpy only) and blended
    with the hand-made score as the data grows.
  * Exploration per source (interest / subscriptions / liked-video discovery) uses Thompson
    sampling on each source's track record instead of a fixed random share.

If the model cannot be loaded, everything falls back to the keyword algorithm.
"""

from __future__ import annotations

import hashlib
import json
import logging
import math
import os
import re
import threading
import time
from collections import Counter
from typing import Any, Callable, Iterable

import numpy as np

log = logging.getLogger("bipplay.ml")

MODEL_NAME = "sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2"
DIM = 384

# Order of the ranking features (also stored with each recommendation).
FEATURES = (
    "sim_taste",       # closest taste profile (what you liked / finished)
    "sim_negative",    # closest thing you disliked / closed at once
    "sim_interest",    # closest interest you picked
    "keyword",         # old keyword-based interest weight (normalised)
    "freshness",
    "popularity",
    "channel",         # channel affinity from history and likes
    "subscription",
    "like_seed",       # found from a liked video
    "log_duration",
    "fatigue",         # shown before and never opened (0..1)
    "language",        # 1 = in a language the profile picked (or unknown), 0 = other language
    "views_per_day",   # popularity for its age, from verified upload dates
)


# --------------------------------------------------------------------------- language

_ARABIC = re.compile(r"[؀-ۿݐ-ݿ]")
_TIFINAGH = re.compile(r"[ⴰ-⵿]")
_KABYLE_HINTS = ("kabyle", "kabyl", "taqbaylit", "amazigh", "tamazight", "berbère", "idir ", "matoub")
_KABYLE_CHARS = "ɛɣḥṭẓčǧ"   # ɛ ɣ ḥ ṭ ẓ č ǧ
_FRENCH_WORDS = (" le ", " la ", " les ", " des ", " du ", " une ", " et ", " pour ", " avec ", " dans ",
                 " est ", " sur ", " aux ", " qui ", " pas ", " c'est ", " l'", " d'", " vous ", " nous ")
_FRENCH_CHARS = "éèêàùçôîœëï"
_ENGLISH_WORDS = (" the ", " and ", " of ", " to ", " in ", " for ", " with ", " how ", " what ", " you ",
                  " my ", " is ", " are ", " this ", " best ", " vs ")


def detect_language(title: str) -> str | None:
    """Rough language of a title: "KAB", "AR", "FR", "EN" or None (unsure). Cheap, no model:
    good enough to tell an English-only profile that a video is Arabic or French."""
    t = " " + (title or "").lower().replace("|", " ").replace("-", " ") + " "
    if _TIFINAGH.search(t) or any(h in t for h in _KABYLE_HINTS) or any(c in t for c in _KABYLE_CHARS):
        return "KAB"
    if _ARABIC.search(t):
        return "AR"
    french = sum(w in t for w in _FRENCH_WORDS) + (2 if any(c in t for c in _FRENCH_CHARS) else 0)
    english = sum(w in t for w in _ENGLISH_WORDS)
    if french >= 2 and french > english:
        return "FR"
    if english >= 1 and english >= french:
        return "EN"
    return None


def language_match(title: str, languages: set[str]) -> float:
    """1.0 if the title is in a picked language or the language is unknown, else 0.0."""
    if not languages:
        return 1.0
    lang = detect_language(title)
    return 1.0 if lang is None or lang in languages else 0.0


def mmr_order(scores: np.ndarray, vecs: np.ndarray, lam: float = 0.3, top: int = 80) -> list[int]:
    """Maximal marginal relevance: walk down the ranking, each time taking the best video that is
    not too similar to the ones already picked. Variety by meaning, not just by channel."""
    order = list(np.argsort(-scores))
    head, tail = order[:top], order[top:]
    picked: list[int] = []
    remaining = list(head)
    while remaining:
        if picked:
            sim = np.max(vecs[remaining] @ vecs[picked].T, axis=1)
            value = scores[remaining] - lam * np.clip(sim, 0, None)
        else:
            value = scores[remaining]
        best = remaining[int(np.argmax(value))]
        picked.append(best)
        remaining.remove(best)
    return picked + tail


def video_text(v: dict[str, Any]) -> str:
    """What a video is about = its title. The channel is a separate signal (channel affinity);
    mixing channel names into the text dilutes cross-language matches."""
    return (v.get("title") or "").strip()


# --------------------------------------------------------------------------- embeddings

class Embedder:
    """Unit-length text vectors with a persistent cache (each text is computed once)."""

    def __init__(self, cache_path: str | None, model_dir: str | None, threads: int = 2,
                 max_cache: int = 30_000, backend: Callable[[list[str]], np.ndarray] | None = None):
        self.cache_path = cache_path
        self.model_dir = model_dir
        self.threads = threads
        self.max_cache = max_cache
        self._backend = backend
        self._model = None
        self._failed = False
        self._lock = threading.Lock()
        self._cache: dict[str, np.ndarray] = {}
        self._dirty = False
        self._load_cache()

    @property
    def available(self) -> bool:
        if self._backend is not None:
            return True
        if self._failed:
            return False
        try:
            self._ensure_model()
            return True
        except Exception as e:  # missing package, download failure, ...
            log.warning("embedding model unavailable, using keywords only: %s", e)
            self._failed = True
            return False

    def _ensure_model(self):
        if self._model is None:
            from fastembed import TextEmbedding  # imported lazily: optional at runtime
            started = time.time()
            self._model = TextEmbedding(MODEL_NAME, cache_dir=self.model_dir, threads=self.threads)
            log.info("embedding model loaded in %.0fs", time.time() - started)
        return self._model

    @staticmethod
    def _key(text: str) -> str:
        return hashlib.sha1(text.encode("utf-8")).hexdigest()[:20]

    def embed(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, DIM), dtype=np.float32)
        keys = [self._key(t) for t in texts]
        with self._lock:
            missing = [(k, t) for k, t in dict(zip(keys, texts)).items() if k not in self._cache]
            if missing:
                raw = self._compute([t for _, t in missing])
                for (k, _), vec in zip(missing, raw):
                    self._cache[k] = vec.astype(np.float16)
                self._dirty = True
                if len(self._cache) > self.max_cache:  # keep the newest entries
                    for k in list(self._cache)[: len(self._cache) - self.max_cache]:
                        del self._cache[k]
            out = np.stack([self._cache[k].astype(np.float32) for k in keys])
        return out

    def _compute(self, texts: list[str]) -> np.ndarray:
        if self._backend is not None:
            raw = np.asarray(self._backend(texts), dtype=np.float32)
        else:
            raw = np.asarray(list(self._ensure_model().embed(texts, batch_size=32)), dtype=np.float32)
        norms = np.linalg.norm(raw, axis=1, keepdims=True)
        return raw / np.maximum(norms, 1e-9)

    def _load_cache(self) -> None:
        if not self.cache_path or not os.path.exists(self.cache_path):
            return
        try:
            data = np.load(self.cache_path, allow_pickle=False)
            self._cache = dict(zip(data["keys"].tolist(), data["vecs"]))
        except Exception as e:
            log.warning("embedding cache unreadable, starting fresh: %s", e)

    def save(self) -> None:
        if not self.cache_path or not self._dirty:
            return
        with self._lock:
            keys = np.array(list(self._cache), dtype="U20")
            vecs = np.stack(list(self._cache.values())) if self._cache else np.zeros((0, DIM), np.float16)
            tmp = self.cache_path + ".tmp.npz"
            np.savez(tmp, keys=keys, vecs=vecs)
            os.replace(tmp, self.cache_path)
            self._dirty = False


# --------------------------------------------------------------------------- taste profiles

def spherical_kmeans(x: np.ndarray, w: np.ndarray, k: int, iters: int = 20, seed: int = 0) -> tuple[np.ndarray, np.ndarray]:
    """Weighted k-means on unit vectors (cosine). Returns (centroids, assignment)."""
    n = len(x)
    k = max(1, min(k, n))
    rng = np.random.default_rng(seed)
    # k-means++ style initialisation, weighted.
    centroids = [x[int(np.argmax(w))]]
    for _ in range(1, k):
        dist = 1.0 - np.max(x @ np.stack(centroids).T, axis=1)
        p = np.clip(dist, 0, None) * w
        if p.sum() <= 0:
            break
        centroids.append(x[rng.choice(n, p=p / p.sum())])
    c = np.stack(centroids)
    assign = np.zeros(n, dtype=int)
    for _ in range(iters):
        assign = np.argmax(x @ c.T, axis=1)
        new = np.stack([
            (x[assign == j] * w[assign == j, None]).sum(axis=0) if np.any(assign == j) else c[j]
            for j in range(len(c))
        ])
        new /= np.maximum(np.linalg.norm(new, axis=1, keepdims=True), 1e-9)
        if np.allclose(new, c, atol=1e-5):
            break
        c = new
    return c, assign


def taste_profiles(vecs: np.ndarray, weights: np.ndarray, max_k: int = 6) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Taste profiles from positive items: (centroids, centroid weights, item assignment)."""
    if len(vecs) == 0:
        return np.zeros((0, DIM), np.float32), np.zeros(0), np.zeros(0, dtype=int)
    k = int(np.clip(math.ceil(math.sqrt(len(vecs))), 1, max_k))
    c, assign = spherical_kmeans(vecs, weights, k)
    cw = np.array([weights[assign == j].sum() for j in range(len(c))])
    return c, cw, assign


def max_sim(a: np.ndarray, b: np.ndarray) -> np.ndarray:
    if len(a) == 0:
        return np.zeros(0)
    if len(b) == 0:
        return np.zeros(len(a))
    return np.max(a @ b.T, axis=1)


def near_duplicates(vecs: np.ndarray, order: Iterable[int], threshold: float = 0.95) -> set[int]:
    """Indices to drop: an item almost identical to a better-ranked one (re-uploads, clips)."""
    kept: list[int] = []
    dropped: set[int] = set()
    for i in order:
        if kept and float(np.max(vecs[kept] @ vecs[i])) >= threshold:
            dropped.add(i)
        else:
            kept.append(i)
    return dropped


_WORD = re.compile(r"[^\W\d_]{4,}", re.UNICODE)
# Words that say nothing about a topic (YouTube boilerplate in English / French).
_STOP = {"official", "video", "music", "with", "from", "this", "that", "what", "your", "pour", "avec",
         "dans", "les", "des", "une", "full", "part", "episode", "live", "new", "audio", "officiel",
         "officielle", "lyrics", "paroles", "clip", "ultra", "remastered", "remaster", "version", "feat",
         "compilation", "vidéo", "edit", "extended", "visualizer", "trailer", "teaser", "best", "mix"}


def discover_interests(item_titles: list[str], assign: np.ndarray, centroids: np.ndarray,
                       centroid_weights: np.ndarray, interest_vecs: np.ndarray,
                       min_items: int = 3, max_similarity: float = 0.35,
                       item_vecs: np.ndarray | None = None) -> list[dict[str, Any]]:
    """Taste profiles that none of the picked interests cover: suggest them as new interests.

    Described by their most typical video (closest to the profile's centre), plus words that
    repeat across the group, e.g. "walnut workbench" for a woodworking habit.
    """
    out = []
    covered = max_sim(centroids, interest_vecs) if len(interest_vecs) else np.zeros(len(centroids))
    for j in np.argsort(-centroid_weights):
        idx = np.where(assign == j)[0]
        if len(idx) < min_items or covered[j] >= max_similarity:
            continue
        if item_vecs is not None:
            idx = idx[np.argsort(-(item_vecs[idx] @ centroids[j]))]
        members = list(dict.fromkeys(item_titles[i] for i in idx))  # same video twice counts once
        if len(members) < min_items:
            continue
        words = lambda t: [w.lower() for w in _WORD.findall(t) if w.lower() not in _STOP]  # noqa: E731
        counts = Counter(w for t in members for w in set(words(t)))
        typical = words(members[0])
        repeated = [w for w, n in counts.most_common(4) if n >= 2]
        keywords = list(dict.fromkeys(typical[:3] + repeated))[:4]
        if not keywords:
            continue
        out.append({"label": " ".join(keywords[:3]), "query": " ".join(keywords), "examples": members[:3]})
    return out[:3]


# --------------------------------------------------------------------------- stage 2: learning

def _sigmoid(z: np.ndarray) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-np.clip(z, -30, 30)))


def train_ranker(x: np.ndarray, y: np.ndarray, l2: float = 1.0, iters: int = 400, lr: float = 0.5) -> dict[str, Any] | None:
    """Logistic regression with L2, standardised features. None if the data can't support it."""
    if len(y) < 30 or y.min() == y.max():
        return None
    mean, std = x.mean(axis=0), x.std(axis=0)
    std[std < 1e-6] = 1.0
    z = (x - mean) / std
    w = np.zeros(z.shape[1])
    b = 0.0
    n = len(y)
    for _ in range(iters):
        p = _sigmoid(z @ w + b)
        grad_w = z.T @ (p - y) / n + l2 * w / n
        grad_b = float(np.mean(p - y))
        w -= lr * grad_w
        b -= lr * grad_b
    p = _sigmoid(z @ w + b)
    return {"mean": mean.tolist(), "std": std.tolist(), "w": w.tolist(), "b": b, "n": int(n),
            "positives": int(y.sum()), "auc": round(auc(y, p), 3), "trainedAt": int(time.time() * 1000),
            "features": list(FEATURES)}


def predict(model: dict[str, Any] | None, x: np.ndarray) -> np.ndarray | None:
    if not model or model.get("features") != list(FEATURES) or len(x) == 0:
        return None
    z = (x - np.array(model["mean"])) / np.array(model["std"])
    return _sigmoid(z @ np.array(model["w"]) + model["b"])


def auc(y: np.ndarray, p: np.ndarray) -> float:
    """Probability that a random positive is ranked above a random negative."""
    pos, neg = p[y == 1], p[y == 0]
    if len(pos) == 0 or len(neg) == 0:
        return 0.5
    return float(((pos[:, None] > neg[None, :]).mean() + 0.5 * (pos[:, None] == neg[None, :]).mean()))


def model_weight(n_examples: int) -> float:
    """How much the learned ranker counts: 0 with no data, up to 0.7 with ~250+ examples."""
    return float(min(0.7, max(0.0, (n_examples - 30) / 300)))


def label_examples(events: list[dict[str, Any]], state: dict[str, Any], profile: dict[str, Any],
                   now_ms: int) -> dict[str, int]:
    """url -> 1 (good recommendation) / 0 (bad) from impressions + what happened afterwards."""
    shown: Counter = Counter()
    opened: set[str] = set()
    first_shown: dict[str, int] = {}
    for e in events:
        url = e.get("url")
        if e.get("type") == "shown":
            shown[url] += 1
            first_shown.setdefault(url, e.get("ts", now_ms))
        elif e.get("type") == "open":
            opened.add(url)
    history = {u: h for u, h in (state.get("history") or {}).items() if not h.get("deleted")}
    likes = {u: l for u, l in (state.get("likes") or {}).items() if not l.get("deleted")}
    not_interested = set(profile.get("notInterested") or [])
    labels: dict[str, int] = {}
    for url, count in shown.items():
        rating = (likes.get(url) or {}).get("rating") or 0
        h = history.get(url)
        dur, pos = (h or {}).get("durationMs") or 0, (h or {}).get("positionMs") or 0
        ratio = pos / dur if dur > 0 else 0.0
        if rating < 0 or url in not_interested:
            labels[url] = 0
        elif rating > 0 or ratio >= 0.5 or (url in opened and ratio >= 0.3):
            labels[url] = 1
        elif h is not None and dur > 60_000 and 0 < pos <= 10_000:
            labels[url] = 0  # opened and closed almost immediately
        elif url not in opened and h is None and count >= 2 and now_ms - first_shown[url] > 6 * 3600_000:
            labels[url] = 0  # shown repeatedly, never chosen
    return labels


def thompson(groups: list[str], outcomes: dict[str, tuple[int, int]], rng: np.random.Generator) -> dict[str, float]:
    """A sampled success rate per source group: good sources get more room, new ones get tried."""
    out = {}
    for g in set(groups):
        good, bad = outcomes.get(g, (0, 0))
        out[g] = float(rng.beta(good + 1, bad + 1))
    return out


class EventLog:
    """Append-only JSON-lines log of impressions/opens sent by the app (bounded)."""

    MAX_LINES = 50_000

    def __init__(self, path: str):
        self.path = path
        self._lock = threading.Lock()

    def append(self, events: list[dict[str, Any]]) -> int:
        with self._lock:
            with open(self.path, "a", encoding="utf-8") as f:
                for e in events:
                    f.write(json.dumps(e, ensure_ascii=False) + "\n")
            self._trim()
        return len(events)

    def load(self) -> list[dict[str, Any]]:
        try:
            with open(self.path, encoding="utf-8") as f:
                return [json.loads(line) for line in f if line.strip()]
        except FileNotFoundError:
            return []

    def _trim(self) -> None:
        if os.path.getsize(self.path) < 8 * 1024 * 1024:
            return
        with open(self.path, encoding="utf-8") as f:
            lines = f.readlines()[-self.MAX_LINES:]
        tmp = self.path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            f.writelines(lines)
        os.replace(tmp, self.path)


_URL = re.compile(r"^https://(www\.|m\.)?(youtube\.com|youtu\.be)/")


def clean_events(raw: Any, now_ms: int) -> list[dict[str, Any]]:
    """Validates events from the app: {url, type: shown|open|watch, ts, device, seconds (watch)}."""
    if not isinstance(raw, dict) or not isinstance(raw.get("events"), list):
        raise ValueError("expected {\"events\": [...]}")
    out = []
    for e in raw["events"][:500]:
        if not isinstance(e, dict) or e.get("type") not in ("shown", "open", "watch"):
            continue
        url = e.get("url")
        if not isinstance(url, str) or len(url) > 500 or not _URL.match(url):
            continue
        ts = e.get("ts")
        ts = ts if isinstance(ts, int) and 0 < ts <= now_ms + 3600_000 else now_ms
        device = e.get("device") if e.get("device") in ("phone", "tv") else "phone"
        item = {"url": url, "type": e["type"], "ts": ts, "device": device}
        if e["type"] == "watch":  # seconds actually watched (Kids mode time limit, statistics)
            secs = e.get("seconds")
            if not isinstance(secs, int) or not 0 < secs <= 600:
                continue
            item["seconds"] = secs
        out.append(item)
    return out
