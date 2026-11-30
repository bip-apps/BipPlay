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

Codes are long random strings (``secrets.token_urlsafe``); only their hash is stored. Many wrong
codes lock redeeming for a while, like pairing codes.
"""
from __future__ import annotations

import hashlib
import json
import os
import secrets
import tempfile
import threading
import time
from typing import Any, Optional

TTL_S = 7 * 86400
MAX_ACTIVE = 30
LOCK_AFTER_FAILURES = 30
LOCK_WINDOW_S = 10 * 60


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

    def create(self, profile: dict[str, Any], by: str, server: str = "") -> tuple[str, dict[str, Any]]:
        """[server]: this server's address as the inviting phone knows it (where the new phone connects)."""
        code = secrets.token_urlsafe(18)
        now = self.clock()
        entry = {"id": secrets.token_hex(6), "hash": _hash(code), "profile": profile["id"], "name": profile.get("name") or "",
                 "kind": profile.get("kind") or "adult", "by": by[:40], "server": server[:200], "createdAt": int(now),
                 "expiresAt": int(now + TTL_S), "usedAt": None}
        with self.lock:
            items = self._live(self._load())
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
