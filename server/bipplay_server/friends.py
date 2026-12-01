"""Friends: the second circle (owner, 2026-12-01; public apps only, BIPPLAY_CIRCLES).

"For family can share anything, for friends some restrictions, for others more restrictions; the apps know
what to share." The rules are circles.py's Friends preset; this module only serves what that preset allows.

Who is a friend: someone a parent invited as "Friend" (Family → Friends → Invite a friend: the usual invite
QR code, ``bipplay://invite?c=fr-…&s=<server>&k=friend&n=<their name>&f=<your first name>``; making it needs the
parent PIN once one is set, so that is the approval). A friend is NOT a family member: their phone scans the
invite and gets its OWN random key from this server (``friend-`` + 32 random bytes; only its SHA-256 is kept),
never the family token. With that key a phone can only call the friend gateway below (``/friend/…``); every
family route refuses it (they all check the family token). Removing a friend revokes their phones at once
(checked on every request, no cache).

What a friend sees: only playlists an adult marked "Shared with friends" (for all friends, or chosen ones),
read-only: the title, the sharer's FIRST name, and the videos as public video pages (title, link, duration).
They play them with their own BipPlay engines. No profile, no history, no TV, no kids' details, no other
family names, no other friends' names. The server's downloaded copies (instant play) only when the sharer
allowed "Offline copies for friends" (off by default). Friends may like a playlist (when the share allows it).
"""
from __future__ import annotations

import hashlib
import json
import re
import secrets
import time
import urllib.parse
from dataclasses import dataclass
from typing import Any, Callable, Optional, Union

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field

from . import circles
from .circles import Store, now

INVITE_TTL_S = 7 * 86400
MAX_OPEN_INVITES = 30
LOCK_AFTER_FAILURES = 30
LOCK_WINDOW_S = 10 * 60
KEEP_ENDED_DAYS = 30
KEY = re.compile(r"^friend-[A-Za-z0-9_-]{43}$")
FRIEND_ID = re.compile(r"^f-[0-9a-f]{16}$")
NOT_A_FRIEND = "Friends see only what's shared with them."

SCHEMA = """
CREATE TABLE IF NOT EXISTS friends (          -- people outside the family who see what's shared with Friends
    id          TEXT PRIMARY KEY,              -- 'f-' + 16 hex; never a family profile
    name        TEXT NOT NULL,                 -- as the parent who invited them typed it
    by_profile  TEXT NOT NULL,                 -- the family profile that invited them
    by_name     TEXT NOT NULL,                 -- that person's first name (the only family name a friend sees)
    status      TEXT NOT NULL,                 -- active | removed
    created_at  INTEGER NOT NULL,
    removed_at  INTEGER
);
CREATE TABLE IF NOT EXISTS friend_invites (
    id          TEXT PRIMARY KEY,
    code_hash   TEXT NOT NULL UNIQUE,          -- SHA-256 of the code (the code itself is only in the QR code)
    name        TEXT NOT NULL,
    by_profile  TEXT NOT NULL,
    by_name     TEXT NOT NULL,
    created_at  INTEGER NOT NULL,
    expires_at  INTEGER NOT NULL,
    used_at     INTEGER,
    friend_id   TEXT
);
CREATE TABLE IF NOT EXISTS friend_devices (   -- a friend's phones: a key each (never the family token)
    id          INTEGER PRIMARY KEY,
    friend_id   TEXT NOT NULL,
    key_hash    TEXT NOT NULL UNIQUE,
    name        TEXT NOT NULL,
    created_at  INTEGER NOT NULL,
    revoked_at  INTEGER
);
CREATE TABLE IF NOT EXISTS friend_shares (    -- playlists marked "Shared with friends"
    id          INTEGER PRIMARY KEY,
    owner       TEXT NOT NULL,                 -- the family profile that shared it
    owner_name  TEXT NOT NULL,                 -- its first name, shown to friends
    key         TEXT NOT NULL,                 -- the app's own id of the playlist (one share per playlist)
    title       TEXT NOT NULL,
    policy      TEXT NOT NULL,                 -- JSON of circles.Policy (Friends preset, maybe stricter)
    everyone    INTEGER NOT NULL,              -- 1: all friends (also later ones); 0: friend_share_to only
    count       INTEGER NOT NULL DEFAULT 0,
    state       TEXT NOT NULL,                 -- active | stopped
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL,
    ended_at    INTEGER
);
CREATE TABLE IF NOT EXISTS friend_share_to (
    share_id    INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    PRIMARY KEY (share_id, friend_id)
);
CREATE TABLE IF NOT EXISTS friend_items (
    share_id    INTEGER NOT NULL,
    n           INTEGER NOT NULL,
    url         TEXT NOT NULL,                 -- the public video page
    title       TEXT NOT NULL,
    duration    INTEGER NOT NULL,
    PRIMARY KEY (share_id, n)
);
CREATE TABLE IF NOT EXISTS friend_views (
    share_id    INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    first_at    INTEGER NOT NULL,
    last_at     INTEGER NOT NULL,
    count       INTEGER NOT NULL,
    PRIMARY KEY (share_id, friend_id)
);
CREATE TABLE IF NOT EXISTS friend_likes (
    share_id    INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    at          INTEGER NOT NULL,
    PRIMARY KEY (share_id, friend_id)
);
"""


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


@dataclass
class Deps:
    """What the circles' routes need from the main app (its auth, rate limits and settings)."""
    require_token: Callable
    who: Callable                       # -> (profile, context) of the X-BipPlay-Profile header
    require_parent: Callable
    limit: Callable                     # a RateLimiter for normal calls
    join_limit: Callable                # a slow one for invite codes
    page_limit: Callable                # the public link pages
    friend_limit: Callable              # the friend gateway (its own budget: friends never slow the family)
    public_url: Callable[[str], str]    # this server's address as outsiders reach it (BIPPLAY_PUBLIC_URL, else the phone's)
    fingerprint: Optional[str] = None   # a "Home Wi-Fi only" server's certificate (invite links)
    copy: Optional[Callable[[str], Optional[dict]]] = None   # the server's downloaded copy of a video, if any


def adult(profile: dict) -> None:
    """Kids can't share outside the family, nor see who is in it ("Ask a parent")."""
    if profile.get("kind") == "kid":
        raise HTTPException(status_code=403, detail=circles.ASK_A_PARENT)


def friend_link(code: str, server: str, name: str, by: str, fp: Optional[str]) -> str:
    """The friend invite as the app opens it (FamilyInvite.parse: ``k=friend``)."""
    from .invites import pin_applies
    q = urllib.parse.quote
    link = (f"bipplay://invite?c={q(code, safe='')}&s={q(server, safe='')}&k=friend"
            f"&n={q(name[:40], safe='')}&f={q(by[:40], safe='')}")
    if fp and pin_applies(server):
        link += f"&fp={fp}"
    return link


class FriendInviteIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    server: str = Field(min_length=8, max_length=200)


class JoinIn(BaseModel):
    code: str = Field(min_length=16, max_length=64)
    device: str = Field(default="phone", max_length=60)


class FriendShareIn(BaseModel):
    key: str = Field(min_length=1, max_length=300)      # the app's id of the playlist (e.g. "liked", a playlist url)
    title: str = Field(default="", max_length=circles.TITLE_MAX)
    items: list[dict] = Field(min_length=1, max_length=circles.MAX_ITEMS)
    to: Union[str, list[str]] = "all"                    # "all" or a list of friend ids
    offline: bool = False                                # the server's downloaded copies for friends (off)
    likes: bool = True


class LikeIn(BaseModel):
    liked: bool = True


def friends_router(store: Store, deps: Deps) -> APIRouter:
    r = APIRouter()
    store.script(SCHEMA)
    failures: list[float] = []

    def locked() -> bool:
        t = time.time()
        failures[:] = [x for x in failures if t - x < LOCK_WINDOW_S]
        return len(failures) >= LOCK_AFTER_FAILURES

    # ----- the family side: friends (adults; changes need the parent PIN once one is set) -----

    @r.post("/circles/friends/invites", dependencies=[Depends(deps.require_token), Depends(deps.limit),
                                                      Depends(deps.require_parent)])
    def invite(body: FriendInviteIn, who_=Depends(deps.who)):
        profile = who_[0]
        adult(profile)
        server = body.server.strip().rstrip("/")
        if not server.startswith("https://"):
            raise HTTPException(status_code=400, detail="server must be this server's https:// address")
        name = circles.clean_text(body.name, 40)
        if not name:
            raise HTTPException(status_code=400, detail="a name is required")
        by = circles.first_name(profile.get("name") or "")
        code = "fr-" + secrets.token_urlsafe(24)
        iid = secrets.token_hex(6)
        with store.tx() as c:
            open_ = c.execute("SELECT id FROM friend_invites WHERE used_at IS NULL AND expires_at > ? ORDER BY created_at",
                              (now(),)).fetchall()
            if len(open_) >= MAX_OPEN_INVITES:
                c.execute("DELETE FROM friend_invites WHERE id = ?", (open_[0]["id"],))
            c.execute("INSERT INTO friend_invites (id, code_hash, name, by_profile, by_name, created_at, expires_at) "
                      "VALUES (?,?,?,?,?,?,?)", (iid, _h(code), name, profile["id"], by, now(), now() + INVITE_TTL_S))
        return {"id": iid, "code": code, "app_link": friend_link(code, server, name, by, deps.fingerprint),
                "expiresAt": now() + INVITE_TTL_S, "name": name}

    @r.get("/circles/friends", dependencies=[Depends(deps.require_token)])
    def list_friends(who_=Depends(deps.who)):
        adult(who_[0])
        rows = store.all("SELECT f.*, (SELECT COUNT(*) FROM friend_devices d WHERE d.friend_id = f.id AND d.revoked_at IS NULL) "
                         "AS devices FROM friends f WHERE f.status = 'active' ORDER BY f.name COLLATE NOCASE")
        inv = store.all("SELECT * FROM friend_invites WHERE used_at IS NULL AND expires_at > ? ORDER BY created_at DESC", (now(),))
        return {"friends": [{"id": x["id"], "name": x["name"], "by": x["by_name"], "since": x["created_at"],
                             "devices": x["devices"]} for x in rows],
                "invites": [{"id": x["id"], "name": x["name"], "by": x["by_name"], "expiresAt": x["expires_at"]} for x in inv]}

    @r.delete("/circles/friends/invites/{iid}", dependencies=[Depends(deps.require_token), Depends(deps.require_parent)])
    def cancel_invite(iid: str, who_=Depends(deps.who)):
        adult(who_[0])
        with store.tx() as c:
            n = c.execute("DELETE FROM friend_invites WHERE id = ? AND used_at IS NULL", (iid,)).rowcount
        return {"ok": n > 0}

    @r.delete("/circles/friends/{fid}", dependencies=[Depends(deps.require_token), Depends(deps.require_parent)])
    def remove(fid: str, who_=Depends(deps.who)):
        """Remove a friend: their phones stop working at once; they leave every chosen-friends share."""
        adult(who_[0])
        if not FRIEND_ID.match(fid):
            raise HTTPException(status_code=404, detail="No such friend")
        with store.tx() as c:
            n = c.execute("UPDATE friends SET status = 'removed', removed_at = ? WHERE id = ? AND status = 'active'",
                          (now(), fid)).rowcount
            c.execute("UPDATE friend_devices SET revoked_at = ? WHERE friend_id = ? AND revoked_at IS NULL", (now(), fid))
            c.execute("DELETE FROM friend_share_to WHERE friend_id = ?", (fid,))
            c.execute("DELETE FROM friend_likes WHERE friend_id = ?", (fid,))
        if not n:
            raise HTTPException(status_code=404, detail="No such friend")
        return {"ok": True}

    # ----- the family side: playlists shared with friends -----

    @r.put("/circles/friends/shares", dependencies=[Depends(deps.require_token), Depends(deps.limit),
                                                    Depends(deps.require_parent)])
    def share(body: FriendShareIn, who_=Depends(deps.who)):
        """Marks a playlist "Shared with friends" (or updates it: same key, same share)."""
        profile = who_[0]
        try:
            policy = circles.resolve(circles.FRIENDS, {"offline": body.offline, "likes": body.likes},
                                     kid=profile.get("kind") == "kid")
            items = circles.clean_items(body.items)
        except circles.PolicyError as e:
            raise HTTPException(status_code=403 if e.kid else 422, detail=str(e))
        everyone = body.to == "all"
        chosen = [] if everyone else list(dict.fromkeys(body.to if isinstance(body.to, list) else []))
        if not everyone:
            if not chosen or any(not isinstance(f, str) or not FRIEND_ID.match(f) for f in chosen):
                raise HTTPException(status_code=422, detail="Pick all friends, or at least one friend.")
            known = {x["id"] for x in store.all("SELECT id FROM friends WHERE status = 'active'")}
            if set(chosen) - known:
                raise HTTPException(status_code=422, detail="One of these friends was removed.")
        title = circles.clean_text(body.title) or "Videos"
        with store.tx() as c:
            row = c.execute("SELECT id FROM friend_shares WHERE owner = ? AND key = ? AND state = 'active'",
                            (profile["id"], body.key)).fetchone()
            if row is None:
                sid = c.execute("INSERT INTO friend_shares (owner, owner_name, key, title, policy, everyone, count, state, "
                                "created_at, updated_at) VALUES (?,?,?,?,?,?,?,'active',?,?)",
                                (profile["id"], circles.first_name(profile.get("name") or ""), body.key, title,
                                 json.dumps(policy.as_dict()), int(everyone), len(items), now(), now())).lastrowid
            else:
                sid = row["id"]
                c.execute("UPDATE friend_shares SET title = ?, policy = ?, everyone = ?, count = ?, updated_at = ? WHERE id = ?",
                          (title, json.dumps(policy.as_dict()), int(everyone), len(items), now(), sid))
                c.execute("DELETE FROM friend_items WHERE share_id = ?", (sid,))
                c.execute("DELETE FROM friend_share_to WHERE share_id = ?", (sid,))
            c.executemany("INSERT INTO friend_items (share_id, n, url, title, duration) VALUES (?,?,?,?,?)",
                          [(sid, n, x["url"], x["title"], x["durationSec"]) for n, x in enumerate(items)])
            c.executemany("INSERT INTO friend_share_to (share_id, friend_id) VALUES (?,?)", [(sid, f) for f in chosen])
        return {"id": sid, "count": len(items), "to": "all" if everyone else chosen, "policy": policy.as_dict()}

    @r.get("/circles/friends/shares", dependencies=[Depends(deps.require_token)])
    def share_of(key: str, who_=Depends(deps.who)):
        """Is this playlist shared with friends, and with whom (for the "Who can see this?" sheet)."""
        adult(who_[0])
        row = store.one("SELECT * FROM friend_shares WHERE owner = ? AND key = ? AND state = 'active'", (who_[0]["id"], key))
        if row is None:
            return {"shared": False}
        to = [x["friend_id"] for x in store.all("SELECT friend_id FROM friend_share_to WHERE share_id = ?", (row["id"],))]
        return {"shared": True, "id": row["id"], "to": "all" if row["everyone"] else to,
                "policy": json.loads(row["policy"])}

    @r.delete("/circles/friends/shares/{sid}", dependencies=[Depends(deps.require_token)])
    def stop_share(sid: int, who_=Depends(deps.who)):
        adult(who_[0])
        with store.tx() as c:
            n = stop_friend_share(c, sid)
        if not n:
            raise HTTPException(status_code=404, detail="Not shared")
        return {"ok": True}

    # ----- a friend's phone joins (no token: the invite's code is the permission, once) -----

    @r.post("/circles/friends/join", dependencies=[Depends(deps.join_limit)])
    def join(body: JoinIn):
        if locked():
            raise HTTPException(status_code=403, detail="Too many wrong codes. Try again in a few minutes.")
        with store.tx() as c:
            inv = c.execute("SELECT * FROM friend_invites WHERE code_hash = ? AND used_at IS NULL AND expires_at > ?",
                            (_h(body.code.strip()), now())).fetchone()
            if inv is None:
                failures.append(time.time())
                raise HTTPException(status_code=403, detail="This invite is used or expired. Ask for a new one.")
            fid = "f-" + secrets.token_hex(8)
            c.execute("INSERT INTO friends (id, name, by_profile, by_name, status, created_at) VALUES (?,?,?,?,'active',?)",
                      (fid, inv["name"], inv["by_profile"], inv["by_name"], now()))
            c.execute("UPDATE friend_invites SET used_at = ?, friend_id = ? WHERE id = ?", (now(), fid, inv["id"]))
            key = "friend-" + secrets.token_urlsafe(32)
            device = circles.clean_text(body.device, 60) or "phone"
            c.execute("INSERT INTO friend_devices (friend_id, key_hash, name, created_at) VALUES (?,?,?,?)",
                      (fid, _h(key), device, now()))
        return {"role": "friend", "friend_key": key, "name": inv["name"], "from": inv["by_name"]}

    # ----- the friend gateway: a friend's key, and nothing else -----

    def friend(request: Request) -> dict:
        header = request.headers.get("authorization", "")
        key = header[7:] if header.lower().startswith("bearer ") else ""
        row = None
        if KEY.match(key):
            row = store.one("SELECT f.id, f.name, f.by_name FROM friend_devices d JOIN friends f ON f.id = d.friend_id "
                            "WHERE d.key_hash = ? AND d.revoked_at IS NULL AND f.status = 'active'", (_h(key),))
        if row is None:
            time.sleep(0.5)
            raise HTTPException(status_code=401, detail="unauthorized")
        return {"id": row["id"], "name": row["name"], "from": row["by_name"]}

    def visible(fid: str, sid: Optional[int] = None) -> list:
        sql = ("SELECT s.* FROM friend_shares s WHERE s.state = 'active' AND (s.everyone = 1 OR EXISTS "
               "(SELECT 1 FROM friend_share_to t WHERE t.share_id = s.id AND t.friend_id = ?))")
        args: tuple = (fid,)
        if sid is not None:
            sql += " AND s.id = ?"
            args += (sid,)
        return store.all(sql + " ORDER BY s.updated_at DESC", args)

    def one_share(fid: str, sid: int):
        rows = visible(fid, sid)
        if not rows:
            raise HTTPException(status_code=404, detail=NOT_A_FRIEND)
        return rows[0]

    def liked(sid: int, fid: str) -> bool:
        return store.one("SELECT 1 FROM friend_likes WHERE share_id = ? AND friend_id = ?", (sid, fid)) is not None

    def card(s, fid: str) -> dict:
        p = json.loads(s["policy"])
        return {"id": s["id"], "title": s["title"], "from": s["owner_name"], "count": s["count"],
                "updatedAt": s["updated_at"], "likes": p.get("likes", False), "liked": liked(s["id"], fid),
                "offline": p.get("offline", False)}

    @r.get("/friend/me", dependencies=[Depends(deps.friend_limit)])
    def me(f: dict = Depends(friend)):
        return {"role": "friend", "name": f["name"], "from": f["from"]}

    @r.delete("/friend/me", dependencies=[Depends(deps.friend_limit)])
    def leave(request: Request, f: dict = Depends(friend)):
        """The friend leaves on this phone: its key stops working."""
        key = request.headers.get("authorization", "")[7:]
        with store.tx() as c:
            c.execute("UPDATE friend_devices SET revoked_at = ? WHERE key_hash = ?", (now(), _h(key)))
        return {"ok": True}

    @r.get("/friend/playlists", dependencies=[Depends(deps.friend_limit)])
    def playlists(f: dict = Depends(friend)):
        return {"from": f["from"], "playlists": [card(s, f["id"]) for s in visible(f["id"])]}

    @r.get("/friend/playlists/{sid}", dependencies=[Depends(deps.friend_limit)])
    def playlist(sid: int, f: dict = Depends(friend)):
        s = one_share(f["id"], sid)
        items = store.all("SELECT n, url, title, duration FROM friend_items WHERE share_id = ? ORDER BY n", (sid,))
        with store.tx() as c:
            c.execute("INSERT INTO friend_views (share_id, friend_id, first_at, last_at, count) VALUES (?,?,?,?,1) "
                      "ON CONFLICT(share_id, friend_id) DO UPDATE SET last_at = excluded.last_at, count = count + 1",
                      (sid, f["id"], now(), now()))
        return {**card(s, f["id"]), "items": [{"n": x["n"], "url": x["url"], "title": x["title"],
                                               "durationSec": x["duration"]} for x in items]}

    @r.post("/friend/playlists/{sid}/like", dependencies=[Depends(deps.friend_limit)])
    def like(sid: int, body: LikeIn, f: dict = Depends(friend)):
        s = one_share(f["id"], sid)
        if not json.loads(s["policy"]).get("likes"):
            raise HTTPException(status_code=403, detail="Likes are off for this playlist.")
        with store.tx() as c:
            if body.liked:
                c.execute("INSERT OR IGNORE INTO friend_likes (share_id, friend_id, at) VALUES (?,?,?)", (sid, f["id"], now()))
            else:
                c.execute("DELETE FROM friend_likes WHERE share_id = ? AND friend_id = ?", (sid, f["id"]))
        return {"liked": body.liked}

    @r.get("/friend/playlists/{sid}/videos/{n}/copy", dependencies=[Depends(deps.friend_limit)])
    def offline_copy(sid: int, n: int, f: dict = Depends(friend)):
        """The server's downloaded copy of one video, only when the sharer allowed offline copies for friends."""
        s = one_share(f["id"], sid)
        if not json.loads(s["policy"]).get("offline"):
            raise HTTPException(status_code=403, detail="Offline copies are off for this playlist.")
        item = store.one("SELECT url FROM friend_items WHERE share_id = ? AND n = ?", (sid, n))
        data = deps.copy(item["url"]) if item is not None and deps.copy else None
        if not data:
            raise HTTPException(status_code=404, detail="No copy on the server: it plays with your own engines.")
        return {"streams": data.get("streams") or [], "title": data.get("title"), "url": item["url"]}

    return r


def stop_friend_share(c, sid: int) -> int:
    """Stops a Friends share: friends can't see it any more; its videos, views and likes are deleted."""
    n = c.execute("UPDATE friend_shares SET state = 'stopped', ended_at = ? WHERE id = ? AND state = 'active'",
                  (now(), sid)).rowcount
    if n:
        for t in ("friend_items", "friend_share_to", "friend_views", "friend_likes"):
            c.execute(f"DELETE FROM {t} WHERE share_id = ?", (sid,))
    return n


def friend_shares_out(store: Store) -> list[dict[str, Any]]:
    """The Friends shares for the family's "Shared outside the family" (views and likes; friends by name)."""
    out = []
    for s in store.all("SELECT * FROM friend_shares WHERE state = 'active' ORDER BY updated_at DESC"):
        seen = store.all("SELECT f.name, v.count, v.last_at FROM friend_views v JOIN friends f ON f.id = v.friend_id "
                         "WHERE v.share_id = ? AND f.status = 'active' ORDER BY v.last_at DESC", (s["id"],))
        to = [x["name"] for x in store.all("SELECT f.name FROM friend_share_to t JOIN friends f ON f.id = t.friend_id "
                                           "WHERE t.share_id = ?", (s["id"],))]
        likes = store.one("SELECT COUNT(*) AS n FROM friend_likes WHERE share_id = ?", (s["id"],))["n"]
        out.append({"kind": "friends", "id": s["id"], "title": s["title"], "by": s["owner_name"], "owner": s["owner"],
                    "key": s["key"], "count": s["count"], "everyone": bool(s["everyone"]), "to": to,
                    "seen": [x["name"] for x in seen], "views": sum(x["count"] for x in seen), "likes": likes,
                    "policy": json.loads(s["policy"]), "createdAt": s["created_at"], "updatedAt": s["updated_at"],
                    "state": s["state"], "live": True})
    return out
