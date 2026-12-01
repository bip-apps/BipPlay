"""Sharing outside the family by link: the "Others" circle (owner, 2026-12-01; public apps only).

An adult opens a playlist > "Who can see this?" > Others, picks how long (1, 7 or 30 days) and maybe a view
limit. This server then keeps a copy of that ONE playlist's public part (titles, links to the public video
pages, durations: circles.clean_items) and answers the public page /s/<token>:

- a landing page first ("See the list"), so link previews from chat apps see nothing and don't count;
- then the list: titles and links to the public video pages. Nothing about the family: no names, no
  profiles, no history, no kids' details, no copies from this server, no images, no script at all;
- strict headers: a CSP that allows no script, no-referrer (the video sites never learn the link),
  noindex, no-store, no framing;
- the token is 32 random bytes; only its SHA-256 is stored. A wrong, expired, used-up or stopped link
  gets the same 404 page;
- the link ends at its expiry, after its last allowed view, or when stopped (one, or "Stop all");
- the person who shared sees how many times it was opened, and when (no visitor details at all).

Links only work from the internet: a server with its own domain (BIPPLAY_PUBLIC_URL, else the address the
phone uses). With "Home Wi-Fi only" (an IP address) or Tailscale only (*.ts.net) the app greys the option
out with a one-line reason, and this server refuses.
"""
from __future__ import annotations

import base64
import hashlib
import html
import json
import re
import secrets
import time
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import HTMLResponse, Response
from pydantic import BaseModel, Field

from . import circles
from .circles import Store, now
from .friends import Deps, adult, friend_shares_out, stop_friend_share

SESSION_SECONDS = 30 * 60               # one opening of the link, then "See the list" again
KEEP_ENDED_DAYS = 30                    # ended links stay in the owner's list (without their videos) this long
TOKEN = re.compile(r"^[A-Za-z0-9_-]{43}$")
LIVE = ("active", "last_view")

SCHEMA = """
CREATE TABLE IF NOT EXISTS links (            -- links for people outside the family (circles: Others)
    id          INTEGER PRIMARY KEY,
    token_hash  TEXT NOT NULL UNIQUE,          -- SHA-256 of the link's random token (the token is never kept)
    owner       TEXT NOT NULL,                 -- the family profile that shared (never shown on the page)
    owner_name  TEXT NOT NULL,
    title       TEXT NOT NULL,
    policy      TEXT NOT NULL,                 -- JSON of circles.Policy, as resolved when shared
    count       INTEGER NOT NULL,
    state       TEXT NOT NULL,                 -- active | last_view | expired | used_up | stopped
    view_limit  INTEGER,
    views       INTEGER NOT NULL DEFAULT 0,
    last_view_at INTEGER,
    expires_at  INTEGER NOT NULL,
    created_at  INTEGER NOT NULL,
    ended_at    INTEGER
);
CREATE TABLE IF NOT EXISTS link_items (
    link_id     INTEGER NOT NULL,
    n           INTEGER NOT NULL,
    url         TEXT NOT NULL,
    title       TEXT NOT NULL,
    duration    INTEGER NOT NULL,
    PRIMARY KEY (link_id, n)
);
CREATE TABLE IF NOT EXISTS link_sessions (
    hash        TEXT PRIMARY KEY,              -- SHA-256 of the cookie (one opening of the link)
    link_id     INTEGER NOT NULL,
    expires_at  INTEGER NOT NULL
);
"""

# ---------- the page (no script at all; one inline style, allowed by its hash) ----------

STYLE = ("body{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}"
         "main{max-width:720px;margin:0 auto;padding:28px 16px 60px}h1{font-size:26px;margin:0 0 4px}"
         "p{color:#9AA7B5;margin:0 0 18px}ol{padding:0;margin:0;list-style:none}"
         "li{margin:0 0 10px}a{display:block;padding:14px 16px;border-radius:12px;background:#121A23;"
         "color:#E8EDF3;text-decoration:none}a span{display:block;color:#9AA7B5;font-size:14px}"
         "button{font:inherit;font-weight:600;width:100%;max-width:420px;padding:15px;border:0;border-radius:14px;"
         "background:#8AB4FF;color:#0B0F14}")
STYLE_HASH = base64.b64encode(hashlib.sha256(STYLE.encode()).digest()).decode()
CSP = (f"default-src 'none'; style-src 'sha256-{STYLE_HASH}'; form-action 'self'; "
       "base-uri 'none'; frame-ancestors 'none'")
HEADERS = {
    "Content-Security-Policy": CSP,
    "Referrer-Policy": "no-referrer",
    "X-Robots-Tag": "noindex, nofollow, noarchive",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Cross-Origin-Resource-Policy": "same-origin",
    "Cross-Origin-Opener-Policy": "same-origin",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=(), interest-cohort=()",
    "Cache-Control": "no-store, private",
    "Pragma": "no-cache",
}


def _page(title: str, body: str, status: int = 200) -> HTMLResponse:
    doc = (f'<!doctype html><html lang="en"><head><meta charset="utf-8">'
           f'<meta name="viewport" content="width=device-width, initial-scale=1">'
           f'<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex, nofollow">'
           f"<title>{html.escape(title)}</title><style>{STYLE}</style></head><body><main>{body}</main></body></html>")
    return HTMLResponse(doc, status_code=status, headers=HEADERS)


def gone() -> HTMLResponse:
    """The same answer for an unknown, expired, used-up or stopped link (a guess learns nothing)."""
    return _page("Link not available", "<h1>This link doesn't work any more</h1>"
                 "<p>It expired or was stopped. Ask the person who sent it for a new one.</p>", status=404)


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def _duration(s: int) -> str:
    if not s:
        return ""
    h, m, sec = s // 3600, s % 3600 // 60, s % 60
    return f"{h}:{m:02d}:{sec:02d}" if h else f"{m}:{sec:02d}"


class LinkIn(BaseModel):
    title: str = Field(default="", max_length=circles.TITLE_MAX)
    items: list[dict] = Field(min_length=1, max_length=circles.MAX_ITEMS)
    expiry_days: int = 7
    view_limit: Optional[int] = None
    server: str = Field(default="", max_length=200)   # this server's address as the phone knows it


def share_router(store: Store, deps: Deps) -> APIRouter:
    """/circles (the app's "Who can see this?" and "Shared outside the family") and the public /s/<token>."""
    r = APIRouter()
    store.script(SCHEMA)

    def base_url(hint: str = "") -> str:
        return deps.public_url(hint).rstrip("/")

    def end(c, lid: int, why: str) -> None:
        """A link ends: 404 from now on, its videos and sessions deleted. Its row stays for the owner's list."""
        c.execute("UPDATE links SET state = ?, ended_at = ? WHERE id = ?", (why, now(), lid))
        c.execute("DELETE FROM link_items WHERE link_id = ?", (lid,))
        c.execute("DELETE FROM link_sessions WHERE link_id = ?", (lid,))

    def sweep() -> None:
        with store.tx() as c:
            for row in c.execute(f"SELECT id, state FROM links WHERE state IN {LIVE} AND expires_at <= ?", (now(),)).fetchall():
                end(c, row["id"], "used_up" if row["state"] == "last_view" else "expired")
            c.execute("DELETE FROM links WHERE ended_at IS NOT NULL AND ended_at < ?", (now() - KEEP_ENDED_DAYS * 86400,))
            c.execute("DELETE FROM link_sessions WHERE expires_at < ?", (now(),))

    # ----- the app: what can be shared, and with whom -----

    @r.get("/circles", dependencies=[Depends(deps.require_token)])
    def about(server: str = "", who_=Depends(deps.who)):
        """The circles and, for this profile, whether Friends and Others can be used (else why, in one line)."""
        kid = who_[0].get("kind") == "kid"
        ok, why = circles.internet_reachable(base_url(server))
        return {"enabled": True, "circles": circles.describe(),
                "friends": {"available": not kid, "reason": circles.ASK_A_PARENT if kid else None,
                            "note": None if ok else circles.FRIENDS_AWAY},
                "others": {"available": ok and not kid, "reason": circles.ASK_A_PARENT if kid else why}}

    @r.post("/circles/links", dependencies=[Depends(deps.require_token), Depends(deps.limit),
                                            Depends(deps.require_parent)])
    def create(body: LinkIn, who_=Depends(deps.who)):
        profile = who_[0]
        try:
            policy = circles.resolve(circles.OTHERS, {"expiry_days": body.expiry_days, "view_limit": body.view_limit},
                                     kid=profile.get("kind") == "kid")
            items = circles.clean_items(body.items)
        except circles.PolicyError as e:
            raise HTTPException(status_code=403 if e.kid else 422, detail=str(e))
        base = base_url(body.server)
        ok, why = circles.internet_reachable(base)
        if not ok:
            raise HTTPException(status_code=409, detail=why)
        token = secrets.token_urlsafe(32)
        expires = now() + policy.expiry_days * 86400
        title = circles.clean_text(body.title) or "Videos"
        with store.tx() as c:
            lid = c.execute("INSERT INTO links (token_hash, owner, owner_name, title, policy, count, state, view_limit, "
                            "expires_at, created_at) VALUES (?,?,?,?,?,?,'active',?,?,?)",
                            (_h(token), profile["id"], circles.first_name(profile.get("name") or ""), title,
                             json.dumps(policy.as_dict()), len(items), policy.view_limit, expires, now())).lastrowid
            c.executemany("INSERT INTO link_items (link_id, n, url, title, duration) VALUES (?,?,?,?,?)",
                          [(lid, n, x["url"], x["title"], x["durationSec"]) for n, x in enumerate(items)])
        return {"id": lid, "link": f"{base}/s/{token}", "expires_at": expires, "count": len(items),
                "policy": policy.as_dict()}

    def link_out(x) -> dict:
        return {"kind": "link", "id": x["id"], "title": x["title"], "by": x["owner_name"], "owner": x["owner"],
                "count": x["count"], "state": x["state"], "live": x["state"] in LIVE, "views": x["views"],
                "view_limit": x["view_limit"], "last_opened_at": x["last_view_at"], "expires_at": x["expires_at"],
                "createdAt": x["created_at"], "ended_at": x["ended_at"], "policy": json.loads(x["policy"])}

    @r.get("/circles/shares", dependencies=[Depends(deps.require_token)])
    def outside(who_=Depends(deps.who)):
        """"Shared outside the family": every adult sees all of the family's Friends shares and links."""
        adult(who_[0])
        sweep()
        links = store.all("SELECT * FROM links ORDER BY created_at DESC")
        return {"friends": friend_shares_out(store), "links": [link_out(x) for x in links]}

    @r.delete("/circles/links/{lid}", dependencies=[Depends(deps.require_token)])
    def stop(lid: int, who_=Depends(deps.who)):
        adult(who_[0])
        with store.tx() as c:
            row = c.execute("SELECT state FROM links WHERE id = ?", (lid,)).fetchone()
            if row is None:
                raise HTTPException(status_code=404, detail="No such link")
            if row["state"] in LIVE:
                end(c, lid, "stopped")
        return {"ok": True}

    @r.post("/circles/stop-all", dependencies=[Depends(deps.require_token)])
    def stop_all(who_=Depends(deps.who)):
        """"Stop all": every link and every Friends share of the family, at once."""
        adult(who_[0])
        with store.tx() as c:
            links = c.execute(f"SELECT id FROM links WHERE state IN {LIVE}").fetchall()
            for x in links:
                end(c, x["id"], "stopped")
            shares = c.execute("SELECT id FROM friend_shares WHERE state = 'active'").fetchall()
            for x in shares:
                stop_friend_share(c, x["id"])
        return {"ok": True, "links": len(links), "friends": len(shares)}

    # ----- the public page -----

    def live_link(token: str):
        if not TOKEN.match(token or ""):
            return None
        sweep()
        return store.one(f"SELECT * FROM links WHERE token_hash = ? AND state IN {LIVE}", (_h(token),))

    def session_of(request: Request, row) -> bool:
        cookie = request.cookies.get("bpl")
        if not cookie or len(cookie) > 100:
            return False
        return store.one("SELECT 1 FROM link_sessions WHERE hash = ? AND link_id = ? AND expires_at > ?",
                         (_h(cookie), row["id"], now())) is not None

    def until(row) -> str:
        return time.strftime("%d %b %Y", time.gmtime(row["expires_at"]))

    def landing(token: str, row) -> HTMLResponse:
        title = html.escape(row["title"])
        n = row["count"]
        views = ""
        if row["view_limit"]:
            left = max(0, row["view_limit"] - row["views"])
            views = f" It can be opened {left} more time{'s' if left != 1 else ''}."
        return _page(row["title"], f"<h1>{title}</h1><p>{n} video{'s' if n != 1 else ''} shared with you. "
                     f"This link stops working on {until(row)}.{views}</p>"
                     f'<form method="post" action="/s/{html.escape(token)}"><button type="submit">See the list</button></form>')

    @r.get("/s/{token}", response_class=HTMLResponse, dependencies=[Depends(deps.page_limit)])
    def page(token: str, request: Request):
        row = live_link(token)
        if row is None:
            return gone()
        if not session_of(request, row):
            return landing(token, row)
        items = store.all("SELECT url, title, duration FROM link_items WHERE link_id = ? ORDER BY n", (row["id"],))
        lis = "\n".join(f'<li><a href="{html.escape(x["url"])}" rel="noopener noreferrer nofollow">'
                        f'{html.escape(x["title"])}<span>{_duration(x["duration"])}</span></a></li>' for x in items)
        return _page(row["title"], f"<h1>{html.escape(row['title'])}</h1><p>This link stops working on {until(row)}. "
                     f"The videos open on their public pages.</p><ol>{lis}</ol>")

    @r.post("/s/{token}", dependencies=[Depends(deps.page_limit)])
    def open_(token: str):
        """"See the list": counts one view and opens the list for half an hour."""
        row = live_link(token)
        if row is None or row["state"] != "active":
            return gone()
        with store.tx() as c:
            row = c.execute("SELECT * FROM links WHERE id = ?", (row["id"],)).fetchone()
            if row["state"] != "active":
                return gone()
            views = row["views"] + 1
            c.execute("UPDATE links SET views = ?, last_view_at = ? WHERE id = ?", (views, now(), row["id"]))
            ttl = max(1, min(SESSION_SECONDS, row["expires_at"] - now()))
            if row["view_limit"] and views >= row["view_limit"]:
                # The last allowed view: no new opening; the link ends once this one is over.
                c.execute("UPDATE links SET state = 'last_view', expires_at = ? WHERE id = ?", (now() + ttl, row["id"]))
            cookie = secrets.token_urlsafe(32)
            c.execute("INSERT INTO link_sessions (hash, link_id, expires_at) VALUES (?,?,?)",
                      (_h(cookie), row["id"], now() + ttl))
        resp = Response(status_code=303, headers={**HEADERS, "Location": f"/s/{token}"})
        resp.set_cookie("bpl", cookie, max_age=ttl, path=f"/s/{token}", secure=True, httponly=True, samesite="lax")
        return resp

    r.sweep = sweep          # for tests and maintenance
    return r
