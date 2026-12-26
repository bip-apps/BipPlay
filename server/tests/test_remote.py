import os
import sys
import threading
import time

import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import remote  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
TV = "tv-living-room-0001"
STATE = {"url": "https://www.youtube.com/watch?v=abc", "title": "Bluey", "positionMs": 61000,
         "durationMs": 420000, "playing": True}


def test_command_reaches_a_waiting_tv_at_once():
    hub = remote.RemoteHub()
    got = {}

    def tv():
        got["cmds"] = hub.poll(TV, "Living room TV", "tv", "home", STATE, wait_s=10)
        got["t"] = time.time()

    t = threading.Thread(target=tv)
    t.start()
    time.sleep(0.3)
    [dev] = hub.list("tv")
    assert dev["name"] == "Living room TV" and dev["nowPlaying"]["positionMs"] == 61000
    sent = time.time()
    assert hub.send(TV, remote.clean_command({"type": "seekBy", "deltaMs": 10000}), "Dad's phone")
    t.join(5)
    assert got["cmds"][0]["type"] == "seekBy" and got["cmds"][0]["from"] == "Dad's phone"
    assert got["t"] - sent < 1.0                        # delivered immediately, not after the wait


def test_poll_times_out_empty_and_offline_tv_refused():
    hub = remote.RemoteHub()
    assert hub.poll(TV, "TV", "tv", "home", None, wait_s=0.2) == []
    assert hub.send("unknown-device-1234", {"type": "pause"}) is None
    hub.devices[TV]["lastSeen"] = time.time() - remote.ONLINE_S - 1
    assert hub.list("tv") == [] and hub.send(TV, {"type": "pause"}) is None   # closed, no address known


def test_clean_command_validation():
    c = remote.clean_command
    assert c({"type": "play", "url": "https://www.youtube.com/watch?v=x", "positionMs": 5})["positionMs"] == 5
    assert c({"type": "key", "key": "ok"}) == {"type": "key", "key": "ok"}
    for bad in ({"type": "play", "url": "https://evil.com/x"}, {"type": "key", "key": "power"},
                {"type": "rm -rf"}, {"type": "text", "text": ""}, {"type": "seekBy", "deltaMs": "10"}):
        with pytest.raises(ValueError):
            c(bad)
    with pytest.raises(ValueError):
        remote.RemoteHub().poll("../etc", "x", "tv", "home", None, wait_s=0)


def test_remote_endpoints(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    assert c.get("/remote/devices").status_code == 401
    main.remote_hub.poll(TV, "Bedroom TV", "tv", "home", STATE, wait_s=0)
    devs = c.get("/remote/devices", headers=AUTH).json()["devices"]
    assert [d["name"] for d in devs] == ["Bedroom TV"]
    assert c.post("/remote/command", headers=AUTH, json={"target": TV, "type": "pause"}).json() == {"ok": True, "waking": False}
    assert c.post("/remote/command", headers=AUTH, json={"target": "nope-nope-1", "type": "pause"}).status_code == 404
    assert c.post("/remote/command", headers=AUTH, json={"target": TV, "type": "explode"}).status_code == 400
    r = c.post("/remote/poll", headers=AUTH, json={"device": TV, "name": "Bedroom TV", "state": STATE})
    assert [x["type"] for x in r.json()["commands"]] == ["pause"]



def test_closed_tv_is_woken_and_gets_the_command():
    hub = remote.RemoteHub()
    hub.poll(TV, "Living room TV", "tv", "home", None, wait_s=0, ip="192.168.50.66")
    hub.devices[TV]["lastSeen"] = time.time() - remote.ONLINE_S - 1          # app closed
    [dev] = hub.list("tv")
    assert not dev["online"] and dev["canWake"]
    assert hub.send(TV, remote.clean_command({"type": "play", "url": STATE["url"], "positionMs": 61000})) == "waking"
    assert hub.wake_wait(wait_s=0.2) == ["192.168.50.66"]                         # the helper opens the app
    assert hub.wake_wait(wait_s=0.1) == []
    cmds = hub.poll(TV, "Living room TV", "tv", "home", None, wait_s=0)        # app open again: it plays
    assert [c["type"] for c in cmds] == ["play"] and cmds[0]["positionMs"] == 61000
    hub.poll(TV, "x", "tv", "home", None, wait_s=0, ip="8.8.8.8")              # only home addresses
    assert hub.devices[TV]["ip"] == "192.168.50.66"


def test_continue_here_offers_the_last_video_from_another_device():
    hub = remote.RemoteHub()
    hub.poll("phone-of-dad-0001", "Dad's phone", "phone", "home", STATE, wait_s=0)
    last = hub.last_for("home", exclude_device=TV)
    assert last["url"] == STATE["url"] and last["positionMs"] == 61000 and last["deviceName"] == "Dad's phone"
    assert hub.last_for("home", exclude_device="phone-of-dad-0001") is None    # not to the same device
    assert hub.last_for("kid") is None                                         # per profile
    hub.last["home"]["at"] -= remote.LAST_S + 1
    assert hub.last_for("home", exclude_device=TV) is None                     # too old


def test_enqueue_rename_and_queue_state():
    c = remote.clean_command
    q = c({"type": "enqueue", "url": "https://www.youtube.com/watch?v=q1", "title": "Next one"})
    assert q["type"] == "enqueue" and q["title"] == "Next one"
    assert c({"type": "rename", "name": "  Bedroom TV "})["name"] == "Bedroom TV"
    with pytest.raises(ValueError):
        c({"type": "rename", "name": ""})
    hub = remote.RemoteHub()
    hub.poll(TV, "TV", "tv", "home", {**STATE, "queue": [{"title": "Next one", "by": "Dad"}]}, wait_s=0)
    assert hub.list("tv")[0]["nowPlaying"]["queue"] == [{"title": "Next one", "by": "Dad"}]


def test_update_request_is_online_capability_only_and_contains_no_url():
    hub = remote.RemoteHub()
    cmd = remote.clean_command({"type": "requestUpdate", "url": "https://example.invalid/anything.apk",
                                "package": "untrusted", "force": True})
    assert cmd == {"type": "requestUpdate"}
    assert hub.poll(TV, "Old TV", "tv", "home", None, wait_s=0) == []
    assert hub.send(TV, cmd) is None
    PHONE = "phone-00000001"
    hub.poll(PHONE, "Phone", "phone", "home", None, wait_s=0, supports_update=True)
    assert hub.send(PHONE, cmd) is None
    hub.poll(TV, "TV", "tv", "home", None, wait_s=0, supports_update=True, ip="192.168.1.20")
    assert hub.list("tv")[0]["supportsUpdate"] is True
    assert hub.send(TV, cmd, "Phone") == "sent"
    assert hub.send(TV, cmd, "Phone") == "sent"
    got = hub.poll(TV, "TV", "tv", "home", None, wait_s=0, supports_update=True)
    assert len(got) == 1 and got[0]["type"] == "requestUpdate"
    assert set(got[0]) == {"type", "from", "at"}
    hub.devices[TV]["lastSeen"] -= remote.ONLINE_S + 1
    assert hub.send(TV, cmd) is None  # no wake or deferred install request
    assert hub.wake_wait(wait_s=0) == []


def test_update_request_expires_or_is_discarded_if_tv_no_longer_supports_it():
    hub = remote.RemoteHub()
    cmd = remote.clean_command({"type": "requestUpdate"})
    hub.poll(TV, "TV", "tv", "home", None, wait_s=0, supports_update=True)
    hub.send(TV, cmd)
    hub.queues[TV][0]["at"] -= (remote.UPDATE_REQUEST_TTL_S + 1) * 1000
    assert hub.poll(TV, "TV", "tv", "home", None, wait_s=0, supports_update=True) == []
    hub.send(TV, cmd)
    assert hub.poll(TV, "TV", "tv", "kid", None, wait_s=0, supports_update=False) == []


def test_update_command_rejects_unauthenticated_and_kid_requests(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib
    import bipplay_server.main as main
    importlib.reload(main)
    from fastapi.testclient import TestClient
    c = TestClient(main.app)
    main.household.registry.upsert({"id": "sam", "name": "Sam", "kind": "kid"})
    main.remote_hub.poll(TV, "TV", "tv", "home", None, wait_s=0, supports_update=True)
    cmd = {"target": TV, "type": "requestUpdate"}
    assert c.post("/remote/command", json=cmd).status_code == 401
    assert c.post("/remote/command", headers={**AUTH, "X-BipPlay-Profile": "sam"}, json=cmd).status_code == 403
    assert c.post("/remote/command", headers=AUTH, json=cmd).status_code == 200
    assert [x["type"] for x in main.remote_hub.poll(
        TV, "TV", "tv", "home", None, wait_s=0, supports_update=True)] == ["requestUpdate"]
