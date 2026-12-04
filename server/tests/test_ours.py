"""'Our videos': the family's own videos from its BipPic server, for the family only (ours.py)."""
import io
import json
import os
import sys
import urllib.error
import urllib.parse

import pytest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import circles, sources_safety  # noqa: E402
from bipplay_server.ours import HEADER, BipPicLink, describe  # noqa: E402
from test_circles import _load, friend_in, set_parent  # noqa: E402
from test_family import AUTH, kid_headers, make_kid  # noqa: E402

SHARED = "s" * 40
A = "00000001-0000-4000-8000-000000000000"
B = "00000002-0000-4000-8000-000000000000"
KIDS_HIDE = "00000003-0000-4000-8000-000000000000"   # in the family set, not in the kids set (as if BipPic said so)


class FakeResp(io.BytesIO):
    def __init__(self, data: bytes, status=200, headers=None):
        super().__init__(data)
        self.status = status
        self.headers = headers or {}

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


class FakeBipPic:
    """BipPic's /internal/videos as seen over the private network; records what it was asked."""

    def __init__(self):
        self.down = False
        self.asked = []

    def __call__(self, req, timeout=None):
        h = {k.lower(): v for k, v in req.header_items()}
        assert h.get(HEADER.lower()) == SHARED and "authorization" not in h
        assert not any(k.startswith(("x-forwarded", "cf-", "tailscale")) for k in h)   # nothing a proxy would add
        u = urllib.parse.urlsplit(req.full_url)
        assert u.netloc == "bippic:8790"
        aud = urllib.parse.parse_qs(u.query).get("audience", [""])[0]
        rng = h.get("range")
        self.asked.append((u.path, aud, rng))
        if self.down:
            raise urllib.error.URLError("refused")
        ids = [B, A] if aud == "kid" else [B, KIDS_HIDE, A]
        if u.path == "/internal/videos":
            items = [{"id": i, "taken": 1784023200000 - n * 86400000, "city": "Algiers" if i == A else None,
                      "country": "Algeria" if i == A else None, "ratio": 1.78, "durationSec": 12, "by": None}
                     for n, i in enumerate(ids)]
            return FakeResp(json.dumps({"items": items}).encode())
        vid = u.path.split("/")[3]
        if vid not in ids:
            raise urllib.error.HTTPError(req.full_url, 404, "Not Found", {}, None)
        if u.path.endswith("/picture"):
            return FakeResp(b"JPEG", headers={"content-type": "image/jpeg"})
        if rng:
            return FakeResp(b"0123456789", 206, {"content-type": "video/mp4", "content-range": "bytes 0-9/100",
                                                 "content-length": "10"})
        return FakeResp(b"x" * 100, 200, {"content-type": "video/mp4", "content-length": "100"})


@pytest.fixture()
def env(tmp_path, monkeypatch):
    c, main = _load(monkeypatch, tmp_path, on=True)
    fake = FakeBipPic()
    monkeypatch.setattr(main.ours_link, "base", "http://bippic:8790")
    monkeypatch.setattr(main.ours_link, "token", SHARED)
    monkeypatch.setattr(main.ours_link, "open", fake)
    main.ours_link.cache.clear()
    return c, main, fake


def test_family_token_required(env):
    c, _, _ = env
    for h in ({}, {"Authorization": "Bearer nope"}, {HEADER: SHARED}, {"X-BipPlay-Invite-Page": SHARED}):
        assert c.get("/ours", headers=h).status_code == 401
        assert c.get(f"/ours/v/{A}", headers=h).status_code == 401


def test_family_sees_its_videos_newest_first_and_plays_them(env):
    c, _, fake = env
    r = c.get("/ours", headers=AUTH).json()
    assert r["available"] and [x["id"] for x in r["items"]] == [B, KIDS_HIDE, A]
    a = r["items"][2]
    assert a["url"] == f"/ours/v/{A}" and a["title"].startswith("Algiers · ") and "Algeria" in a["caption"]
    assert "bippic" not in json.dumps(r)                        # BipPic's address never reaches the app
    one = c.get(f"/ours/v/{A}", headers=AUTH).json()
    assert one["stream"].startswith(f"/ours/media/{A}?a=family&")
    assert c.get(one["thumbnail"]).content == b"JPEG"
    full = c.get(one["stream"])
    assert full.status_code == 200 and len(full.content) == 100 and full.headers["content-type"] == "video/mp4"
    part = c.get(one["stream"], headers={"Range": "bytes=0-9"})
    assert part.status_code == 206 and part.headers["content-range"] == "bytes 0-9/100"
    assert fake.asked[-1] == (f"/internal/videos/{A}/stream", "family", "bytes=0-9")


def test_signed_links_only(env):
    c, _, _ = env
    one = c.get(f"/ours/v/{A}", headers=AUTH).json()
    bad = one["stream"].replace("sig=", "sig=0")
    assert c.get(bad).status_code == 404
    assert c.get(one["stream"].replace("a=family", "a=kid")).status_code == 404          # audience is signed
    assert c.get(one["stream"].replace(A, B)).status_code == 404                           # so is the video
    assert c.get(f"/ours/media/{A}").status_code == 404
    assert c.get(one["thumbnail"].replace("/picture/", "/media/")).status_code == 404     # kind is signed


def test_kid_profile_gets_the_kids_set_and_limits(env, monkeypatch):
    c, main, fake = env
    make_kid(c)
    r = c.get("/ours", headers=kid_headers()).json()
    assert [x["id"] for x in r["items"]] == [B, A] and fake.asked[-1][1] == "kid"
    assert c.get(f"/ours/v/{KIDS_HIDE}", headers=kid_headers()).status_code == 404
    one = c.get(f"/ours/v/{A}", headers=kid_headers()).json()
    assert "a=kid" in one["stream"] and c.get(one["stream"]).status_code == 200
    # Bedtime / daily limit: a kid's video doesn't start (grown-ups are not limited).
    monkeypatch.setattr(main, "kid_status", lambda p, e: {"allowed": p.get("kind") != "kid", "reason": "Bedtime"})
    gated = c.get(f"/ours/v/{A}", headers=kid_headers())
    assert gated.status_code == 403 and gated.json()["detail"] == "Bedtime"
    assert c.get(f"/ours/v/{A}", headers=AUTH).status_code == 200


def test_kids_rules_trust_only_real_family_videos(env):
    c, _, _ = env
    make_kid(c)
    page = "https://home.example.ts.net/ours/v/"
    items = [{"url": page + A, "title": "Algiers · 14 July 2026", "uploader": "Your family", "source": "OURS", "trust": 100},
             {"url": page + KIDS_HIDE, "title": "Video", "uploader": "Your family", "source": "OURS", "trust": 100},
             {"url": "https://www.youtube.com/watch?v=jNQXAC9IVRw", "title": "x", "uploader": "y", "source": "OURS", "trust": 100}]
    got = c.post("/kids/check-items", headers=kid_headers(), json={"purpose": "play", "items": items}).json()["items"]
    assert [x["decision"] for x in got] == ["show", "hide", "hide"]


def test_bippic_down_or_not_set_up_means_nothing(env, monkeypatch):
    c, main, fake = env
    fake.down = True
    assert c.get("/ours", headers=AUTH).json() == {"available": False, "items": []}
    assert c.get(f"/ours/v/{A}", headers=AUTH).status_code == 404
    monkeypatch.setattr(main.ours_link, "token", "")
    main.ours_link.cache.clear()
    assert c.get("/ours", headers=AUTH).json() == {"available": False, "items": []}


def test_friend_key_and_outside_links_never_see_them(env):
    c, _, _ = env
    set_parent(c)
    fk, _ = friend_in(c)
    assert c.get("/ours", headers=fk).status_code == 401
    assert c.get(f"/ours/v/{A}", headers=fk).status_code == 401
    # A shared playlist only keeps public YouTube pages: a family video can't go into a share.
    with pytest.raises(circles.PolicyError):
        circles.clean_items([{"url": f"https://videos.example.org/ours/v/{A}", "title": "Algiers"}])
    r = c.post("/circles/links", headers={**AUTH, "X-BipPlay-Parent-Pin": "1357"},
               json={"title": "x", "days": 7, "videos": [{"url": f"https://videos.example.org/ours/v/{A}", "title": "a"}]})
    assert r.status_code in (400, 403, 422)


def test_link_needs_a_long_token_and_no_proxy(monkeypatch):
    assert not BipPicLink("http://bippic:8790", "short").configured
    assert not BipPicLink("", SHARED).configured
    assert BipPicLink("http://bippic:8790", SHARED).configured


def test_describe():
    t, cap = describe({"taken": 1784023200000, "city": "Algiers", "country": "Algeria", "by": "Amina"})
    assert t == "Algiers · 14 July 2026" and cap == "Tuesday 14 July 2026 · Algiers, Algeria · Amina"
    assert describe({"taken": 1784023200000})[0] == "Video · 14 July 2026"


def test_sources_safety_ours_rule():
    item = sources_safety.clean_item({"url": "https://h/ours/v/x", "title": "Beach", "source": "OURS", "trust": 0})
    assert sources_safety.assess(item, "little", family=True)[0] == sources_safety.SHOW
    assert sources_safety.assess(item, "little", family=False)[0] == sources_safety.HIDE
    assert sources_safety.assess(item, "little", family=True, blocked=True)[0] == sources_safety.HIDE
