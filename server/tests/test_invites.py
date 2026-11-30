"""Family invites: a parent's link sets BipPlay up on a new phone (family page + redeem at home)."""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server.invites import Invites  # noqa: E402
from test_family import AUTH, client, kid_headers, make_kid  # noqa: E402,F401

SERVER = "https://home.example.ts.net"
PAGE = {"X-BipPlay-Invite-Page": "page-token-123"}


def setup(main, monkeypatch):
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "https://photos.example.org")
    monkeypatch.setattr(main, "INVITE_PAGE_TOKEN", "page-token-123")


def code_of(url):
    return url.rsplit("/", 1)[1]


def test_invites_expire_and_work_once(tmp_path):
    now = [1000.0]
    inv = Invites(str(tmp_path / "i.json"), clock=lambda: now[0])
    code, entry = inv.create({"id": "sara", "name": "Sara"}, "Massi", SERVER)
    assert "hash" not in entry and entry["server"] == SERVER
    assert inv.find(code)["profile"] == "sara" and inv.find("nope") is None
    now[0] += 6 * 86400
    assert inv.redeem(code)["profile"] == "sara"
    assert inv.redeem(code) is None and inv.find(code) is None           # once
    code2, _ = inv.create({"id": "sara", "name": "Sara"}, "Massi")
    now[0] += 7 * 86400 + 1
    assert inv.redeem(code2) is None                                     # 7 days


def test_invite_a_new_kid_from_the_phone(client, monkeypatch):
    c, main = client
    body = {"name": "Lina", "kind": "kid", "kids": {"age": 6}, "server": SERVER}
    assert c.post("/invites", headers=AUTH, json=body).status_code == 503        # no family page set up
    setup(main, monkeypatch)
    assert c.post("/invites", headers=AUTH, json={**body, "server": "http://x"}).status_code == 400
    r = c.post("/invites", headers=AUTH, json=body).json()
    assert r["url"].startswith("https://photos.example.org/join/bipplay/") and r["profile"]["kind"] == "kid"
    code = code_of(r["url"])
    assert any(p["id"] == r["profile"]["id"] for p in c.get("/profiles", headers=AUTH).json()["profiles"])
    assert [i["name"] for i in c.get("/invites", headers=AUTH).json()["items"]] == ["Lina"]

    # The family page (BipPic server) asks with its own token; the app token is not enough.
    assert c.get(f"/invites/page/{code}", headers=AUTH).status_code == 404
    info = c.get(f"/invites/page/{code}", headers=PAGE).json()
    assert info["name"] == "Lina" and info["server"] == SERVER and info["kind"] == "kid" and info["age"] == 6
    assert c.get(f"/invites/page/{code}/app", headers=PAGE).status_code == 503   # no app fetched yet
    os.makedirs(os.path.join(main.DATA_DIR, "updates"), exist_ok=True)
    with open(os.path.join(main.DATA_DIR, "updates", "phone.apk"), "wb") as f:
        f.write(b"PK-apk")
    assert c.get(f"/invites/page/{code}/app", headers=PAGE).content == b"PK-apk"
    assert c.get("/invites/page/wrong-code", headers=PAGE).status_code == 404

    # The new phone, at home: the code gives the token and the profile, once.
    got = c.post("/invites/redeem", json={"code": code}).json()
    assert got["token"] == AUTH["Authorization"][7:] and got["profile"]["name"] == "Lina"
    assert c.post("/invites/redeem", json={"code": code}).status_code == 403
    assert c.get(f"/invites/page/{code}", headers=PAGE).status_code == 404       # used: the page says so
    assert c.get("/invites", headers=AUTH).json()["items"][0]["usedAt"]


def test_invite_an_existing_profile_and_rules(client, monkeypatch):
    c, main = client
    setup(main, monkeypatch)
    make_kid(c)
    r = c.post("/invites", headers=AUTH, json={"profile": "yanis", "server": SERVER}).json()
    assert r["profile"]["id"] == "yanis"
    assert c.post("/invites", headers=kid_headers(), json={"profile": "yanis", "server": SERVER}).status_code == 403
    assert c.post("/invites", headers=AUTH, json={"profile": "ghost", "server": SERVER}).status_code == 400
    iid = c.get("/invites", headers=AUTH).json()["items"][0]["id"]
    assert c.delete(f"/invites/{iid}", headers=AUTH).json()["ok"]
    assert c.post("/invites/redeem", json={"code": code_of(r["url"])}).status_code == 403


def test_share_with_a_friend_points_at_the_public_download_page(monkeypatch):
    """Owner, 2026-11-30: "share with others" = the apps with no link to this home."""
    from fastapi.testclient import TestClient
    from bipplay_server import main
    c = TestClient(main.app)
    auth = {"Authorization": f"Bearer {main.TOKEN}"}
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "https://photos.example.org")
    assert c.get("/share", headers=auth).json() == {"friends": "https://photos.example.org/family/get"}
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "")
    assert c.get("/share", headers=auth).json() == {"friends": None}
    assert c.get("/share").status_code in (401, 403)
