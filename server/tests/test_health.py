import os
import sys

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import health  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
NOW = 1_800_000_000.0


def ev(engine, ok, minutes_ago=1, error=None, ms=900):
    return {"engine": engine, "ok": ok, "ms": ms, "error": error, "at": int((NOW - minutes_ago * 60) * 1000)}


def test_categories_keep_no_text():
    assert health.categorize("Sign in to confirm you're not a bot") == "bot"
    assert health.categorize("SocketTimeoutException: timeout") == "network"
    assert health.categorize("HTTP Error 403: Forbidden") == "forbidden"
    assert health.categorize("Unable to extract nsig function") == "format"
    assert health.categorize("Server error 503: something") == "other"
    assert health.categorize("Got an error message") == "other"  # "message" is not an age limit
    assert health.categorize(None) == ""


def test_broken_engine_goes_last_and_is_avoided(tmp_path):
    h = health.EngineHealth(str(tmp_path / "h.json"), clock=lambda: NOW)
    h.report([ev("NEWPIPE", False, m, "Unable to extract nsig") for m in (1, 3, 5, 8)] +
             [ev("BIPPLAY", True, m) for m in (2, 4, 6)] +
             [ev("SERVER", True, m, ms=3000) for m in (2, 9)], device="tv")
    s = h.summary()
    assert s["engines"]["NEWPIPE"]["status"] == "down"
    assert s["engines"]["NEWPIPE"]["failures"] == {"format": 4}
    assert s["order"][0] == "BIPPLAY" and s["order"][-1] == "NEWPIPE"
    assert s["avoid"] == ["NEWPIPE"]


def test_old_failures_fade_and_unknown_without_evidence(tmp_path):
    h = health.EngineHealth(None, clock=lambda: NOW)
    h.report([ev("NEWPIPE", False, 60 * 20) for _ in range(5)] + [ev("NEWPIPE", True, 2) for _ in range(3)])
    s = h.summary()["engines"]
    assert s["NEWPIPE"]["status"] == "ok"          # 20 h old failures barely count
    assert s["SERVER"]["status"] == "unknown"


def test_video_problems_and_bad_input_are_ignored():
    h = health.EngineHealth(None, clock=lambda: NOW)
    n = h.report([ev("NEWPIPE", False, 1, "Private video"), {"engine": "OTHER", "ok": True},
                  "junk", ev("BIPPLAY", False, 60 * 30)])   # older than 24 h
    assert n == 0


def test_sessions_give_stall_rates_and_probe_counts():
    h = health.EngineHealth(None, clock=lambda: NOW)
    h.report([{"engine": "BIPPLAY", "stage": "session", "playedMs": 1_800_000, "rebuffers": 3,
               "rebufferMs": 6000, "firstFrameMs": 800, "at": int(NOW * 1000)}])
    h.record_probe(False, 4.2, "HTTP Error 403")
    h.record_probe(False, 4.0, "HTTP Error 403")
    s = h.summary()
    assert s["engines"]["BIPPLAY"]["rebuffersPerHour"] == 6.0
    assert s["engines"]["BIPPLAY"]["rebufferMsPerMin"] == 200
    assert s["probe"]["failStreak"] == 2 and s["probe"]["category"] == "forbidden"
    assert s["engines"]["SERVER"]["failed"] == 2


def test_state_survives_restart(tmp_path):
    path = str(tmp_path / "h.json")
    h = health.EngineHealth(path, clock=lambda: NOW)
    h.report([ev("SERVER", True)])
    h.record_probe(True, 2.0)                      # forces a save
    again = health.EngineHealth(path, clock=lambda: NOW)
    assert again.summary()["engines"]["SERVER"]["ok"] == 2


def test_endpoints_and_metrics(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    monkeypatch.setenv("BIPPLAY_METRICS_TOKEN", "m" * 32)
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    r = c.post("/engine-report", headers=AUTH, json={"device": "tv", "events": [
        {"engine": "NEWPIPE", "ok": False, "error": "timeout", "ms": 8000},
        {"engine": "BIPPLAY", "ok": True, "ms": 700}]})
    assert r.json() == {"accepted": 2}
    assert c.post("/engine-report", headers=AUTH, json={"events": "nope"}).status_code == 400
    assert set(c.get("/engine-health", headers=AUTH).json()["order"]) == {"NEWPIPE", "BIPPLAY", "SERVER"}

    assert c.get("/metrics").status_code == 401
    assert c.get("/metrics", headers=AUTH).status_code == 401      # the app token can't read metrics
    text = c.get("/metrics", headers={"Authorization": "Bearer " + "m" * 32}).text
    assert 'bipplay_engine_lookups_24h{engine="BIPPLAY",result="ok"} 1' in text
    assert 'bipplay_engine_failures_24h{engine="NEWPIPE",category="network"} 1' in text
    assert "bipplay_up 1" in text and "bipplay_ytdlp_info{version=" in text
    assert 'bipplay_http_requests_total{method="POST",route="/engine-report",status="200"} 1' in text
    # The metrics token can't use the app.
    assert c.get("/engine-health", headers={"Authorization": "Bearer " + "m" * 32}).status_code == 401


def test_metrics_off_without_token(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    monkeypatch.delenv("BIPPLAY_METRICS_TOKEN", raising=False)
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    assert TestClient(main.app).get("/metrics", headers=AUTH).status_code == 404
