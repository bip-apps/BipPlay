import os
import random
import sys
import time

import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import family, recommend  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
BLUEY = {"url": "https://www.youtube.com/@BlueyOfficialChannel", "name": "Bluey - Official Channel"}


def vid(i, title, uploader, uploader_url=None, duration=300):
    return {"kind": "video", "url": f"https://www.youtube.com/watch?v={i}", "title": title, "uploader": uploader,
            "uploaderUrl": uploader_url, "durationSec": duration, "views": 1000}


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    return TestClient(main.app), main


def kid_headers(pid="yanis"):
    return {**AUTH, "X-BipPlay-Profile": pid}


def make_kid(c, **kids):
    rules = {"allowedChannels": [BLUEY], "dailyMinutes": 0, **kids}
    r = c.post("/profiles", headers=AUTH, json={"id": "yanis", "name": "Yanis", "kind": "kid", "kids": rules})
    assert r.status_code == 200, r.text
    return r.json()


def test_registry_home_pin_and_public_view(tmp_path):
    reg = family.ProfileRegistry(str(tmp_path / "profiles.json"))
    assert [p["id"] for p in reg.list()] == ["home"]
    assert reg.check_parent_pin(None) is True            # first setup: no PIN yet
    reg.upsert({"id": "home", "name": "Alex", "pin": "2468"})
    assert reg.parent_pin_required() and not reg.check_parent_pin("0000") and reg.check_parent_pin("2468")
    stored = reg.get("home")["pin"]
    assert "2468" not in str(stored) and stored["hash"] and stored["salt"]
    assert "pin" not in reg.list()[0] and reg.list()[0]["hasPin"] is True
    with pytest.raises(ValueError):
        reg.upsert({"id": "home", "name": "x", "kind": "kid"})   # Home stays adult
    with pytest.raises(ValueError):
        reg.delete("home")
    with pytest.raises(ValueError):
        reg.upsert({"name": "Kid", "pin": "12"})                # PIN must be 4-8 digits


def test_profiles_api_needs_parent_pin_once_set(client):
    c, _ = client
    assert c.get("/profiles", headers=AUTH).json()["parentPinSet"] is False
    assert c.post("/profiles", headers=AUTH, json={"id": "home", "name": "Dad", "pin": "1357"}).status_code == 200
    assert c.post("/profiles", headers=AUTH, json={"name": "Sara", "kind": "kid"}).status_code == 403
    ok = c.post("/profiles", headers={**AUTH, "X-BipPlay-Parent-Pin": "1357"}, json={"name": "Sara", "kind": "kid"})
    assert ok.status_code == 200 and ok.json()["id"] == "sara"
    assert c.post("/profiles/sara/unlock", headers=AUTH, json={"pin": "1357"}).json() == {"ok": True}
    assert c.post("/profiles/sara/unlock", headers=AUTH, json={"pin": "0000"}).json() == {"ok": False}
    assert c.delete("/profiles/sara", headers=AUTH).status_code == 403
    assert c.delete("/profiles/sara", headers={**AUTH, "X-BipPlay-Parent-Pin": "1357"}).status_code == 200


def test_each_profile_has_its_own_data(client):
    c, _ = client
    make_kid(c)
    like = {"likes": {"https://www.youtube.com/watch?v=1": {"title": "Bluey", "rating": 1, "updatedAt": 5}}}
    c.post("/sync", headers=kid_headers(), json=like)
    assert c.post("/sync", headers=AUTH, json={}).json()["likes"] == {}            # home untouched
    assert "https://www.youtube.com/watch?v=1" in c.post("/sync", headers=kid_headers(), json={}).json()["likes"]
    c.post("/search-history", headers=kid_headers(), json={"query": "bluey"})
    assert c.get("/search-history", headers=AUTH).json()["items"] == []
    assert c.get("/sync", headers={**AUTH, "X-BipPlay-Profile": "nobody"}).status_code in (404, 405)
    assert c.get("/feed", headers={**AUTH, "X-BipPlay-Profile": "nobody"}).status_code == 404


def test_kid_search_lists_and_playback_are_allowed_channels_only(client, monkeypatch):
    c, main = client
    make_kid(c)
    monkeypatch.setattr(main.catalog, "search", lambda *a: [vid("a", "Bluey ep 1", BLUEY["name"]),
                                                             vid("b", "Scary movie", "Horror TV")])
    monkeypatch.setattr(main.catalog, "enrich_dates", lambda v, **kw: v)
    titles = [v["title"] for v in c.get("/search", params={"q": "x"}, headers=kid_headers()).json()["results"]]
    assert titles == ["Bluey ep 1"]
    assert len(c.get("/search", params={"q": "x"}, headers=AUTH).json()["results"]) == 2   # adults unaffected
    assert c.get("/list", params={"url": "https://www.youtube.com/@HorrorTV"}, headers=kid_headers()).status_code == 403

    payload = {"uploader": "Horror TV", "uploaderUrl": "https://www.youtube.com/@HorrorTV", "ageLimit": 0, "streams": []}
    monkeypatch.setattr(main.extractor, "extract", lambda url: dict(payload))
    url = "https://www.youtube.com/watch?v=b"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403
    payload.update(uploader=BLUEY["name"], uploaderUrl=BLUEY["url"])
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    payload.update(ageLimit=18)
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403


def test_daily_limit_from_watch_events(client, monkeypatch):
    c, main = client
    make_kid(c, dailyMinutes=30)
    monkeypatch.setattr(main.extractor, "extract",
                        lambda url: {"uploader": BLUEY["name"], "uploaderUrl": BLUEY["url"], "ageLimit": 0})
    url = "https://www.youtube.com/watch?v=x"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    now = int(time.time() * 1000)
    events = [{"url": url, "type": "watch", "seconds": 600, "ts": now} for _ in range(3)]
    assert c.post("/events", headers=kid_headers(), json={"events": events}).json()["added"] == 3
    status = c.get("/kid-status", headers=kid_headers()).json()
    assert status["minutesUsed"] == 30 and status["allowed"] is False
    r = c.get("/extract", params={"url": url}, headers=kid_headers())
    assert r.status_code == 403 and "minutes" in r.json()["detail"]


def test_bedtime_window_wraps_midnight():
    kid = {"kind": "kid", "kids": {"bedtime": {"from": "20:30", "to": "07:00"}, "timeZone": "UTC", "dailyMinutes": 0}}
    import os
    if os.environ.get("TZ"):
        return  # kids rules follow the home server's zone then (tested below)
    at = lambda hh, mm: time.mktime(time.strptime(f"2026-11-18 {hh}:{mm}", "%Y-%m-%d %H:%M")) - time.timezone  # noqa: E731
    assert family.kid_status(kid, [], at(21, 0))["allowed"] is False
    assert family.kid_status(kid, [], at(6, 59))["allowed"] is False
    assert family.kid_status(kid, [], at(7, 0))["allowed"] is True
    assert family.kid_status(kid, [], at(15, 0))["allowed"] is True


def test_kid_feed_only_from_allowed_channels():
    profile = {"interests": [{"id": "x", "label": "X", "queries": ["anything"], "keywords": []}],
               "allowedChannels": [BLUEY]}

    def search(q, n):
        raise AssertionError("kids' feed must not search")

    def listing(url, n):
        assert url == BLUEY["url"]
        return {"entries": [vid("b1", "Bluey full episode", BLUEY["name"]), vid("b2", "Bluey: Camping", None)]}

    items = recommend.build_feed(profile, {}, search, listing, rng=random.Random(1), pause_s=0)
    assert sorted(i["title"] for i in items) == ["Bluey full episode", "Bluey: Camping"]
    assert all(i["reason"].startswith("New from") for i in items)


# ------------------------------------------------------------------ BipPlay picks (age-based)

NASA = "https://www.youtube.com/channel/UCLA_DiR1FfKNvjuUpBHmylQ"          # catalog: EN, 8-17, space
NUMBERBLOCKS = "https://www.youtube.com/channel/UCPlwvN0w4qFSP1FllALB92w"  # catalog: EN, 3-7, maths
SORCIER = "https://www.youtube.com/channel/UCENv8pH4LkzvuSV_qHIcslg"       # catalog: FR, 8-17


def kid(age=None, languages=(), **rules):
    return {"kind": "kid", "languages": list(languages), "kids": {"allowedChannels": [BLUEY], "age": age, **rules}}


def test_catalog_is_valid_and_matches_the_app_copy():
    cat = family.kids_catalog()
    assert cat["channels"] and all(len(v) == 2 for v in cat["topics"].values())
    urls = [c["url"] for c in cat["channels"]]
    assert len(urls) == len(set(urls))
    for c in cat["channels"]:
        assert c["url"].startswith("https://www.youtube.com/channel/UC"), c
        assert c["lang"] in family.LANGS and 3 <= c["minAge"] <= c["maxAge"] <= 17, c
        assert c["topics"] and set(c["topics"]) <= set(cat["topics"]), c
    app_copy = os.path.join(os.path.dirname(__file__), "..", "..", "core", "src", "main", "assets", "kids_catalog.json")
    if os.path.exists(app_copy):  # the server image has no app sources
        with open(app_copy, encoding="utf-8") as a, open(family._CATALOG_FILE, encoding="utf-8") as b:
            assert a.read() == b.read(), "update core/src/main/assets/kids_catalog.json too"


def test_picks_follow_age_language_and_parent_choices():
    assert family.kid_picks(kid(age=None)) == []                    # no age yet: hand-picked channels only
    urls = lambda p: {c["url"] for c in family.kid_picks(p)}        # noqa: E731
    assert NASA in urls(kid(age=8)) and NUMBERBLOCKS not in urls(kid(age=8))
    assert NUMBERBLOCKS in urls(kid(age=5)) and NASA not in urls(kid(age=5))
    assert SORCIER in urls(kid(age=10)) and SORCIER not in urls(kid(age=10, languages=["EN"]))
    assert NASA not in urls(kid(age=10, blockedPicks=[NASA]))
    assert urls(kid(age=10, suggestions=False)) == set()
    assert family.kid_picks({"kind": "adult", "kids": {"age": 10}}) == []
    both = family.kid_channels(kid(age=10))
    assert both[0]["url"] == BLUEY["url"] and any(c["url"] == NASA for c in both)
    assert family.allowed_channel(kid(age=10), "NASA", NASA)
    assert not family.allowed_channel(kid(age=10, blockedPicks=[NASA]), "NASA", NASA)
    assert not family.allowed_channel(kid(age=10), "Horror TV", "https://www.youtube.com/@HorrorTV")
    assert not family.allowed_channel(kid(age=10), None, None)


def test_kid_rules_are_cleaned():
    rules = family._clean_kids({"age": 40, "topics": ["space", "nope", "space"], "blockedPicks": ["http://evil", NASA],
                                "suggestions": "yes"})
    assert rules["age"] is None and rules["topics"] == ["space"] and rules["blockedPicks"] == [NASA]
    assert rules["suggestions"] is True
    assert family._clean_kids({"age": True})["age"] is None
    assert family._clean_kids({"age": 10, "suggestions": False})["suggestions"] is False


def test_kid_can_play_a_pick_for_their_age_once_set(client, monkeypatch):
    c, main = client
    make_kid(c)
    monkeypatch.setattr(main.extractor, "extract", lambda url: {"title": "Rocket launch: the bomb test", "uploader": "NASA",
                                                                 "uploaderUrl": NASA, "ageLimit": 0})
    url = "https://www.youtube.com/watch?v=n"
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403   # no age yet: a doubtful title waits for a parent
    make_kid(c, age=8, topics=["space"])
    saved = next(p for p in c.get("/profiles", headers=AUTH).json()["profiles"] if p["id"] == "yanis")
    assert saved["kids"]["age"] == 8 and saved["kids"]["topics"] == ["space"]
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 200
    make_kid(c, age=8, blockedPicks=[NASA])
    assert c.get("/extract", params={"url": url}, headers=kid_headers()).status_code == 403


def test_kid_feed_ranks_liked_topics_first_and_explains_picks():
    allowed = [{**BLUEY, "topics": []},
               {"url": NASA, "name": "NASA", "topics": ["space", "science"], "pick": True},
               {"url": NUMBERBLOCKS, "name": "Numberblocks", "topics": ["maths"], "pick": True}]
    profile = {"interests": [], "allowedChannels": allowed, "kidTopics": ["space"]}

    def listing(url, n):
        name = next(c["name"] for c in allowed if c["url"] == url)
        return {"entries": [vid(f"{name}{i}", f"{name} video {i}", name, url) for i in range(3)]}

    items = recommend.build_feed(profile, {}, lambda q, n: [], listing, rng=random.Random(1), pause_s=0)
    assert len(items) == 9
    assert items[0]["uploader"] == "NASA" and items[0]["reason"] == "Because you like space · NASA"
    reasons = {i["uploader"]: i["reason"] for i in items}
    assert reasons["Numberblocks"] == "Picked for you: Numberblocks"
    assert reasons[BLUEY["name"]].startswith("New from")


def test_kid_topics_are_learned_from_what_the_kid_enjoys():
    allowed = [{"url": NASA, "name": "NASA", "topics": ["space", "science"], "pick": True},
               {"url": NUMBERBLOCKS, "name": "Numberblocks", "topics": ["maths"], "pick": True}]
    now_ms = time.time() * 1000
    state = {"history": {"https://www.youtube.com/watch?v=n1": {
        "title": "Rockets", "uploader": "NASA", "durationMs": 600_000, "positionMs": 590_000, "updatedAt": now_ms}}}
    _, channels = recommend.learn({"interests": []}, state, now_ms / 1000)
    assert recommend.learned_kid_topics(allowed, channels) == {"space", "science"}
    assert recommend.learned_kid_topics(allowed, {}) == set()

    # With no topic chosen by a parent, NASA (watched to the end) comes first with a topic reason.
    profile = {"interests": [], "allowedChannels": allowed}

    def listing(url, n):
        name = next(c["name"] for c in allowed if c["url"] == url)
        return {"entries": [vid(f"{name}{i}", f"{name} video {i}", name, url) for i in range(3)]}

    items = recommend.build_feed(profile, state, lambda q, n: [], listing, rng=random.Random(1), pause_s=0)
    assert items[0]["uploader"] == "NASA" and items[0]["reason"].startswith("Because you like")


def test_server_version_matches_the_apps():
    """One version for apps and server: server/bipplay_server/VERSION is a copy of /VERSION."""
    import re
    here = os.path.dirname(__file__)
    server_copy = open(os.path.join(here, "..", "bipplay_server", "VERSION")).read().strip()
    assert re.fullmatch(r"\d+\.\d+\.\d+", server_copy)
    root = os.path.join(here, "..", "..", "VERSION")
    if os.path.exists(root):  # not in a server-only copy
        assert open(root).read().strip() == server_copy


def test_avatars_are_one_emoji():
    assert family._clean_avatar("🦊") == "🦊" and family._clean_avatar("👩🏽‍🚀") == "👩🏽‍🚀"
    assert family._clean_avatar("abc") is None and family._clean_avatar("") is None
    assert family._clean_avatar(5) is None and family._clean_avatar("🦊" * 20) is None


def test_learning_stars_count_finished_learning_videos(client):
    c, main = client
    make_kid(c, age=8)
    prof, ctx = main.household.context("yanis")
    now_ms = time.time() * 1000
    h = lambda title, up, pos, age_days=0: {"title": title, "uploader": up, "durationMs": 600_000,
                                            "positionMs": pos, "updatedAt": int(now_ms - age_days * 86_400_000)}
    w = lambda v: "https://www.youtube.com/watch?v=" + v * 11
    history = {w("a"): h("Planets", "NASA", 590_000),            # learning channel, finished: star
               w("b"): h("Planets 2", "NASA", 100_000),          # not finished
               w("c"): h("Old", "NASA", 600_000, age_days=10),   # last week
               w("d"): h("Dance", "GoNoodle | Get Moving", 600_000)}  # a pick, but not a learning topic
    assert family.learning_stars(prof, history) == 1
    ctx.store.merge_and_save({"history": history})
    kid = next(p for p in c.get("/profiles", headers=AUTH).json()["profiles"] if p["id"] == "yanis")
    assert kid["stars"] == 1
    # The weekly summary: for parents only, totals and stars.
    assert c.get("/report/summary", headers=kid_headers()).status_code == 403
    summary = c.get("/report/summary", headers=AUTH).json()
    assert summary["kids"][0]["stars"] == 1 and "minutes" in summary["kids"][0]


def test_profiles_share_the_home_wifi_address_and_avatar(client, monkeypatch):
    c, main = client
    monkeypatch.setenv("BIPPLAY_LAN_ADDRESS", "192.168.50.10")
    assert c.get("/profiles", headers=AUTH).json()["lan"] == "192.168.50.10"
    saved = c.post("/profiles", headers=AUTH, json={"id": "home", "name": "Dad", "avatar": "🦁"}).json()
    assert saved["avatar"] == "🦁"


def test_app_update_from_files_the_updater_left(client):
    c, main = client
    assert c.get("/app/update?which=phone", headers=AUTH).json() == {"available": False}
    assert c.get("/app/update?which=../x", headers=AUTH).status_code == 400
    os.makedirs(main.UPDATES_DIR, exist_ok=True)
    with open(os.path.join(main.UPDATES_DIR, "phone.apk"), "wb") as f:
        f.write(b"apk")
    with open(os.path.join(main.UPDATES_DIR, "phone.json"), "w") as f:
        f.write('{"version": "0.8.0", "build": 120}')
    info = c.get("/app/update?which=phone", headers=AUTH).json()
    assert info["available"] and info["version"] == "0.8.0" and info["build"] == 120 and info["size"] == 3
    assert c.get("/app/update/download?which=phone", headers=AUTH).content == b"apk"


def test_kids_time_follows_the_time_zone_with_summer_time(monkeypatch):
    """Owner, 2026-11-25: bedtime must be Pacific time, also after the summer-time change (not UTC,
    not a fixed offset saved months ago)."""
    from datetime import datetime
    from zoneinfo import ZoneInfo
    la = ZoneInfo("America/Los_Angeles")
    monkeypatch.setenv("TZ", "America/Los_Angeles")      # the home server's zone
    # Saved from a TV on Denver time, with an old fixed offset: home time still wins.
    kid = {"kind": "kid", "kids": {"bedtime": {"from": "20:30", "to": "07:00"}, "timeZone": "America/Denver",
                                   "utcOffsetMin": -420, "dailyMinutes": 0}}
    winter = datetime(2026, 12, 1, 21, 0, tzinfo=la).timestamp()     # 21:00 in Los Angeles
    summer = datetime(2026, 7, 1, 20, 0, tzinfo=la).timestamp()      # 20:00 (the old -480 offset says 19:00)
    summer_bed = datetime(2026, 7, 1, 20, 45, tzinfo=la).timestamp()
    assert family.kid_status(kid, [], winter)["allowed"] is False
    assert family.kid_status(kid, [], summer)["allowed"] is True
    assert family.kid_status(kid, [], summer_bed)["allowed"] is False
    # No time zone saved (older apps): the home server's zone, never UTC.
    old = {"kind": "kid", "kids": {"bedtime": {"from": "20:30", "to": "07:00"}, "utcOffsetMin": 0, "dailyMinutes": 0}}
    assert family.kid_status(old, [], winter)["allowed"] is False      # 21:00 at home (05:00 UTC)
    assert family.kid_status(old, [], datetime(2026, 12, 1, 12, 0, tzinfo=la).timestamp())["allowed"] is True
    # The time zone is kept when the profile is saved; unknown names are dropped.
    assert family._clean_kids({"timeZone": "America/Los_Angeles"})["timeZone"] == "America/Los_Angeles"
    assert family._clean_kids({"timeZone": "Mars/Base"})["timeZone"] is None


def test_offline_pin_enrollment_authority_and_epoch(tmp_path):
    reg = family.ProfileRegistry(str(tmp_path / "profiles.json"))
    ok, authority, initial = reg.verify_pin("home", "1111")
    assert ok and authority is None
    kid = reg.upsert({"name": "Example child", "kind": "kid", "pin": "1234"})
    assert not reg.check_pin(kid["id"], "9999")
    assert reg.verify_pin(kid["id"], "1234")[1] == "own"
    assert reg.pin_epoch() != initial
    reg.upsert({"id": "home", "name": "Parent", "pin": "2468"})
    ok, authority, epoch = reg.verify_pin(kid["id"], "2468")
    assert ok and authority == "parent"
    assert reg.verify_pin(kid["id"], "1234")[1] == "own"
    assert not reg.verify_pin("home", "1234")[0]
    reg.upsert({"id": "home", "color": "#AB8BFF"})
    assert reg.pin_epoch() == epoch
    reg.upsert({"id": "home", "pin": "8642"})
    assert reg.pin_epoch() != epoch and not reg.verify_pin("home", "2468")[0]


def test_offline_unlock_endpoint_opt_in(client):
    c, _ = client
    c.post("/profiles", headers=AUTH, json={"id": "home", "name": "Example", "pin": "1357"})
    result = c.post("/profiles/home/unlock?offline=true", headers=AUTH, json={"pin": "1357"}).json()
    assert result["ok"] and result["authority"] == "parent" and len(result["pinEpoch"]) == 64
    assert result["pinEpoch"] == c.get("/profiles", headers=AUTH).json()["pinEpoch"]
    assert set(result) == {"ok", "authority", "pinEpoch"}
