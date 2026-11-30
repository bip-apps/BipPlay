"""Mood shelves: Chill, Learn, Laugh, News, Music, Sports.

Each mood is a few descriptive phrases (English / French / Arabic); a video gets the mood whose
phrases its title is closest to in meaning (same multilingual model as the feed), if close
enough. Shelves are then built from the prepared feed, keeping the feed's order.
"""

from __future__ import annotations

from typing import Any

import numpy as np

MOODS: dict[str, tuple[str, list[str]]] = {
    "chill": ("😌 Chill", ["calm relaxing music to study and sleep", "lofi chill beats", "ambient rain sounds",
                          "musique calme et relaxante", "موسيقى هادئة للاسترخاء"]),
    "learn": ("🎓 Learn", ["documentary explained science history", "how it works explained simply", "tutorial learn",
                          "documentaire expliqué", "وثائقي علمي شرح"]),
    "laugh": ("😂 Laugh", ["funny comedy sketch stand up", "best funny moments try not to laugh", "humour sketch drôle",
                          "مقاطع مضحكة كوميديا"]),
    "news": ("📰 News", ["news today report breaking", "journal télévisé actualité", "weather forecast storm",
                        "أخبار اليوم نشرة"]),
    "music": ("🎵 Music", ["music video song official", "best songs mix playlist compilation", "chanson clip officiel",
                          "أغنية كليب موسيقى"]),
    "sports": ("⚽ Sports", ["football match highlights all goals", "formula 1 grand prix race highlights",
                            "NBA basketball game highlights", "résumé du match de football buts", "ملخص مباراة كرة القدم"]),
    "series": ("🎬 Series & films", ["full movie film", "tv series episode season", "film complet en français",
                                    "série épisode", "مسلسل الحلقة كاملة", "فيلم كامل"]),
}
THRESHOLD = 0.30   # minimum similarity to call it this mood
MARGIN = 0.02      # and clearly closer than the second-best mood

# Clear signals that beat the meaning model (checked first).
_RULES: list[tuple[str, tuple[str, ...]]] = [
    ("laugh", ("😂", "🤣", "funny", "comedy", "humour", "humor", "drôle", "blague", "sketch", "prank", "مضحك", "ضحك", "كوميدي")),
    ("music", ("clip officiel", "official video", "official music video", "official audio", "lyrics", "paroles",
               "(audio)", "visualizer", "أغنية", "كليب")),
    ("series", ("film complet", "full movie", "مسلسل", "فيلم")),
]


class MoodClassifier:
    def __init__(self, embedder):
        self.embedder = embedder
        self.ids = list(MOODS)
        self._protos = None

    def _prototypes(self) -> np.ndarray:
        if self._protos is None:
            rows = []
            for mid in self.ids:
                vecs = self.embedder.embed(MOODS[mid][1])
                centre = vecs.mean(axis=0)
                rows.append(centre / max(np.linalg.norm(centre), 1e-9))
            self._protos = np.stack(rows)
        return self._protos

    def classify(self, titles: list[str]) -> list[str | None]:
        if not titles:
            return []
        from .series import parse_episode  # an episode is a series, whatever it is about
        sims = self.embedder.embed(titles) @ self._prototypes().T
        out = []
        for title, row in zip(titles, sims):
            low = (title or "").lower()
            rule = next((mid for mid, words in _RULES if any(w in low for w in words)), None)
            if rule is None and parse_episode(title or ""):
                rule = "series"
            if rule:
                out.append(rule)
                continue
            order = np.argsort(-row)
            best, second = row[order[0]], row[order[1]]
            out.append(self.ids[order[0]] if best >= THRESHOLD and best - second >= MARGIN else None)
        return out


def mood_shelves(items: list[dict[str, Any]], min_items: int = 4, per_shelf: int = 20) -> list[dict[str, Any]]:
    """Shelves of feed items per mood (feed order kept), biggest first."""
    shelves = []
    for mid, (title, _) in MOODS.items():
        urls = [i["url"] for i in items if i.get("mood") == mid][:per_shelf]
        if len(urls) >= min_items:
            shelves.append({"id": "mood:" + mid, "title": title, "urls": urls})
    return sorted(shelves, key=lambda s: -len(s["urls"]))
