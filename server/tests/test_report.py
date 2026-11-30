import os
import sys
import time
from datetime import datetime, timedelta

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import report  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
NOW = datetime(2026, 11, 18, 20, 0).timestamp()


def at(days_ago, hour=18):
    d = datetime.fromtimestamp(NOW) - timedelta(days=days_ago)
    return int(d.replace(hour=hour).timestamp() * 1000)


HISTORY = {
    "u1": {"title": "Bluey S2 E3", "uploader": "Bluey"},
    "u2": {"title": "Lego build", "uploader": "Lego"},
    "u3": {"title": "Old show", "uploader": "Old Channel"},
}


def test_profile_week():
    events = [
        {"type": "watch", "url": "u1", "seconds": 600, "ts": at(0)},
        {"type": "watch", "url": "u1", "seconds": 600, "ts": at(1)},
        {"type": "watch", "url": "u2", "seconds": 300, "ts": at(2)},
        {"type": "watch", "url": "u2", "seconds": 300, "ts": at(10)},   # before the week: Lego not new
        {"type": "watch", "url": "u3", "seconds": 900, "ts": at(40)},   # too old to matter
        {"type": "shown", "url": "u1", "ts": at(0)},                    # not watch time
    ]
    kid = {"id": "lina", "name": "Lina", "kind": "kid", "kids": {"dailyMinutes": 60}}
    r = report.profile_report(kid, events, HISTORY, days=7, now=NOW)
    assert r["totalMinutes"] == 25
    assert [d["minutes"] for d in r["days"]][-3:] == [5, 10, 10]
    assert r["topChannels"][0] == {"name": "Bluey", "minutes": 20}
    assert r["topVideos"][0]["title"] == "Bluey S2 E3"
    assert r["newChannels"] == ["Bluey"] and r["dailyLimitMinutes"] == 60 and r["videos"] == 2


def test_household_sorted_and_metrics(tmp_path, monkeypatch):
    h = report.household_report([
        ({"id": "home", "name": "Dad"}, [{"type": "watch", "url": "u2", "seconds": 120, "ts": at(0)}], HISTORY),
        ({"id": "lina", "name": "Lina", "kind": "kid"}, [{"type": "watch", "url": "u1", "seconds": 1200, "ts": at(0)}], HISTORY),
    ], days=7, now=NOW)
    assert [p["name"] for p in h["profiles"]] == ["Lina", "Dad"] and h["totalMinutes"] == 22

    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    monkeypatch.setenv("BIPPLAY_METRICS_TOKEN", "m" * 32)
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    main.feeds.add_events({"events": [{"type": "watch", "url": "https://www.youtube.com/watch?v=aaaaaaaaaaa",
                                       "seconds": 120, "ts": int(time.time() * 1000)}]})
    r = c.get("/report", headers=AUTH).json()
    assert r["profiles"][0]["totalMinutes"] == 2 and len(r["profiles"][0]["days"]) == 7
    text = c.get("/metrics", headers={"Authorization": "Bearer " + "m" * 32}).text
    assert 'bipplay_watch_minutes_today{profile=' in text
    assert c.get("/report").status_code == 401
