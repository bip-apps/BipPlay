"""Weekly themes: grouped by meaning, named by their typical words."""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server.themes import watch_themes  # noqa: E402


class FakeEmbedder:
    available = True
    TOPICS = (("dinosaur", "t-rex", "jurassic"), ("minecraft", "creeper"), ("piano", "lullaby"))

    def embed(self, texts):
        out = []
        for t in texts:
            v = np.array([sum(w in t.lower() for w in words) for words in self.TOPICS] + [0.05], dtype=np.float32)
            out.append(v / np.linalg.norm(v))
        return np.stack(out)


def test_themes_named_and_weighted():
    titles = ["Dinosaur facts: T-Rex", "Jurassic dinosaur song", "Biggest dinosaur ever",
              "Minecraft creeper house", "Minecraft survival island", "Piano lullaby for sleep"]
    history = {f"u{i}": {"title": t} for i, t in enumerate(titles)}
    secs = [900, 900, 600, 600, 400, 200]
    events = [{"type": "watch", "url": f"u{i}", "seconds": s, "ts": 10_000} for i, s in enumerate(secs)]
    themes = watch_themes(events, history, 0, FakeEmbedder())
    labels = [t["label"] for t in themes]
    assert labels[0].startswith("dinosaur") and any("minecraft" in l for l in labels)
    assert themes[0]["share"] > themes[1]["share"]
    assert watch_themes(events, history, 0, None) == []          # no model: no themes (nothing invented)
