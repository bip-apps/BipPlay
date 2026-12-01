"""Family invites: a link a parent sends (WhatsApp…) to set BipPlay up on a new person's phone.

- A parent creates an invite for a profile (an existing one, or a new one created with it).
- The link opens the public family page (served by the BipPic server, the only part reachable from
  the internet): it shows who invites whom and a "Download BipPlay" button. That page asks this
  server about the invite over the home server's private network (``/invites/page/…``, with its own
  token, ``BIPPLAY_INVITE_PAGE_TOKEN``), and gets the app file the same way. This server itself stays
  private (Tailscale + home Wi-Fi), as before.
- BipPlay works right after installing, anywhere (the phone's own engines). The invite connects
  the phone to this server by itself the first time it is on the home Wi-Fi or Tailscale
  (``POST /invites/redeem``), within 7 days, once, and opens the invited profile.

Without the family page (a friend's server, or the public app from GitHub) the invite is the app
link itself (:func:`app_link`): the parent's phone shows it as a QR code (or sends it), and the new
phone scans it in Settings -> Home server -> Join a circle. The page is optional.

Codes are long random strings (``secrets.token_urlsafe``); only their hash is stored. Many wrong
codes lock redeeming for a while, like pairing codes.

Circle invites (one QR code for photos and videos, owner 2026-12-01): the QR code is the BipPic
server's photo invite page, ``/join/<photo code>``. This invite's code is worked out from the photo
code and the shared page token (:func:`circle_code`, the same as BipPic's ``bipplay_invite.circle_code``),
so neither server stores the other's code. Made in BipPic ("Photos and videos"), its server asks this
one to create the video half (``POST /invites/internal``, page token, private network only). Made here
("Also invite to photos"), the invite is marked ``photos`` and BipPic makes the photo half the first time
its page is opened. Each half is used and expires on its own.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import tempfile
import threading
import time
import urllib.parse
from typing import Any, Optional

TTL_S = 7 * 86400
MAX_ACTIVE = 30
LOCK_AFTER_FAILURES = 30
LOCK_WINDOW_S = 10 * 60


def fingerprint(raw: Optional[str]) -> Optional[str]:
    """A certificate's SHA-256 fingerprint ("AB:CD:…" or "abcd…") -> 64 lowercase hex, or None if malformed."""
    hexa = (raw or "").strip().replace(":", "").lower()
    return hexa if len(hexa) == 64 and all(c in "0123456789abcdef" for c in hexa) else None



def pin_applies(server: str) -> bool:
    """A certificate fingerprint only belongs on a link to a home IP address ("Home Wi-Fi only", the
    installer's own certificate). A name (Tailscale, a domain) has a real certificate: pinning the home
    one there would block the phone (owner, 2026-11-30: servers can have both kinds of access)."""
    import ipaddress
    host = urllib.parse.urlsplit(server if "://" in server else "https://" + server).hostname or ""
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


def app_link(code: str, server: str, *, kind: str = "adult", name: str = "", age: Any = None,
             lan: Optional[str] = None, fp: Optional[str] = None) -> str:
    """The invite as the app opens it (the format the app's FamilyInvite.parse reads):
    ``bipplay://invite?c=<code>&s=<server, url-encoded>[&l=<home ip>][&fp=<sha256>][&k=kid&n=<name>&a=<age>]``.
    ``fp``: a "Home Wi-Fi only" server's own certificate, so the new phone trusts exactly that one.
    A kid's invite makes the new phone a kid's phone from the start (name and age)."""
    q = urllib.parse.quote
    link = f"bipplay://invite?c={q(code, safe='')}&s={q(server, safe='')}"
    if lan:
        link += f"&l={q(lan, safe='')}"
    if fp and pin_applies(server):
        link += f"&fp={fp}"
    if kind == "kid":
        link += f"&k=kid&n={q((name or 'Kid')[:40], safe='')}"
        if isinstance(age, int) and not isinstance(age, bool) and 3 <= age <= 17:
            link += f"&a={age}"
    return link


def circle_code(token: str, photo_code: str) -> str:
    """The code of a circle invite's video half, from its photo code (see the module notes)."""
    mac = hmac.new(token.encode(), b"bip-circle-videos:" + photo_code.encode(), hashlib.sha256).digest()
    return base64.urlsafe_b64encode(mac).decode().rstrip("=")[:32]


def _hash(code: str) -> str:
    return hashlib.sha256((code or "").strip().encode()).hexdigest()


class Invites:
    def __init__(self, path: str, clock=time.time):
        self.path = path
        self.clock = clock
        self.lock = threading.Lock()
        self.failures: list[float] = []

    def _load(self) -> list[dict[str, Any]]:
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            return data if isinstance(data, list) else []
        except (OSError, ValueError):
            return []

    def _save(self, items: list[dict[str, Any]]) -> None:
        d = os.path.dirname(self.path) or "."
        os.makedirs(d, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=d, prefix=".invites-")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(items, f)
        os.replace(tmp, self.path)

    def _live(self, items: list[dict[str, Any]]) -> list[dict[str, Any]]:
        now = self.clock()
        # Used or expired invites are kept a week (the parent sees "joined"), then forgotten.
        return [i for i in items if i["expiresAt"] > now - 7 * 86400]

    def create(self, profile: dict[str, Any], by: str, server: str = "", code: Optional[str] = None,
               photos: bool = False) -> tuple[str, dict[str, Any]]:
        """[server]: this server's address as the inviting phone knows it (where the new phone connects).
        [code]: a circle invite's worked-out code (else a new random one); [photos]: a circle invite made
        here, whose photo half BipPic makes when its page is first opened."""
        code = code or secrets.token_urlsafe(18)
        now = self.clock()
        entry = {"id": secrets.token_hex(6), "hash": _hash(code), "profile": profile["id"], "name": profile.get("name") or "",
                 "kind": profile.get("kind") or "adult", "by": by[:40], "server": server[:200], "createdAt": int(now),
                 "expiresAt": int(now + TTL_S), "usedAt": None, "photos": bool(photos)}
        with self.lock:
            items = self._live(self._load())
            if any(i["hash"] == entry["hash"] for i in items):
                raise ValueError("this invite already exists")
            open_ = [i for i in items if not i["usedAt"] and i["expiresAt"] > now]
            if len(open_) >= MAX_ACTIVE:
                drop = sorted(open_, key=lambda i: i["createdAt"])[0]["id"]
                items = [i for i in items if i["id"] != drop]
            items.append(entry)
            self._save(items)
        return code, self.public(entry)

    @staticmethod
    def public(entry: dict[str, Any]) -> dict[str, Any]:
        return {k: v for k, v in entry.items() if k != "hash"}

    def list(self) -> list[dict[str, Any]]:
        return [self.public(i) for i in self._live(self._load())]

    def last_server(self) -> str:
        """The address a parent's phone gave for the newest invite ("" if none): where new phones connect,
        for circle invites made in BipPic when BIPPLAY_PUBLIC_URL isn't set."""
        items = sorted(self._load(), key=lambda i: i.get("createdAt", 0))
        return next((i["server"] for i in reversed(items) if str(i.get("server") or "").startswith("https://")), "")

    def revoke(self, invite_id: str) -> bool:
        with self.lock:
            items = self._load()
            kept = [i for i in items if i["id"] != invite_id]
            self._save(kept)
            return len(kept) != len(items)

    def find(self, code: Optional[str]) -> Optional[dict[str, Any]]:
        """A valid, unused, unexpired invite for this code (for the family page), or None."""
        if not code or len(code) > 64:
            return None
        h, now = _hash(code), self.clock()
        return next((i for i in self._load() if i["hash"] == h and not i["usedAt"] and i["expiresAt"] > now), None)

    def locked(self) -> bool:
        now = self.clock()
        self.failures = [t for t in self.failures if now - t < LOCK_WINDOW_S]
        return len(self.failures) >= LOCK_AFTER_FAILURES

    def redeem(self, code: Optional[str]) -> Optional[dict[str, Any]]:
        """The invite, once (then it is used), or None."""
        now = self.clock()
        with self.lock:
            if self.locked():
                return None
            items = self._load()
            h = _hash(code or "")
            hit = next((i for i in items if i["hash"] == h and not i["usedAt"] and i["expiresAt"] > now), None) \
                if code and len(code) <= 64 else None
            if hit is None:
                self.failures.append(now)
                return None
            hit["usedAt"] = int(now)
            self._save(items)
            return self.public(hit)
