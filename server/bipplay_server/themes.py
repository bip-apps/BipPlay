"""Weekly themes: "Yanis watched mostly: dinosaurs, Minecraft, songs".

The BERTopic idea, without its heavy extras (UMAP, HDBSCAN, numba): the titles watched in the
period become meaning vectors (the multilingual model BipPlay already runs), similar ones are
grouped (weighted k-means on the sphere, weighted by watch time), and each group is named by the
words that are typical of it and not of the others (class-based TF-IDF, as BERTopic does).
"""
from __future__ import annotations

import math
import re
from collections import Counter, defaultdict
from typing import Any, Optional

import numpy as np

from .ml import spherical_kmeans

# Words that never make a good theme name (English, French, Arabic, YouTube's usual words).
STOP = set("""
a an the and or of to in on for with from by at is are be it this that my your our new best top full official video videos
episode episodes ep part season compilation hour hours minute minutes min live music song songs remix hd 4k 1080p shorts short
trailer vlog how what why who when where vs feat ft every ever all most more very like get got make made can will just one two three first last time day way kids kid children child baby toddler toddlers for fun funny cartoon cartoons
le la les un une des du de et ou en au aux pour avec sur dans par est sont ce cette mon ma mes ton ta tes son sa ses nouveau
nouvelle meilleur meilleure meilleurs meilleures plus tout tous toute toutes très comment quand pourquoi qui quoi fait faire complet compilation episode épisode saison partie enfants enfant bébé dessin anime animé dessins
في من على إلى عن مع هذا هذه كل أن ان او أو و ال حلقة الحلقة جديد كامل اطفال أطفال للأطفال للاطفال
""".split())

_WORD = re.compile(r"[^\W\d_][\w'’-]{2,}", re.UNICODE)


def _words(title: str) -> list[str]:
    return [w.strip("'’-").casefold() for w in _WORD.findall(title or "") if w.strip("'’-").casefold() not in STOP]


def _terms(title: str) -> set[str]:
    """Single words and word pairs in their natural order ("pink panther", "enquête exclusive")."""
    words = _words(title)
    return set(words) | {f"{a} {b}" for a, b in zip(words, words[1:]) if a != b}


def watch_themes(events: list[dict[str, Any]], history: dict[str, dict[str, Any]], since_ms: int,
                 embedder=None, max_themes: int = 3) -> list[dict[str, Any]]:
    """The main themes of what was watched since `since_ms`: [{"label", "share" (% of watch time)}]."""
    seconds: dict[str, float] = defaultdict(float)
    for e in events:
        if e.get("type") == "watch" and int(e.get("ts") or 0) >= since_ms and e.get("url"):
            seconds[e["url"]] += float(e.get("seconds") or 0)
    videos = [(u, (history.get(u) or {}).get("title") or "", s) for u, s in seconds.items() if s > 0]
    videos = [v for v in videos if v[1]]
    if len(videos) < 3 or embedder is None or not getattr(embedder, "available", False):
        return []
    titles = [t for _, t, _ in videos]
    w = np.array([s for _, _, s in videos], dtype=np.float64)
    x = embedder.embed(titles)
    k = int(np.clip(round(math.sqrt(len(videos) / 2)), 1, 6))
    _, assign = spherical_kmeans(x, w, k)

    # Class-based TF-IDF: words weighted by watch time inside each group, against all groups.
    tf: dict[int, Counter] = defaultdict(Counter)
    for (_, title, s), g in zip(videos, assign):
        for word in _terms(title):
            tf[int(g)][word] += s
    total_per_word = Counter()
    for c in tf.values():
        total_per_word.update(c)
    avg = np.mean([sum(c.values()) for c in tf.values()]) if tf else 1.0
    named: dict[str, float] = defaultdict(float)
    all_time = float(w.sum())
    for g in range(int(assign.max()) + 1):
        group_time = float(w[assign == g].sum())
        if group_time <= 0 or not tf[g]:
            continue
        scores = {word: f * math.log(1 + avg / total_per_word[word]) for word, f in tf[g].items()}
        ranked = sorted(scores.items(), key=lambda kv: -kv[1])
        # A word seen in only one short video isn't a theme.
        ranked = [(word, sc) for word, sc in ranked if tf[g][word] >= 0.25 * group_time or tf[g][word] >= 300]
        if not ranked:
            continue
        label, best = ranked[0]
        # A pair that is nearly as typical reads better than one word ("pink panther", not "panther").
        if " " not in label:
            pairs = [(t, sc) for t, sc in ranked if " " in t and label in t.split() and sc >= 0.85 * best]
            if pairs:
                label = pairs[0][0]
        named[label] += group_time
    themes = [{"label": label, "share": round(100 * t / all_time)} for label, t in named.items()]
    themes = [t for t in sorted(themes, key=lambda t: -t["share"]) if t["share"] >= 8]
    return themes[:max_themes]


def title_case(label: Optional[str]) -> Optional[str]:
    return label[:1].upper() + label[1:] if label else label
