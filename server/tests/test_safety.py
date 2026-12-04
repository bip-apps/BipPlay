"""Kids safety that learns: the model, parents' "Not OK", channel trust."""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server.safety import KidsSafety  # noqa: E402
from test_family import AUTH, BLUEY, client, kid_headers, make_kid, vid  # noqa: E402,F401


class FakeEmbedder:
    """Meaning vectors from two made-up directions: "kid things" and "scary things"."""
    available = True
    KID = ("kid", "learn", "cartoon", "toy", "song", "enfants", "dinosaur", "lego", "count", "story", "anime", "animals", "colors")
    BAD = ("horror", "scary", "fight", "kill", "gun", "sexy", "ghost", "zombie", "blood", "gore", "creepy", "violent")

    def embed(self, texts):
        out = []
        for t in texts:
            t = t.lower()
            v = np.array([sum(w in t for w in self.KID), sum(w in t for w in self.BAD), 0.3], dtype=np.float32)
            out.append(v / np.linalg.norm(v))
        return np.stack(out)


def test_model_learns_and_parents_block(tmp_path):
    s = KidsSafety(str(tmp_path), embedder=FakeEmbedder())
    p = s.p_safe(["Learn colors with a cartoon toy", "Scary horror fight"])
    assert p[0] > 0.7 and p[1] < 0.3
    v = {"url": "https://www.youtube.com/watch?v=x", "title": "Cartoon songs", "uploader": "Odd TV",
         "uploaderUrl": "https://www.youtube.com/@odd"}
    assert s.search_filter([v]) == [v]
    s.block(v, "channel", "Massi")
    assert s.blocked(v) and s.search_filter([v]) == []
    assert s._data()["labels"][-1]["y"] == 0
    key = s.blocked_list()[0]["key"]
    assert s.unblock(key) and not s.blocked(v)


def test_only_strong_reasons_count_against_a_channel(tmp_path):
    s = KidsSafety(str(tmp_path))
    pink = {"title": "Pink Panther Saves the Day", "uploader": "Official Pink Panther",
            "uploaderUrl": "https://www.youtube.com/@pink", "description": "creepy fights", "ageLimit": 0}
    assert s.play_ok(pink)                                   # no "for kids" word needed
    doubtful = dict(pink, title="Pink Panther and the ghost")
    for _ in range(5):
        assert s.play_verdict(doubtful).decision == "held"  # waits for a parent…
    assert not s.distrusted(pink) and s.play_ok(pink)        # …and doubt never bans the channel
    bad = dict(pink, title="Pink Panther jumpscare")
    assert s.play_verdict(bad).decision == "no"
    # One bad video never holds back the whole channel (owner, 2026-11-30: Pink Panther)…
    assert not s.distrusted(pink) and s.play_ok(pink)
    # …a second failure soon after does (failures are a real share of its checks).
    assert s.play_verdict(dict(bad, title="Pink Panther gore")).decision == "no"
    assert s.distrusted(pink) and s.play_verdict(pink).decision == "held"


def test_a_good_channel_with_one_old_failure_gets_a_fresh_start(tmp_path):
    import json
    (tmp_path / "kids_safety.json").write_text(json.dumps({"v": 2, "videos": {}, "channels": {}, "labels": [],
        "allowed": {}, "denied": {}, "asks": [],
        "trust": {"https://www.youtube.com/@pink": {"pass": 0, "fail": 1, "until": 4102444800}}}))
    s = KidsSafety(str(tmp_path))
    assert not s.distrusted({"uploaderUrl": "https://www.youtube.com/@pink", "uploader": "Official Pink Panther"})


def test_levels(tmp_path):
    from bipplay_server.safety import level_of
    s = KidsSafety(str(tmp_path), embedder=FakeEmbedder())
    plain = {"url": "u1", "title": "Top 10 cars", "uploader": "Auto News"}
    ghost = {"url": "u2", "title": "Ghost story at the cabin", "uploader": "Camp TV"}
    assert s.assess(plain, "kid", 0.5).decision == "ok"
    assert s.assess(plain, "little", 0.5).decision == "held"     # little ones: made for kids only
    assert s.assess(ghost, "kid", 0.5).decision == "held"
    assert s.assess(ghost, "older", 0.5).decision == "ok"        # one weak reason is not enough
    assert s.assess(ghost, "older", 0.05).decision == "no"
    assert level_of({"kids": {"age": 5}}) == "little" and level_of({"kids": {"age": 9}}) == "kid"
    assert level_of({"kids": {"age": 5, "level": "older"}}) == "older" and level_of({}) == "kid"


def test_old_state_is_cleaned_once(tmp_path):
    import json
    import time
    (tmp_path / "kids_safety.json").write_text(json.dumps({
        "trust": {"https://www.youtube.com/@pink": {"pass": 0, "fail": 5, "until": time.time() + 99999}},
        "labels": [{"text": "killer whale", "y": 0, "at": 1}, {"text": "horror", "y": 0, "at": 2},
                   {"text": "Bad video", "y": 0, "at": 3, "from": "parent"}, {"text": "Bluey", "y": 1, "at": 4}],
    }), encoding="utf-8")
    s = KidsSafety(str(tmp_path))
    assert not s.distrusted({"uploaderUrl": "https://www.youtube.com/@pink"})
    assert [x["text"] for x in s._data()["labels"]] == ["horror", "Bad video", "Bluey"]
    s.label("killer whale", 0)
    KidsSafety(str(tmp_path))                                     # only once
    assert len(s._data()["labels"]) == 4


def test_parent_blocks_from_the_report(client, monkeypatch):
    c, main = client
    make_kid(c)
    payload = {"title": "Bluey ep 1", "uploader": BLUEY["name"], "uploaderUrl": BLUEY["url"], "ageLimit": 0, "streams": []}
    monkeypatch.setattr(main.extractor, "extract", lambda url: dict(payload))
    url = "https://www.youtube.com/watch?v=b1"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    assert c.post("/kids/block", headers=kid_headers(), json={"url": url, "title": "Bluey ep 1"}).status_code == 403
    assert c.post("/kids/block", headers=AUTH, json={"url": url, "title": "Bluey ep 1"}).status_code == 200
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403    # even from an allowed channel
    items = c.get("/kids/blocked", headers=AUTH).json()["items"]
    assert items[0]["key"] == url
    c.delete("/kids/blocked", params={"key": url}, headers=AUTH)
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200


def test_a_doubtful_search_shows_at_most_three_quietly():
    from bipplay_server.safety import DOUBTFUL_SHOWN, HELD, NO, OK, Verdict, cap_doubtful
    vs = [Verdict(OK, ["no reason to doubt"]) for _ in range(5)] + [Verdict(OK, ["kid signal"]),
          Verdict(OK, ["a parent allowed it"]), Verdict(HELD, ["new channel"])]
    out = cap_doubtful("street fight", vs)
    shown = [i for i, r in enumerate(out) if r.decision == OK and "a parent allowed it" not in r.reasons]
    assert len(shown) == DOUBTFUL_SHOWN == 3
    assert 5 in shown                                   # the kid signal goes first
    assert out[6].decision == OK                         # a parent's approval doesn't count
    assert out[7].decision == HELD                       # held stays held (no extra parent requests)
    assert all(out[i].decision == NO for i in (2, 3, 4))  # the rest: hidden quietly
    assert cap_doubtful("dinosaurs", vs) == vs           # an ordinary search: unchanged
