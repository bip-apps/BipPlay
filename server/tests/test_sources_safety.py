"""Kids rules for the legal sources (sources_safety.py) and the /kids/check-items endpoint."""
import os
import re
import sys

import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import sources_safety as ss  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
KID = {**AUTH, "X-BipPlay-Profile": "yanis"}


def item(**kw):
    base = {"url": "https://images.nasa.gov/details/x", "title": "Mars rover landing", "uploader": "NASA",
            "source": "NASA", "trust": 95}
    return ss.clean_item({**base, **kw})


def test_score_numbers_match_the_phone():
    """core/.../sources/KidsScore.kt and this module use the same thresholds."""
    import glob
    root = os.path.join(os.path.dirname(__file__), "..", "..", "core", "src", "main", "java")
    paths = glob.glob(os.path.join(root, "**", "sources", "KidsScore.kt"), recursive=True)
    if not paths:
        pytest.skip("the app's sources are not next to the server here")
    text = open(paths[0], encoding="utf-8").read()
    for name in ("LITTLE_SHOW", "LITTLE_HOLD", "KID_SHOW", "KID_HOLD", "OLDER_NOTE"):
        m = re.search(rf"const val {name} = (\d+)", text)
        assert m and int(m.group(1)) == getattr(ss, name), name
    excluded = set(re.findall(r'"(\w+)"', text.split("EXCLUDED_SOURCES = setOf(")[1].split(")")[0]))
    assert excluded == ss.EXCLUDED_SOURCES


def test_trusted_sources_show_for_every_level():
    for level in ss.LEVELS:
        assert ss.assess(item(), level)[0] == ss.SHOW, level


def test_hard_words_and_adult_flags_hide_for_everyone():
    for level in ss.LEVELS:
        d, _, reasons, strong, _ = ss.assess(item(title="Horror movie night"), level)
        assert (d, strong) == (ss.HIDE, True) and "word" in reasons[0]
        assert ss.assess(item(adult=True), level)[0] == ss.HIDE
        assert ss.assess(item(source="vimeo"), level)[0] == ss.HIDE


def test_levels_little_kid_older():
    unknown = item(url="https://tilvids.com/w/abc", title="Garden tour", uploader="Some channel", source="PEERTUBE", trust=60)
    assert ss.assess(unknown, "little")[0] == ss.HOLD       # approved first: not clearly for little kids
    assert ss.assess(unknown, "kid")[0] == ss.SHOW          # a good score is enough
    soft = item(title="Pillow fort and a scary story", trust=60)
    assert ss.assess(soft, "kid")[0] == ss.HOLD
    d, _, _, _, note = ss.assess(soft, "older")
    assert d == ss.NOTE and "scary" in note                 # older: a small note, not a block


def test_pool_min_level_and_approvals():
    outside = item(source="COMMONS", trust=60, kidsPool=False)
    assert ss.assess(outside, "older")[0] == ss.HIDE
    assert ss.assess(outside, "kid", approved=True)[0] == ss.SHOW   # a parent's yes extends the pool
    film = item(source="BLENDER", minLevel="older")
    assert ss.assess(film, "kid")[0] == ss.HIDE and ss.assess(film, "older")[0] == ss.SHOW
    assert ss.assess(item(), "kid", blocked=True)[0] == ss.HIDE
    assert ss.assess(item(title="Horror"), "kid", approved=True)[0] == ss.HIDE


def test_meaning_model_lowers_or_hides():
    assert ss.assess(item(), "kid", p=0.05)[0] == ss.HIDE
    assert ss.assess(item(trust=60), "kid", p=0.2)[0] == ss.HOLD


def test_clean_item_rejects_bad_input():
    assert ss.clean_item({"url": "http://x"}) is None
    assert ss.clean_item("nope") is None
    assert ss.clean_item({"url": "https://x", "trust": "999"})["trust"] == 100


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    r = c.post("/profiles", headers=AUTH, json={"id": "yanis", "name": "Yanis", "kind": "kid",
                                                 "kids": {"allowedChannels": [], "dailyMinutes": 0, "age": 9}})
    assert r.status_code == 200, r.text
    return c, main


def test_endpoint_checks_a_kids_results_and_logs_near_the_line(client):
    c, main = client
    body = {"q": "space", "items": [
        {"url": "https://images.nasa.gov/details/a", "title": "Moon walk", "uploader": "NASA", "source": "NASA", "trust": 95},
        {"url": "https://commons.wikimedia.org/wiki/File:B.webm", "title": "Battle scene", "uploader": "X",
         "source": "COMMONS", "trust": 60, "kidsPool": False},
        {"url": "https://tilvids.com/w/c", "title": "Ghost stories from space", "uploader": "Y", "source": "PEERTUBE", "trust": 72},
    ]}
    r = c.post("/kids/check-items", headers=KID, json=body)
    assert r.status_code == 200, r.text
    d = {x["url"]: x["decision"] for x in r.json()["items"]}
    assert d["https://images.nasa.gov/details/a"] == "show"
    assert d["https://commons.wikimedia.org/wiki/File:B.webm"] == "hide"
    assert d["https://tilvids.com/w/c"] == "hold"
    log = main.kid_searches.of("yanis", 0)
    assert log[-1]["sources"] is True and log[-1]["q"] == "space"
    assert "Ghost stories from space" in log[-1]["near"]


def test_endpoint_refuses_harmful_searches_gently(client):
    c, main = client
    r = c.post("/kids/check-items", headers=KID, json={"q": "porn", "items": []})
    assert r.status_code == 200 and r.json()["refused"] is True
    assert main.kid_searches.of("yanis", 0)[-1]["outcome"] == "refused"


def test_endpoint_parent_approval_extends_the_pool(client):
    c, main = client
    url = "https://commons.wikimedia.org/wiki/File:C.webm"
    it = {"url": url, "title": "A river", "uploader": "Z", "source": "COMMONS", "trust": 60, "kidsPool": False}
    assert c.post("/kids/check-items", headers=KID, json={"purpose": "play", "items": [it]}).json()["items"][0]["decision"] == "hide"
    ask = main.kids_safety.ask({"id": "yanis", "name": "Yanis"}, {"url": url, "title": "A river"})
    main.kids_safety.answer(ask["id"], "video", "a parent")
    assert c.post("/kids/check-items", headers=KID, json={"purpose": "play", "items": [it]}).json()["items"][0]["decision"] == "show"


def test_grown_ups_get_everything(client):
    c, _ = client
    r = c.post("/kids/check-items", headers=AUTH, json={"q": "x", "items": [
        {"url": "https://tilvids.com/w/d", "title": "Horror", "uploader": "Y", "source": "PEERTUBE", "trust": 10}]})
    assert r.json()["items"][0]["decision"] == "show"


def test_youtube_and_sources_answers_make_one_search_entry(client):
    _, main = client
    main.kid_searches.add("yanis", "dinosaurs", "ok", 10, 0)
    main.kid_searches.add("yanis", "dinosaurs", "near", 3, 0, near=["T-rex fight"], sources=True)
    log = main.kid_searches.of("yanis", 0)
    assert len(log) == 1
    assert log[0]["shown"] == 13 and log[0]["outcome"] == "near" and log[0]["near"] == ["T-rex fight"]


def test_a_doubtful_sources_search_shows_at_most_three():
    vs = [{"url": f"u{i}", "decision": ss.SHOW, "score": 60 + i, "reasons": []} for i in range(5)]
    vs.append({"url": "fam", "decision": ss.SHOW, "score": 100, "reasons": ["a parent approved it"]})
    out = ss.cap_doubtful("zombie", vs)
    assert [v["url"] for v in out if v["decision"] == ss.SHOW] == ["u2", "u3", "u4", "fam"]
    assert all(v["decision"] == ss.HIDE for v in out[:2])
    assert ss.cap_doubtful("volcanoes", vs) == vs
