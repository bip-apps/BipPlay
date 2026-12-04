""""Our videos": the family's own videos (from its BipPic photo library), family only (owner, 2026-12-02).

"The public can see my server videos???" No. Each family sees only its own videos, from its own servers:

    BipPlay app --(family token + profile, as for everything else)--> this server
    this server --(private Docker network, the token shared with BipPic)--> BipPic's /internal/videos

- Only the family token reaches these routes (``require_token``): a friend's key (circles) or an outside
  link (``/s/...``) never does, and shared playlists only carry public YouTube pages (circles.clean_items),
  so an "Our videos" link can't leave in a share either.
- BipPic decides what may be seen: the videos of the family TV set (never "Not on the family TV",
  automatic exclusions, archived / locked items or the Private vault). A kid's profile asks for the kids set
  (``audience=kid``), and a kid's bedtime / daily limit applies before a video plays.
- BipPic stays private: the app never gets its address. Pictures and videos come through this server
  (``/ours/picture`` and ``/ours/media``), on links signed with this server's token that expire (like the
  instant-play files), each tied to the profile's audience; BipPic checks the video again on every request.
- Stream only (the conservative choice): no download, no offline copy, no original file.
- Not set up (``BIPPLAY_BIPPIC_URL`` or the shared ``BIPPLAY_INVITE_PAGE_TOKEN`` missing), BipPic down or too
  old: ``/ours`` answers ``{"available": false, "items": []}`` and the app shows nothing (no error).
"""
from __future__ import annotations

import hashlib
import hmac
import json
import logging
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from typing import Any, Callable, Optional

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import Response, StreamingResponse

log = logging.getLogger("bipplay.ours")

HEADER = "X-BipPic-Videos"
ASSET_ID = re.compile(r"^[0-9a-fA-F-]{36}$")
LIST_TTL_S = 60
PICTURE_LINK_S = 7 * 86400       # stable for a week (history and the TV's image cache keep working)
MEDIA_LINK_S = 6 * 3600
PATH = "/ours/v/"                # an item's page on this server: the app's key for it (history, player)


def audience_of(profile: dict) -> str:
    return "kid" if profile.get("kind") == "kid" else "family"


def describe(item: dict) -> tuple[str, str]:
    """(title, caption) of one video: where and when, e.g. ("Algiers · 14 July 2026", "Tuesday 14 July 2026 ·
    Algiers, Algeria · Amina"). Searchable by place, day, month or year (and whose it is, when several share)."""
    taken = datetime.fromtimestamp(int(item.get("taken") or 0) / 1000, tz=timezone.utc)
    day = f"{taken.day} {taken:%B %Y}"
    city, country = item.get("city") or "", item.get("country") or ""
    place = ", ".join(x for x in (city, country) if x)
    title = f"{city or country or 'Video'} · {day}"
    caption = " · ".join(x for x in (f"{taken:%A} {day}", place, item.get("by") or "") if x)
    return title, caption


class BipPicLink:
    """The private link to BipPic's server (its internal address and the shared token)."""

    def __init__(self, base_url: str, token: str, opener: Optional[Callable[..., Any]] = None, clock=time.time):
        self.base = (base_url or "").strip().rstrip("/")
        self.token = token or ""
        # No proxy from the environment, ever: this call stays on the private network.
        self.open = opener or urllib.request.build_opener(urllib.request.ProxyHandler({})).open
        self.clock = clock
        self.lock = threading.Lock()
        self.cache: dict[str, tuple[float, Optional[list[dict]]]] = {}

    @property
    def configured(self) -> bool:
        return bool(self.base.startswith(("http://", "https://")) and len(self.token) >= 32)

    def _request(self, path: str, headers: Optional[dict] = None) -> urllib.request.Request:
        return urllib.request.Request(self.base + path, headers={HEADER: self.token, **(headers or {})})

    def videos(self, audience: str) -> Optional[list[dict]]:
        """The videos [audience] may see (newest first), or None when BipPic can't be asked right now."""
        if not self.configured:
            return None
        now = self.clock()
        with self.lock:
            hit = self.cache.get(audience)
            if hit and now - hit[0] < LIST_TTL_S:
                return hit[1]
        items: Optional[list[dict]]
        try:
            with self.open(self._request(f"/internal/videos?audience={urllib.parse.quote(audience)}"), timeout=10) as resp:
                data = json.loads(resp.read(8 * 1024 * 1024) or b"{}")
            items = [x for x in (data.get("items") or []) if isinstance(x, dict) and ASSET_ID.match(str(x.get("id") or ""))]
        except Exception as e:      # down, too old (404), not set up there: no videos, no error
            log.info("BipPic videos unavailable: %s", type(e).__name__)
            items = None
        with self.lock:
            self.cache[audience] = (now, items)
        return items

    def find(self, audience: str, vid: str) -> Optional[dict]:
        return next((x for x in (self.videos(audience) or []) if x["id"] == vid), None)

    def fetch(self, vid: str, what: str, audience: str, extra: str = "", headers: Optional[dict] = None):
        """BipPic's answer for a picture or the video (the caller closes it); raises on failure."""
        q = f"?audience={urllib.parse.quote(audience)}{extra}"
        return self.open(self._request(f"/internal/videos/{vid}/{what}{q}", headers), timeout=30)


def _sign(secret: bytes, kind: str, vid: str, audience: str, exp: int) -> str:
    return hmac.new(secret, f"ours/{kind}/{vid}/{audience}/{exp}".encode(), hashlib.sha256).hexdigest()[:40]


def ours_router(link: BipPicLink, secret: str, require_token: Callable, who: Callable,
                kid_gate: Callable[[dict, Any], None], clock=time.time) -> APIRouter:
    """[secret]: this server's own token (signs the picture / media links); [kid_gate]: bedtime and limits."""
    r = APIRouter()
    key = hashlib.sha256(b"bipplay-ours:" + secret.encode()).digest()

    def signed(kind: str, vid: str, audience: str, ttl: int) -> str:
        # Rounded expiry: the same link for a while (image caches, history thumbnails).
        exp = (int(clock()) // ttl + 2) * ttl
        return f"/ours/{kind}/{vid}?a={audience}&exp={exp}&sig={_sign(key, kind, vid, audience, exp)}"

    def card(x: dict, audience: str) -> dict:
        title, caption = describe(x)
        ratio = x.get("ratio")
        return {"id": x["id"], "url": PATH + x["id"], "title": title, "caption": caption,
                "takenMs": int(x.get("taken") or 0), "durationSec": int(x.get("durationSec") or 0),
                "ratio": float(ratio) if isinstance(ratio, (int, float)) else None, "by": x.get("by") or None,
                "thumbnail": signed("picture", x["id"], audience, PICTURE_LINK_S)}

    def check(kind: str, vid: str, a: str, exp: int, sig: str) -> None:
        if not ASSET_ID.match(vid or "") or a not in ("family", "kid") or exp < clock() or \
                not hmac.compare_digest(_sign(key, kind, vid, a, exp), sig or ""):
            time.sleep(0.2)
            raise HTTPException(status_code=404, detail="Not Found")

    @r.get("/ours", dependencies=[Depends(require_token)])
    def ours(who_=Depends(who)):
        """The family's videos for this profile, newest first; {"available": false} when there are none to ask."""
        audience = audience_of(who_[0])
        items = link.videos(audience)
        if items is None:
            return {"available": False, "items": []}
        return {"available": True, "items": [card(x, audience) for x in items]}

    @r.get("/ours/v/{vid}", dependencies=[Depends(require_token)])
    def one(vid: str, who_=Depends(who)):
        """One video before it plays: its card and a signed link to the stream (kids: bedtime and limits first)."""
        profile, ctx = who_
        if profile.get("kind") == "kid":
            kid_gate(profile, ctx)
        audience = audience_of(profile)
        x = link.find(audience, vid) if ASSET_ID.match(vid or "") else None
        if x is None:
            raise HTTPException(status_code=404, detail="This video is no longer in your family's videos")
        return {**card(x, audience), "stream": signed("media", vid, audience, MEDIA_LINK_S)}

    @r.get("/ours/picture/{vid}")
    def picture(vid: str, a: str = "", exp: int = 0, sig: str = "", size: str = "preview"):
        check("picture", vid, a, exp, sig)
        try:
            with link.fetch(vid, "picture", a, f"&size={'thumbnail' if size == 'thumbnail' else 'preview'}") as resp:
                data, kind = resp.read(16 * 1024 * 1024), resp.headers.get("content-type") or "image/jpeg"
        except Exception:
            raise HTTPException(status_code=404, detail="Not Found")
        return Response(data, media_type=kind, headers={"Cache-Control": "private, max-age=86400"})

    @r.get("/ours/media/{vid}")
    def media(vid: str, request: Request, a: str = "", exp: int = 0, sig: str = ""):
        """The video, streamed from BipPic (Range passed through). The signed link is the permission."""
        check("media", vid, a, exp, sig)
        rng = request.headers.get("range")
        try:
            resp = link.fetch(vid, "stream", a, headers={"Range": rng} if rng else None)
        except urllib.error.HTTPError as e:
            raise HTTPException(status_code=416 if e.code == 416 else 404, detail="Not Found")
        except Exception:
            raise HTTPException(status_code=502, detail="Your family's videos can't be reached right now")
        status = getattr(resp, "status", 200)
        headers = {k: v for k, v in resp.headers.items()
                   if k.lower() in ("content-type", "content-length", "content-range", "accept-ranges")}
        headers["Cache-Control"] = "private, no-store"

        def body():
            try:
                while True:
                    chunk = resp.read(64 * 1024)
                    if not chunk:
                        break
                    yield chunk
            finally:
                resp.close()

        return StreamingResponse(body(), status_code=status, headers=headers)

    return r


def is_ours(item: dict, ids: Callable[[], Optional[list[dict]]]) -> bool:
    """A kid's source item that really is one of the family's videos (its page on this server, in the kids set)."""
    if item.get("source") != "OURS":
        return False
    path = urllib.parse.urlsplit(item.get("url") or "").path
    if not path.startswith(PATH):
        return False
    vid = path[len(PATH):]
    return any(x["id"] == vid for x in (ids() or []))
