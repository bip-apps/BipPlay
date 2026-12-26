import os
import sys
import zlib

import numpy as np

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import ml, moods, series  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}


def v(i, title, uploader="Echourouk TV"):
    return {"kind": "video", "url": f"https://www.youtube.com/watch?v={i}", "title": title,
            "uploader": uploader, "durationSec": 1500, "views": 1000}


def test_parse_episode_formats():
    p = series.parse_episode
    sultan = p("Sultan Achour S1 EP3 | عاشور العاشر الموسم 1 الحلقة 3")
    assert (sultan["key"], sultan["season"], sultan["episode"]) == ("sultan achour", 1, 3)
    assert p("Bluey | Season 3 | Episode 5")["season"] == 3 and p("Bluey | Season 3 | Episode 5")["key"] == "bluey"
    assert p("Saison 2 - Épisode 7 : Le retour")["episode"] == 7
    assert p("عاشور العاشر الحلقة ١٢")["episode"] == 12
    assert p("Les Rois Maudits - Partie 2")["episode"] == 2
    for not_episode in ("lofi hip hop radio", "90's Hip Hop Mix #01", "Top 10 electric cars 2026", "Film complet"):
        assert p(not_episode) is None, not_episode


def test_series_history_keeps_furthest_episode():
    history = {
        "u1": {"title": "Sultan Achour S1 EP1", "uploader": "Echourouk TV", "durationMs": 100, "positionMs": 100, "updatedAt": 1},
        "u3": {"title": "Sultan Achour S1 EP3", "uploader": "Echourouk TV", "durationMs": 100, "positionMs": 95, "updatedAt": 2},
        "u2": {"title": "Sultan Achour S1 EP2", "uploader": "Echourouk TV", "durationMs": 100, "positionMs": 100, "updatedAt": 3},
    }
    [last] = series.series_in_history(history)
    assert (last["episode"], last["finished"]) == (3, True)


def test_continue_list_resume_and_next():
    history = {
        "https://www.youtube.com/watch?v=a3": {"title": "Sultan Achour S1 EP3", "uploader": "Echourouk TV",
                                               "durationMs": 1_500_000, "positionMs": 1_490_000, "updatedAt": 5},
        "https://www.youtube.com/watch?v=b5": {"title": "Bluey | Season 2 | Episode 5", "uploader": "Bluey",
                                               "durationMs": 420_000, "positionMs": 120_000, "updatedAt": 9},
    }
    searched = []

    def search(q, n):
        searched.append(q)
        return [v("x", "Sultan Achour S1 EP5"), v("a4", "Sultan Achour S1 EP4 | الحلقة 4")]

    finder = series.SeriesFinder(search)
    rows = finder.continue_list(history, feed_items=[])
    assert rows[0]["reason"] == "Continue · S2 EP5" and rows[0]["positionMs"] == 120_000
    assert rows[1]["url"].endswith("a4") and rows[1]["reason"] == "Next episode available · S1 EP4"
    finder.continue_list(history, feed_items=[])
    assert len(searched) == 1                                  # cached: no second search


def test_next_episode_prefers_feed_and_season_rollover():
    last = {**series.parse_episode("Bluey | Season 2 | Episode 52"), "uploader": "Bluey"}
    feed = [v("s3e1", "Bluey | Season 3 | Episode 1", "Bluey")]
    finder = series.SeriesFinder(lambda q, n: (_ for _ in ()).throw(AssertionError("no search needed")))
    assert finder.next_episode(last, feed)["url"].endswith("s3e1")


def fake_embed(texts):
    axes = {"lofi": 0, "calm": 0, "relax": 0, "news": 1, "storm": 1, "journal": 1, "documentary": 2, "explained": 2}
    out = np.zeros((len(texts), ml.DIM), dtype=np.float32)
    for i, t in enumerate(texts):
        low = t.lower()
        for word, axis in axes.items():
            if word in low:
                out[i, axis] = 1.0
        # Deterministic, per-text "noise" axis (Python's hash() is randomised per run).
        out[i, 50 + zlib.crc32(low.encode()) % 300] = 0.05
    return out


def test_moods_rules_and_meaning():
    c = moods.MoodClassifier(ml.Embedder(None, None, backend=fake_embed))
    got = c.classify(["lofi calm relax beats", "Storm news tonight", "حنا عندنا رمي القلة😂",
                      "GAZO - KAT (Clip officiel)", "Sultan Achour S1 EP10", "random words"])
    assert got[2:5] == ["laugh", "music", "series"]
    assert got[0] == "chill" and got[1] == "news" and got[5] is None


def test_mood_shelves_keep_order_and_minimum():
    items = [{"url": f"u{i}", "mood": "chill" if i % 2 else "news"} for i in range(10)] + [{"url": "x", "mood": "laugh"}]
    shelves = moods.mood_shelves(items, min_items=4)
    assert [s["id"] for s in shelves] == ["mood:chill", "mood:news"]
    assert shelves[0]["urls"] == ["u1", "u3", "u5", "u7", "u9"]


def test_continue_and_next_episode_endpoints(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    monkeypatch.setattr(main.series_finder, "search", lambda q, n: [v("e4", "Sultan Achour S1 EP4")])
    monkeypatch.setattr(main.catalog, "enrich_dates", lambda vids, **kw: vids)
    r = c.get("/next-episode", params={"title": "Sultan Achour S1 EP3", "uploader": "Echourouk TV"}, headers=AUTH)
    assert r.json()["result"]["url"].endswith("e4")
    assert c.get("/next-episode", params={"title": "lofi radio"}, headers=AUTH).json() == {"result": None}
    c.post("/sync", headers=AUTH, json={"history": {"https://www.youtube.com/watch?v=e3": {
        "title": "Sultan Achour S1 EP3", "uploader": "Echourouk TV", "durationMs": 100, "positionMs": 99, "updatedAt": 7}}})
    rows = c.get("/continue", headers=AUTH).json()["results"]
    assert rows and rows[0]["reason"] == "Next episode available · S1 EP4"


def test_liked_episode_counts_as_watched():
    history = {"https://www.youtube.com/watch?v=e1": {"title": "Sultan Achour S1 EP1", "uploader": "Echourouk TV",
                                                      "durationMs": 1_887_000, "positionMs": 0, "updatedAt": 1}}
    finder = series.SeriesFinder(lambda q, n: [v("e2", "Sultan Achour S1 EP2")])
    assert finder.continue_list(history, []) == []                        # opened at 0:00, not liked
    rows = finder.continue_list(history, [], liked={"https://www.youtube.com/watch?v=e1"})
    assert rows[0]["url"].endswith("e2") and rows[0]["reason"] == "Next episode available · S1 EP2"


def test_uncertain_episode_is_labelled_for_review():
    history = {"https://www.youtube.com/watch?v=aaaaaaaaaaa": {
        "title": "River Stories S1 EP1", "uploader": "Studio", "uploaderUrl": "/channel/UCstudio",
        "positionMs": 590_000, "durationMs": 600_000, "updatedAt": 1}}
    candidate = v("bbbbbbbbbbb", "River Stories S1 EP2", "Other")
    finder = series.SeriesFinder(lambda q, n: [candidate])
    [row] = finder.continue_list(history, [])
    assert row["episodeMatch"] == "review" and row["reason"].startswith("Possible next episode")
    assert finder.strict_next_episode(series.series_in_history(history)[0]) is None


def test_episode_endpoint_returns_other_channel_only_as_suggestion(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib
    import bipplay_server.main as main
    importlib.reload(main)
    from fastapi.testclient import TestClient
    c = TestClient(main.app)
    possible = v("bbbbbbbbbbb", "River Stories S1 EP2", "Other")
    monkeypatch.setattr(main.series_finder, "search", lambda q, n: [possible])
    data = c.get("/next-episode", params={"title": "River Stories S1 EP1", "uploader": "Studio"}, headers=AUTH).json()
    assert data["series"] and data["result"] is None
    assert data["suggestion"]["url"] == possible["url"]
