"""Circles (public apps only): presets, Friends, outside links, the switch."""
import os
import re
import sqlite3
import sys

import pytest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import circles  # noqa: E402
from test_family import AUTH, kid_headers, make_kid  # noqa: E402

DOMAIN = "https://videos.example.org"
VIDEOS = [{"url": "https://www.youtube.com/watch?v=jNQXAC9IVRw", "title": "Me at the zoo", "durationSec": 19},
          {"url": "https://youtu.be/dQw4w9WgXcQ", "title": "A song", "durationSec": 213, "uploader": "x"}]


def _load(monkeypatch, tmp_path, on=True, public_url=DOMAIN):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    monkeypatch.setenv("BIPPLAY_CIRCLES", "1" if on else "0")
    if public_url:
        monkeypatch.setenv("BIPPLAY_PUBLIC_URL", public_url)
    else:
        monkeypatch.delenv("BIPPLAY_PUBLIC_URL", raising=False)
    import importlib

    import bipplay_server.main as main
    importlib.reload(main)
    monkeypatch.setattr(main.time, "sleep", lambda s: None)     # wrong tokens wait 0.5 s: not in tests
    from fastapi.testclient import TestClient
    return TestClient(main.app, base_url="https://testserver"), main


@pytest.fixture()
def on(tmp_path, monkeypatch):
    return _load(monkeypatch, tmp_path)


def parent(pin="1357"):
    return {**AUTH, "X-BipPlay-Parent-Pin": pin}


def set_parent(c, name="Alex Parent", pin="1357"):
    assert c.post("/profiles", headers=AUTH, json={"id": "home", "name": name, "pin": pin}).status_code == 200


def friend_in(c, name="Sam"):
    """A parent invites a friend; the friend's phone joins. Returns (friend key headers, friend id)."""
    inv = c.post("/circles/friends/invites", headers=parent(), json={"name": name, "server": DOMAIN})
    assert inv.status_code == 200, inv.text
    got = c.post("/circles/friends/join", json={"code": inv.json()["code"], "device": "Pixel"}).json()
    fid = next(f["id"] for f in c.get("/circles/friends", headers=AUTH).json()["friends"] if f["name"] == name)
    return {"Authorization": "Bearer " + got["friend_key"]}, fid


# ---------- presets ----------

def test_presets_and_stricter_only_overrides():
    fam, fr, oth = (circles.resolve(x) for x in (circles.FAMILY, circles.FRIENDS, circles.OTHERS))
    assert fam.history and fam.tv and fam.kids_info and fam.names == "all"
    assert (fr.names, fr.profiles, fr.history, fr.tv, fr.kids_info, fr.offline, fr.likes) == \
        ("sharer_first", False, False, False, False, False, True)
    assert (oth.names, oth.offline, oth.likes, oth.expiry_days) == ("none", False, False, 7)
    assert circles.stricter_or_equal(oth, fr) and circles.stricter_or_equal(fr, fam)
    assert not circles.stricter_or_equal(fam, fr)
    assert circles.resolve(circles.FRIENDS, {"offline": True}).offline          # the owner's choice
    assert not circles.resolve(circles.FRIENDS, {"likes": False}).likes        # stricter: fine
    assert circles.resolve(circles.OTHERS, {"expiry_days": 30, "view_limit": 3}).view_limit == 3
    for bad in ({"names": "all"}, {"history": True}, {"tv": True}, {"kids_info": True}, {"profiles": True},
                {"view_limit": 2}, {"wat": 1}, {"offline": "yes"}):
        with pytest.raises(circles.PolicyError):
            circles.resolve(circles.FRIENDS, bad)
    for bad in ({"expiry_days": None}, {"expiry_days": 60}, {"expiry_days": 2}, {"offline": True}, {"likes": True},
                {"names": "sharer_first"}, {"view_limit": 0}):
        with pytest.raises(circles.PolicyError):
            circles.resolve(circles.OTHERS, bad)
    for name in (circles.FRIENDS, circles.OTHERS):
        with pytest.raises(circles.PolicyError) as e:
            circles.resolve(name, kid=True)
        assert e.value.kid and "Ask a parent" in str(e.value)
    assert circles.resolve(circles.FAMILY, kid=True).circle == "family"
    assert [c["name"] for c in circles.describe()] == ["family", "friends", "others"]
    # Unset: this build's default (off in the private repo; the public export flips CIRCLES_DEFAULT).
    assert circles.circles_enabled({}) is circles.CIRCLES_DEFAULT
    assert circles.circles_enabled({"BIPPLAY_CIRCLES": "0"}) is False
    assert circles.circles_enabled({"BIPPLAY_CIRCLES": "1"}) is True


def test_only_public_video_pages_are_kept():
    items = circles.clean_items(VIDEOS + [{"url": "https://m.youtube.com/watch?v=jNQXAC9IVRw&t=3", "title": "dup"},
                                          {"url": "https://www.youtube.com/shorts/abcdefghijk", "title": "a\x00b\nc"}])
    assert [x["url"] for x in items] == ["https://www.youtube.com/watch?v=jNQXAC9IVRw",
                                         "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                                         "https://www.youtube.com/watch?v=abcdefghijk"]
    assert set(items[1]) == {"url", "title", "durationSec"} and items[2]["title"] == "abc"
    for bad in ([], [{"url": "http://www.youtube.com/watch?v=jNQXAC9IVRw"}], [{"url": "https://example.org/watch?v=x"}],
                [{"url": "https://testserver/media/abc/f.mp4"}], "x"):
        with pytest.raises(circles.PolicyError):
            circles.clean_items(bad)


def test_internet_reachable_only_with_a_domain():
    assert circles.internet_reachable("https://videos.example.org") == (True, None)
    assert circles.internet_reachable("https://192.168.50.10:8443")[1] == circles.NOT_REACHABLE_IP
    assert circles.internet_reachable("https://100.101.102.103")[1] == circles.NOT_REACHABLE_TS
    assert circles.internet_reachable("https://box.tail1234.ts.net")[1] == circles.NOT_REACHABLE_TS
    assert circles.internet_reachable("https://server.lan")[1] == circles.NOT_REACHABLE_LOCAL
    assert circles.internet_reachable("")[0] is False


# ---------- the switch ----------

def test_switch_off_means_no_routes_no_role_no_tables(tmp_path, monkeypatch):
    c, main = _load(monkeypatch, tmp_path, on=False)
    paths = [getattr(r, "path", "") for r in main.app.routes]
    assert not [p for p in paths if p.startswith(("/circles", "/friend", "/s/"))]
    assert main.CIRCLES is False and not hasattr(main, "circles_store")
    assert c.get("/circles", headers=AUTH).status_code == 404
    assert c.post("/circles/friends/join", json={"code": "fr-" + "a" * 32}).status_code == 404
    assert not (tmp_path / "circles.db").exists()
    # The family is unchanged: invites, profiles and the rest answer as before.
    assert c.get("/profiles", headers=AUTH).status_code == 200


def test_switch_on(on, tmp_path):
    c, main = on
    assert main.CIRCLES is True and (tmp_path / "circles.db").exists()
    about = c.get("/circles", headers=AUTH).json()
    assert about["enabled"] and about["others"] == {"available": True, "reason": None}
    assert about["friends"]["available"] is True and about["friends"]["note"] is None


# ---------- Friends ----------

def test_friend_invite_join_and_parent_pin(on):
    c, _ = on
    make_kid(c)
    set_parent(c)
    body = {"name": "Sam Friend", "server": DOMAIN}
    assert c.post("/circles/friends/invites", headers=AUTH, json=body).status_code == 403          # parent PIN
    assert c.post("/circles/friends/invites", headers=parent("0000"), json=body).status_code == 403
    kid = {**kid_headers(), "X-BipPlay-Parent-Pin": "1357"}
    r = c.post("/circles/friends/invites", headers=kid, json=body)
    assert r.status_code == 403 and "Ask a parent" in r.json()["detail"]
    assert c.post("/circles/friends/invites", headers=parent(), json={**body, "server": "http://x.org"}).status_code == 400
    inv = c.post("/circles/friends/invites", headers=parent(), json=body).json()
    assert inv["code"].startswith("fr-")
    q = dict(x.split("=", 1) for x in inv["app_link"].split("?", 1)[1].split("&"))
    assert inv["app_link"].startswith("bipplay://invite?") and q["k"] == "friend" and q["f"] == "Alex"
    assert q["n"] == "Sam%20Friend" and q["c"] == inv["code"]
    # Not a family invite: the family's redeem refuses it (no family token for a friend).
    assert c.post("/invites/redeem", json={"code": inv["code"]}).status_code == 403
    listed = c.get("/circles/friends", headers=AUTH).json()
    assert [i["name"] for i in listed["invites"]] == ["Sam Friend"] and listed["friends"] == []
    got = c.post("/circles/friends/join", json={"code": inv["code"], "device": "Pixel"})
    assert got.status_code == 200
    got = got.json()
    assert got["role"] == "friend" and got["from"] == "Alex" and got["friend_key"].startswith("friend-")
    assert "token" not in got and AUTH["Authorization"][7:] not in str(got)
    assert c.post("/circles/friends/join", json={"code": inv["code"]}).status_code == 403            # once
    fk = {"Authorization": "Bearer " + got["friend_key"]}
    assert c.get("/friend/me", headers=fk).json() == {"role": "friend", "name": "Sam Friend", "from": "Alex"}
    assert c.get("/friend/playlists", headers=fk).json()["playlists"] == []
    assert c.get("/circles/friends", headers=AUTH).json()["friends"][0]["devices"] == 1
    assert c.get("/circles/friends", headers=kid_headers()).status_code == 403     # kids don't see friends


def test_friend_key_is_refused_by_every_family_route(on):
    c, main = on
    fk, _ = friend_in(c)
    public = ("/friend/", "/s/", "/circles/friends/join")
    checked = 0
    for route in main.app.routes:
        path = getattr(route, "path", "")
        if not getattr(route, "methods", None) or path.startswith(public) or path == "/pair" and "GET" in route.methods:
            continue
        url = re.sub(r"\{[^}]+\}", "1", path)
        for method in route.methods - {"HEAD", "OPTIONS"}:
            r = c.request(method, url, headers={**fk, "X-BipPlay-Profile": "home"}, json={})
            assert r.status_code >= 400, (method, path, r.status_code)
            assert "friend-" not in r.text and "Sam" not in r.text
            checked += 1
    assert checked > 50
    # And the family token is not a friend key.
    assert c.get("/friend/playlists", headers=AUTH).status_code == 401


def test_visibility_all_or_chosen_friends_and_what_friends_see(on):
    c, _ = on
    make_kid(c)
    set_parent(c)
    sam, sam_id = friend_in(c, "Sam")
    kim, kim_id = friend_in(c, "Kim")
    share = {"key": "liked", "title": "Our picks", "items": VIDEOS, "to": [sam_id]}
    r = c.put("/circles/friends/shares", headers=parent(), json=share)
    assert r.status_code == 200, r.text
    sid = r.json()["id"]
    assert [p["id"] for p in c.get("/friend/playlists", headers=sam).json()["playlists"]] == [sid]
    assert c.get("/friend/playlists", headers=kim).json()["playlists"] == []
    assert c.get(f"/friend/playlists/{sid}", headers=kim).status_code == 404
    got = c.get(f"/friend/playlists/{sid}", headers=sam).json()
    assert got["from"] == "Alex" and got["title"] == "Our picks" and got["offline"] is False
    assert [set(x) for x in got["items"]] == [{"n", "url", "title", "durationSec"}] * 2
    everything = str(c.get("/friend/playlists", headers=sam).json()) + str(got) + str(c.get("/friend/me", headers=sam).json())
    for private in ("Parent", "Yanis", "home", "yanis", "Kim", "history", "kids"):
        assert private not in everything
    # Same key: an update, not a second share; now for all friends (also later ones).
    r = c.put("/circles/friends/shares", headers=parent(), json={**share, "to": "all", "items": VIDEOS[:1]})
    assert r.json()["id"] == sid and r.json()["count"] == 1
    assert [p["id"] for p in c.get("/friend/playlists", headers=kim).json()["playlists"]] == [sid]
    assert c.get("/circles/friends/shares", headers=AUTH, params={"key": "liked"}).json()["to"] == "all"
    # Rules: chosen friends must exist; kids can't share; parent PIN.
    assert c.put("/circles/friends/shares", headers=parent(), json={**share, "to": ["f-0000000000000000"]}).status_code == 422
    assert c.put("/circles/friends/shares", headers=parent(), json={**share, "to": []}).status_code == 422
    assert c.put("/circles/friends/shares", headers=AUTH, json=share).status_code == 403
    kid = c.put("/circles/friends/shares", headers={**kid_headers(), "X-BipPlay-Parent-Pin": "1357"}, json=share)
    assert kid.status_code == 403 and "Ask a parent" in kid.json()["detail"]
    bad = c.put("/circles/friends/shares", headers=parent(), json={**share, "items": [{"url": "https://evil.example/x"}]})
    assert bad.status_code == 422


def test_likes_views_offline_copies_and_the_owners_list(on, monkeypatch):
    c, main = on
    sam, _ = friend_in(c, "Sam")
    sid = c.put("/circles/friends/shares", headers=AUTH, json={"key": "k", "title": "T", "items": VIDEOS}).json()["id"]
    c.get(f"/friend/playlists/{sid}", headers=sam)
    c.get(f"/friend/playlists/{sid}", headers=sam)
    assert c.post(f"/friend/playlists/{sid}/like", headers=sam, json={"liked": True}).json() == {"liked": True}
    assert c.get("/friend/playlists", headers=sam).json()["playlists"][0]["liked"] is True
    out = c.get("/circles/shares", headers=AUTH).json()["friends"][0]
    assert (out["views"], out["likes"], out["seen"], out["everyone"]) == (2, 1, ["Sam"], True)
    # Offline copies: off by default, whatever the server has downloaded.
    monkeypatch.setattr(main, "PREFETCH_ENABLED", True)
    monkeypatch.setattr(main.prefetch_cache, "payload", lambda url, *a: {"streams": [{"url": "/media/x/v.mp4"}], "title": "t"})
    assert c.get(f"/friend/playlists/{sid}/videos/0/copy", headers=sam).status_code == 403
    c.put("/circles/friends/shares", headers=AUTH, json={"key": "k", "title": "T", "items": VIDEOS, "offline": True})
    assert c.get(f"/friend/playlists/{sid}/videos/0/copy", headers=sam).json()["streams"][0]["url"] == "/media/x/v.mp4"
    # Likes off for a share: refused.
    c.put("/circles/friends/shares", headers=AUTH, json={"key": "k", "title": "T", "items": VIDEOS, "likes": False})
    assert c.post(f"/friend/playlists/{sid}/like", headers=sam, json={"liked": True}).status_code == 403
    # Stop: gone for friends at once.
    assert c.delete(f"/circles/friends/shares/{sid}", headers=AUTH).json()["ok"]
    assert c.get(f"/friend/playlists/{sid}", headers=sam).status_code == 404
    assert c.get("/circles/shares", headers=AUTH).json()["friends"] == []


def test_removing_a_friend_revokes_at_once(on):
    c, _ = on
    set_parent(c)
    sam, sam_id = friend_in(c, "Sam")
    assert c.get("/friend/me", headers=sam).status_code == 200
    assert c.delete(f"/circles/friends/{sam_id}", headers=AUTH).status_code == 403          # parent PIN
    assert c.delete(f"/circles/friends/{sam_id}", headers=parent()).json()["ok"]
    for path in ("/friend/me", "/friend/playlists"):
        assert c.get(path, headers=sam).status_code == 401
    assert c.get("/circles/friends", headers=AUTH).json()["friends"] == []
    assert c.delete(f"/circles/friends/{sam_id}", headers=parent()).status_code == 404


# ---------- Others: links ----------

def make_link(c, **extra):
    r = c.post("/circles/links", headers=AUTH, json={"title": "Road trip", "items": VIDEOS, **extra})
    assert r.status_code == 200, r.text
    return r.json()


def test_link_landing_list_headers_and_hashing(on, tmp_path):
    c, _ = on
    c.post("/profiles", headers=AUTH, json={"id": "home", "name": "Alex Parent"})
    made = make_link(c, expiry_days=1)
    assert made["link"].startswith(DOMAIN + "/s/") and made["policy"]["expiry_days"] == 1
    token = made["link"].rsplit("/", 1)[1]
    assert len(token) == 43
    db = sqlite3.connect(tmp_path / "circles.db")
    dump = "\n".join(db.iterdump())
    assert token not in dump and circles_hash(token) in dump
    path = f"/s/{token}"
    # Landing page first: a chat app's preview sees no video and doesn't count.
    land = c.get(path)
    assert land.status_code == 200 and "See the list" in land.text and "youtube" not in land.text
    h = land.headers
    assert "script-src" not in h["content-security-policy"] and "default-src 'none'" in h["content-security-policy"]
    assert h["referrer-policy"] == "no-referrer" and "noindex" in h["x-robots-tag"] and "no-store" in h["cache-control"]
    assert "<script" not in land.text.lower()
    assert c.get("/circles/shares", headers=AUTH).json()["links"][0]["views"] == 0
    opened = c.post(path, follow_redirects=False)
    assert opened.status_code == 303 and "httponly" in opened.headers["set-cookie"].lower()
    assert "secure" in opened.headers["set-cookie"].lower()
    page = c.get(path)
    assert "Me at the zoo" in page.text and "https://www.youtube.com/watch?v=dQw4w9WgXcQ" in page.text
    assert 'rel="noopener noreferrer nofollow"' in page.text and "<script" not in page.text.lower()
    for private in ("Alex", "Parent", "home", "kid", "/media/"):
        assert private not in page.text
    assert page.headers["referrer-policy"] == "no-referrer"
    assert c.get("/circles/shares", headers=AUTH).json()["links"][0]["views"] == 1
    # Wrong and malformed tokens: the same 404 page.
    assert c.get("/s/" + "A" * 43).status_code == 404 and c.get("/s/short").status_code == 404
    assert c.get("/s/" + "A" * 43).text == c.get("/s/short").text


def circles_hash(token):
    import hashlib
    return hashlib.sha256(token.encode()).hexdigest()


def test_link_view_limit_expiry_stop_and_stop_all(on, monkeypatch):
    c, main = on
    from fastapi.testclient import TestClient
    from bipplay_server import share_gateway
    one = make_link(c, view_limit=1)
    path = "/s/" + one["link"].rsplit("/", 1)[1]
    assert c.post(path, follow_redirects=False).status_code == 303
    assert "Me at the zoo" in c.get(path).text                     # the last view runs its half hour
    other = TestClient(main.app, base_url="https://testserver")    # someone else, later: no more views
    assert other.post(path, follow_redirects=False).status_code == 404
    links = {x["id"]: x for x in c.get("/circles/shares", headers=AUTH).json()["links"]}
    assert links[one["id"]]["state"] == "last_view" and links[one["id"]]["views"] == 1
    # Expiry: 7 days by default; after that, 404 and the list is deleted.
    week = make_link(c)
    wpath = "/s/" + week["link"].rsplit("/", 1)[1]
    assert c.get(wpath).status_code == 200
    real = share_gateway.now
    monkeypatch.setattr(share_gateway, "now", lambda: real() + 7 * 86400 + 5)
    assert c.get(wpath).status_code == 404 and c.get(path).status_code == 404
    states = {x["id"]: x["state"] for x in c.get("/circles/shares", headers=AUTH).json()["links"]}
    assert states == {one["id"]: "used_up", week["id"]: "expired"}
    monkeypatch.setattr(share_gateway, "now", real)
    # Stop one; Stop all (links and Friends shares).
    a, b = make_link(c), make_link(c)
    assert c.delete(f"/circles/links/{a['id']}", headers=AUTH).json()["ok"]
    assert c.get("/s/" + a["link"].rsplit("/", 1)[1]).status_code == 404
    c.put("/circles/friends/shares", headers=AUTH, json={"key": "k", "items": VIDEOS})
    got = c.post("/circles/stop-all", headers=AUTH).json()
    assert got == {"ok": True, "links": 1, "friends": 1}
    assert c.get("/s/" + b["link"].rsplit("/", 1)[1]).status_code == 404
    assert c.get("/circles/shares", headers=AUTH).json()["friends"] == []
    # Choices outside the circle's: refused.
    for bad in ({"expiry_days": 60}, {"expiry_days": 2}, {"view_limit": 0}):
        assert c.post("/circles/links", headers=AUTH, json={"items": VIDEOS, **bad}).status_code == 422


def test_links_only_with_a_domain(tmp_path, monkeypatch):
    c, _ = _load(monkeypatch, tmp_path, public_url="")
    for server, why in (("https://192.168.50.10:8443", circles.NOT_REACHABLE_IP),
                        ("https://box.tail1234.ts.net", circles.NOT_REACHABLE_TS)):
        about = c.get("/circles", headers=AUTH, params={"server": server}).json()
        assert about["others"] == {"available": False, "reason": why}
        assert about["friends"]["note"] == circles.FRIENDS_AWAY
        r = c.post("/circles/links", headers=AUTH, json={"items": VIDEOS, "server": server})
        assert r.status_code == 409 and r.json()["detail"] == why
    ok = c.post("/circles/links", headers=AUTH, json={"items": VIDEOS, "server": DOMAIN})
    assert ok.status_code == 200 and ok.json()["link"].startswith(DOMAIN + "/s/")


def test_kids_cant_share_outside(on):
    c, _ = on
    make_kid(c)
    about = c.get("/circles", headers=kid_headers()).json()
    assert about["others"]["available"] is False and "Ask a parent" in about["others"]["reason"]
    assert about["friends"]["available"] is False
    for method, path, body in (("POST", "/circles/links", {"items": VIDEOS}),
                               ("PUT", "/circles/friends/shares", {"key": "k", "items": VIDEOS}),
                               ("POST", "/circles/friends/invites", {"name": "X", "server": DOMAIN}),
                               ("GET", "/circles/shares", None), ("POST", "/circles/stop-all", None)):
        r = c.request(method, path, headers=kid_headers(), json=body)
        assert r.status_code == 403 and "Ask a parent" in r.json()["detail"], (path, r.text)
