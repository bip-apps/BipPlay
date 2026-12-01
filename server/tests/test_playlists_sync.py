"""My playlists: synced per profile in the "playlists" section of /sync (both builds, no circles needed)."""
from test_family import kid_headers, make_kid
from test_server import AUTH, client  # noqa: F401  (pytest fixture)

from bipplay_server import sync

PL = "pl-0123456789abcdef0123456789abcdef"
V1 = "https://www.youtube.com/watch?v=aaaaaaaaaaa"
V2 = "https://www.youtube.com/watch?v=bbbbbbbbbbb"


def _pl(title, at, deleted=False):
    return {"title": title, "createdAt": 1, "updatedAt": at, "deleted": deleted}


def _item(title, pos, at, deleted=False):
    return {"title": title, "uploader": "U", "thumbnail": None, "durationSec": 61, "pos": pos,
            "updatedAt": at, "deleted": deleted}


def test_playlists_merge_per_entry(client):  # noqa: F811
    c, _ = client
    phone = {"playlists": {PL: _pl("Songs", 10), f"{PL} {V1}": _item("One", 1.0, 10)}}
    r1 = c.post("/sync", headers=AUTH, json=phone).json()["playlists"]
    assert r1[PL]["title"] == "Songs" and r1[f"{PL} {V1}"]["pos"] == 1.0

    # The tablet renames later, adds a video and moves it first; the phone (older) removes nothing.
    tablet = {"playlists": {PL: _pl("Road trip", 20), f"{PL} {V2}": _item("Two", 0.5, 20)}}
    r2 = c.post("/sync", headers=AUTH, json=tablet).json()["playlists"]
    assert r2[PL]["title"] == "Road trip"
    assert set(r2) == {PL, f"{PL} {V1}", f"{PL} {V2}"}
    assert r2[f"{PL} {V2}"]["pos"] == 0.5

    # A newer removal wins over the older add; an old stale copy doesn't bring it back.
    c.post("/sync", headers=AUTH, json={"playlists": {f"{PL} {V1}": _item("One", 1.0, 30, deleted=True)}})
    r3 = c.post("/sync", headers=AUTH, json={"playlists": {f"{PL} {V1}": _item("One", 1.0, 10)}}).json()["playlists"]
    assert r3[f"{PL} {V1}"]["deleted"] is True


def test_playlists_are_per_profile(client):  # noqa: F811
    c, _ = client
    make_kid(c)
    c.post("/sync", headers=kid_headers(), json={"playlists": {PL: _pl("My cartoons", 5)}})
    assert c.post("/sync", headers=AUTH, json={}).json()["playlists"] == {}
    assert PL in c.post("/sync", headers=kid_headers(), json={}).json()["playlists"]


def test_playlist_keys_are_checked(client):  # noqa: F811
    c, _ = client
    junk = {"playlists": {
        "https://www.youtube.com/watch?v=x": _pl("not a playlist key", 1),
        "pl-x": _pl("id too short", 1),
        f"{PL} javascript:alert(1)": _item("bad url", 1.0, 1),
        f"{PL} {V1} extra": _item("space", 1.0, 1),
        f"{PL} {V1}": {**_item("ok", 1.0, 1), "nested": {"x": 1}},
    }}
    r = c.post("/sync", headers=AUTH, json=junk).json()["playlists"]
    assert list(r) == [f"{PL} {V1}"]
    assert "nested" not in r[f"{PL} {V1}"]
    # The other sections still only take https:// keys.
    assert c.post("/sync", headers=AUTH, json={"likes": {PL: {"updatedAt": 1}}}).json()["likes"] == {}


def test_playlists_bound_keeps_live_entries_first(monkeypatch):
    monkeypatch.setattr(sync, "MAX_PLAYLIST_ENTRIES", 2)
    a = {"playlists": {
        PL: _pl("Live", 1),
        f"{PL} {V1}": _item("Live video", 1.0, 2),
        f"{PL} {V2}": _item("Old removal", 1.0, 99, deleted=True),
    }}
    merged = sync.merge(sync.empty_state(), sync.sanitize(a))
    assert set(merged["playlists"]) == {PL, f"{PL} {V1}"}
