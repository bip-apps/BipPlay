import os
import random
import sys

import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_ML"] = "false"  # tests use a fake embedder, never download the model
os.environ["BIPPLAY_FEED_THREAD"] = "false"

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import recommend  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
NOW = 1_800_000_000.0  # seconds
NOW_MS = int(NOW * 1000)


def video(vid, title, uploader="Chan", views=1000, duration=300):
    return {"kind": "video", "url": f"https://www.youtube.com/watch?v={vid}", "title": title,
            "uploader": uploader, "durationSec": duration, "views": views, "thumbnail": None}


PROFILE = recommend.clean_profile({
    "interests": [
        {"id": "music.lofi", "label": "Lofi & chill", "queries": ["lofi beats"], "keywords": ["lofi"]},
        {"id": "science.space", "label": "Space", "queries": ["space documentary"], "keywords": ["space"]},
    ],
    "notInterested": ["https://www.youtube.com/watch?v=nope", "javascript:alert(1)"],
    "blockedChannels": ["Spam TV"],
})


def fake_search(results):
    def search(query, limit):
        return [dict(v) for v in results.get(query, [])]
    return search


def no_listing(url, limit):
    return {"entries": []}


def test_clean_profile_drops_junk():
    p = recommend.clean_profile({
        "interests": [{"id": "x", "queries": ["a"] * 20, "keywords": ["K"]}, "bad", {"no": "id"}],
        "notInterested": ["https://evil.com/x", "https://www.youtube.com/watch?v=1", 5],
        "blockedChannels": "not a list",
    })
    assert [i["id"] for i in p["interests"]] == ["x"]
    assert len(p["interests"][0]["queries"]) == 6
    assert p["interests"][0]["keywords"] == ["k"]
    assert p["notInterested"] == ["https://www.youtube.com/watch?v=1"]
    assert p["blockedChannels"] == []
    with pytest.raises(ValueError):
        recommend.clean_profile(["not", "an", "object"])


def test_likes_and_finished_videos_raise_interest_weight():
    state = {
        "history": {"https://www.youtube.com/watch?v=h": {
            "title": "Space documentary", "uploader": "Astro", "durationMs": 100_000,
            "positionMs": 95_000, "updatedAt": NOW_MS}},
        "likes": {
            "https://www.youtube.com/watch?v=l": {"title": "Lofi night", "uploader": "Lofi Girl",
                                                 "rating": 1, "updatedAt": NOW_MS},
            "https://www.youtube.com/watch?v=d": {"title": "Space hoax", "uploader": "Bad", "rating": -1,
                                                 "updatedAt": NOW_MS}},
    }
    weights, channels = recommend.learn(PROFILE, state, NOW)
    assert weights["music.lofi"] == pytest.approx(4.0)            # 1 + like 3
    assert weights["science.space"] == pytest.approx(0.1)          # 1 + finished 2 - dislike 3, floored
    assert channels["Lofi Girl"] > 0 > channels["Bad"]


def test_feed_filters_and_explains():
    results = {
        "lofi beats": [video("a", "Lofi beats to study"), video("w", "Lofi watched"),
                       video("nope", "Lofi not interested"), video("s", "Lofi spam", "Spam TV"),
                       video("live", "Lofi radio live", duration=0)],
        "space documentary": [video("b", "Space documentary", "Astro")],
    }
    state = {"history": {"https://www.youtube.com/watch?v=w": {
        "title": "Lofi watched", "durationMs": 100, "positionMs": 99, "updatedAt": NOW_MS}}}
    feed = recommend.build_feed(PROFILE, state, fake_search(results), no_listing,
                                now_s=NOW, rng=random.Random(1), pause_s=0)
    urls = [f["url"].rsplit("=", 1)[1] for f in feed]
    assert sorted(urls) == ["a", "b"]
    reasons = {f["url"].rsplit("=", 1)[1]: f["reason"] for f in feed}
    assert reasons["a"] == "Because you like Lofi & chill"


def test_subscriptions_and_likes_feed_discovery():
    state = {
        "subscriptions": {"https://www.youtube.com/channel/C": {"name": "Chan", "updatedAt": 1}},
        "likes": {"https://www.youtube.com/watch?v=l": {
            "title": "Kabyle guitar session", "uploader": "Idir Fan", "rating": 1, "updatedAt": NOW_MS,
            "uploaderUrl": "https://www.youtube.com/channel/K"}},
    }

    def listing(url, limit):
        if url.endswith("/C"):
            return {"entries": [video("n1", "Brand new upload", "Chan")]}
        return {"entries": [video("k1", "Another session", "Idir Fan")]}

    search = fake_search({"kabyle guitar session": [video("k2", "Kabyle guitar live", "Other")]})
    feed = recommend.build_feed({"interests": []}, state, search, listing, now_s=NOW,
                                rng=random.Random(1), pause_s=0)
    reasons = {f["url"].rsplit("=", 1)[1]: f["reason"] for f in feed}
    assert reasons["n1"] == "New from Chan"
    assert reasons["k1"].startswith("Because you liked")
    assert reasons["k2"].startswith("Because you liked")


def test_diversity_caps_channel_in_top():
    ranked = [{"uploader": "A", "score": 10 - i} for i in range(5)] + [{"uploader": "B", "score": 1}]
    out = recommend.diversify(ranked, top=3, per_channel=2)
    assert [c["uploader"] for c in out[:3]] == ["A", "A", "B"]


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    return TestClient(main.app), main


def test_profile_and_feed_endpoints(client):
    c, main = client
    assert c.post("/profile", json={"interests": []}).status_code == 401
    assert c.post("/profile", content=b"[1,2]", headers=AUTH).status_code == 400
    r = c.post("/profile", json={"interests": [
        {"id": "music.lofi", "label": "Lofi", "queries": ["lofi beats"], "keywords": ["lofi"]}]}, headers=AUTH)
    assert r.json() == {"ok": True, "interests": 1}

    empty = c.get("/feed", headers=AUTH).json()
    assert empty["items"] == [] and empty["generatedAt"] == 0

    main.feeds.search = fake_search({"lofi beats": [video("a", "Lofi beats")]})
    main.feeds.listing = no_listing
    assert main.feeds.rebuild_now() == 1
    built = c.get("/feed", headers=AUTH).json()
    assert built["generatedAt"] > 0 and built["items"][0]["reason"] == "Because you like Lofi"


def test_sync_keeps_likes(client):
    c, _ = client
    like = {"likes": {"https://www.youtube.com/watch?v=1": {"title": "x", "rating": 1, "updatedAt": 5}}}
    merged = c.post("/sync", json=like, headers=AUTH).json()
    assert merged["likes"]["https://www.youtube.com/watch?v=1"]["rating"] == 1
