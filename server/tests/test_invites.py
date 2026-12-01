"""Family invites: a parent's link sets BipPlay up on a new phone (family page + redeem at home)."""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from urllib.parse import parse_qs, urlsplit  # noqa: E402

from bipplay_server.invites import Invites, app_link, fingerprint  # noqa: E402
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
    assert c.get("/share", headers=auth).json()["friends"] == "https://photos.example.org/family/get"
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "")
    assert c.get("/share", headers=auth).json()["friends"] is None
    assert c.get("/share").status_code in (401, 403)


FP = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"


def link_params(link):
    assert link.startswith("bipplay://invite?")
    return {k: v[0] for k, v in parse_qs(urlsplit(link).query).items()}


def test_app_link_format():
    link = app_link("abc_DEF-123456789012345", SERVER)
    assert link == "bipplay://invite?c=abc_DEF-123456789012345&s=https%3A%2F%2Fhome.example.ts.net"
    kid = app_link("abc_DEF-123456789012345", "https://192.168.1.20:8443", kind="kid", name="Lina B", age=6,
                   lan="192.168.1.20", fp=FP)
    assert kid == ("bipplay://invite?c=abc_DEF-123456789012345&s=https%3A%2F%2F192.168.1.20%3A8443&l=192.168.1.20"
                   f"&fp={FP}&k=kid&n=Lina%20B&a=6")
    assert "&a=" not in app_link("c" * 24, SERVER, kind="kid", name="X", age=30)      # ages outside 3-17 dropped
    assert fingerprint(FP.upper()) == FP and fingerprint(":".join(FP[i:i + 2] for i in range(0, 64, 2))) == FP
    assert fingerprint(FP[:-1]) is None and fingerprint(FP[:-1] + "g") is None and fingerprint("") is None


def test_invite_without_family_page_gives_the_app_link(client, monkeypatch):
    """No BIPPLAY_INVITE_PAGE_URL (friend's server, public app): the invite still works, as the app link."""
    c, main = client
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "")
    monkeypatch.setenv("BIPPLAY_LAN_ADDRESS", "")
    r = c.post("/invites", headers=AUTH, json={"name": "Sam", "kind": "adult", "server": SERVER + "/"}).json()
    assert r["page_url"] is None and r["url"] == r["app_link"]
    p = link_params(r["app_link"])
    assert p["s"] == SERVER and "fp" not in p and "k" not in p and "l" not in p
    got = c.post("/invites/redeem", json={"code": p["c"]}).json()
    assert got["profile"]["name"] == "Sam"


def test_invite_links_with_page_and_fingerprint(client, monkeypatch):
    c, main = client
    setup(main, monkeypatch)
    monkeypatch.setattr(main, "TLS_FINGERPRINT", FP)
    monkeypatch.setenv("BIPPLAY_LAN_ADDRESS", "192.168.1.20")
    body = {"name": "Lina", "kind": "kid", "kids": {"age": 6}, "server": SERVER}
    r = c.post("/invites", headers=AUTH, json=body).json()
    assert r["url"] == r["page_url"] and r["page_url"].startswith("https://photos.example.org/join/bipplay/")
    p = link_params(r["app_link"])
    # A named server (Tailscale/domain) has a real certificate: no pin on its link, even with a fingerprint set.
    assert p["c"] == code_of(r["page_url"]) and p["s"] == SERVER and "fp" not in p and p["l"] == "192.168.1.20"
    home = link_params(c.post("/invites", headers=AUTH, json=dict(body, server="https://192.168.1.20:7443")).json()["app_link"])
    assert home["fp"] == FP                                       # a home IP address ("Home Wi-Fi only"): pinned
    assert p["k"] == "kid" and p["n"] == "Lina" and p["a"] == "6"
    assert c.get(f"/invites/page/{p['c']}", headers=PAGE).json()["fp"] == FP      # the family page can add it too



def test_the_pin_only_goes_on_links_to_a_home_ip_address():
    """A server with Home Wi-Fi AND Tailscale/domain access: the home certificate must not be pinned on a
    link to a name (it has a real certificate), or the phone couldn't connect (owner, 2026-11-30)."""
    from bipplay_server import invites
    fp = "ab" * 32
    assert f"&fp={fp}" in invites.app_link("CODE", "https://192.168.1.20:7443", fp=fp)
    assert "&fp=" not in invites.app_link("CODE", "https://home.tail1234.ts.net", fp=fp)
    assert "&fp=" not in invites.app_link("CODE", "https://videos.example.org", fp=fp)


# --------------------------------------------------------------------------- circle invites (photos + videos)

LONG = "k" * 40                                    # the shared page token (32+ characters for circle invites)
CIRCLE_PAGE = {"X-BipPlay-Invite-Page": LONG}


def circle_setup(main, monkeypatch):
    monkeypatch.setattr(main, "INVITE_PAGE_URL", "https://photos.example.org")
    monkeypatch.setattr(main, "INVITE_PAGE_TOKEN", LONG)
    monkeypatch.setenv("BIPPLAY_PUBLIC_URL", SERVER)
    monkeypatch.setenv("BIPPLAY_LAN_ADDRESS", "")


def test_circle_code_is_the_same_on_both_servers():
    """BipPic's bipplay_invite.circle_code must give exactly this too (its test checks the same example)."""
    from bipplay_server.invites import circle_code
    assert circle_code(LONG, "photo-code-1234567890") == "9iSd3oaSKW14cN_maDjU5cxj5WFdJ1ta"
    assert circle_code(LONG, "photo-code-1234567891") != circle_code(LONG, "photo-code-1234567890")
    assert circle_code("x" * 40, "photo-code-1234567890") != circle_code(LONG, "photo-code-1234567890")


def test_internal_invite_only_for_the_photo_server_on_the_private_network(client, monkeypatch):
    c, main = client
    circle_setup(main, monkeypatch)
    body = {"code": "9iSd3oaSKW14cN_maDjU5cxj5WFdJ1ta", "name": "Lina", "kind": "kid", "age": 6, "by": "Massi"}
    assert c.post("/invites/internal", json=body).status_code == 404                           # no token
    assert c.post("/invites/internal", headers=AUTH, json=body).status_code == 404             # the app token is not it
    for proxy in ("X-Forwarded-For", "X-Forwarded-Proto", "Cf-Connecting-Ip", "Tailscale-User-Login", "Forwarded"):
        # Came through Tailscale serve, the Wi-Fi proxy or a tunnel: not the private Docker network.
        assert c.post("/invites/internal", headers={**CIRCLE_PAGE, proxy: "1.2.3.4"}, json=body).status_code == 404
    monkeypatch.setattr(main, "INVITE_PAGE_TOKEN", "short-token")                               # too short: off
    assert c.post("/invites/internal", headers={"X-BipPlay-Invite-Page": "short-token"}, json=body).status_code == 404
    monkeypatch.setattr(main, "INVITE_PAGE_TOKEN", LONG)

    assert c.post("/invites/internal", headers=CIRCLE_PAGE, json=dict(body, code="bad code!")).status_code == 400
    assert c.post("/invites/internal", headers=CIRCLE_PAGE, json=dict(body, age=40)).status_code == 400
    r = c.post("/invites/internal", headers=CIRCLE_PAGE, json=body)
    assert r.status_code == 200, r.text
    p = link_params(r.json()["app_link"])
    assert p["c"] == body["code"] and p["s"] == SERVER and p["k"] == "kid" and p["n"] == "Lina" and p["a"] == "6"
    kid = next(x for x in c.get("/profiles", headers=AUTH).json()["profiles"] if x["name"] == "Lina")
    assert kid["kind"] == "kid" and kid["kids"]["age"] == 6
    assert c.post("/invites/internal", headers=CIRCLE_PAGE, json=body).status_code == 409      # the same code twice
    # The same kid again (a new code): the profile is reused, not doubled.
    again = c.post("/invites/internal", headers=CIRCLE_PAGE, json=dict(body, code="A" * 32)).json()
    assert again["profile"] == kid["id"]
    assert [x["name"] for x in c.get("/profiles", headers=AUTH).json()["profiles"]].count("Lina") == 1
    info = c.get(f"/invites/page/{body['code']}", headers=CIRCLE_PAGE).json()
    assert info["app_link"] == r.json()["app_link"] and info["photos"] is False
    got = c.post("/invites/redeem", json={"code": body["code"]}).json()                       # works like any invite
    assert got["profile"]["id"] == kid["id"]


def test_internal_invite_needs_to_know_this_servers_address(client, monkeypatch):
    c, main = client
    circle_setup(main, monkeypatch)
    monkeypatch.setenv("BIPPLAY_PUBLIC_URL", "")
    body = {"code": "B" * 32, "name": "Sam", "kind": "adult", "by": "Massi"}
    assert c.post("/invites/internal", headers=CIRCLE_PAGE, json=body).status_code == 409
    c.post("/invites", headers=AUTH, json={"name": "Nora", "kind": "adult", "server": SERVER})   # a parent's phone told it
    r = c.post("/invites/internal", headers=CIRCLE_PAGE, json=body).json()
    assert link_params(r["app_link"])["s"] == SERVER and "k" not in link_params(r["app_link"])


def test_also_invite_to_photos_from_bipplay(client, monkeypatch):
    from bipplay_server.invites import circle_code
    c, main = client
    circle_setup(main, monkeypatch)
    assert c.get("/share", headers=AUTH).json()["circle"] is True
    r = c.post("/invites", headers=AUTH, json={"name": "Lina", "kind": "kid", "kids": {"age": 6}, "server": SERVER,
                                              "photos": True}).json()
    assert r["circle"] and r["url"] == r["qr_link"] and r["url"].startswith("https://photos.example.org/join/")
    assert "/bipplay/" not in r["url"]
    photo_code = code_of(r["url"])
    video_code = link_params(r["app_link"])["c"]
    assert video_code == circle_code(LONG, photo_code) != photo_code
    info = c.get(f"/invites/page/{video_code}", headers=CIRCLE_PAGE).json()
    assert info["photos"] is True and info["name"] == "Lina" and info["app_link"] == r["app_link"]
    # Without the family page (or its token too short), no photos invites.
    monkeypatch.setattr(main, "INVITE_PAGE_TOKEN", "short-token")
    assert c.get("/share", headers=AUTH).json()["circle"] is False
    assert c.post("/invites", headers=AUTH, json={"name": "Sam", "kind": "adult", "server": SERVER,
                                                  "photos": True}).status_code == 409
