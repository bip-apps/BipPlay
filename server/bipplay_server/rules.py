"""Engine rules ("rule packs") for the apps' own engine: signed DATA, never code.

A pack lists the InnerTube "ways in" the apps' own engine may use (app identities and which plain-link
formats to accept), politeness numbers and a kill switch per way (docs/ENGINES.md). The server:

- fetches the newest pack once a day from ``BIPPLAY_RULES_URL`` (a static file in the public repository),
- keeps it only if the Ed25519 signature matches the key below, the format is known, the sequence number
  is higher than the one it has (no rollback) and it has not expired; otherwise the last good pack stays,
- serves it to phones and TVs at ``GET /rules`` (they check the signature again themselves).

The owner can also drop a signed pack at ``<data>/rules/pack.json``; it is checked the same way at start.
``BIPPLAY_RULES=false`` turns the daily fetch off. Nothing here interprets the pack beyond these checks.
"""

from __future__ import annotations

import base64
import binascii
import json
import logging
import os
import threading
import time
import urllib.error
import urllib.request
from datetime import date, datetime, timezone
from typing import Any, Callable

log = logging.getLogger("bipplay.rules")

FORMAT = 1
# The public half of the rules signing key (same as the apps' RulePacks.SIGNER_HEX).
SIGNER_HEX = "bd968599d3ee615416ea8b8614fe84bdbd7d251a4ae208d3f77ed1cf37fa74f5"
DEFAULT_URL = "https://raw.githubusercontent.com/bip-apps/BipPlay/rules/pack.json"
MAX_BYTES = 64 * 1024
REFRESH_S = 24 * 3600
CLOCK_SKEW_S = 24 * 3600


class PackError(ValueError):
    """Why a pack was refused: bad-signature, not-newer, expired, wrong-format, malformed, too-large..."""

    def __init__(self, reason: str, detail: str = ""):
        super().__init__(f"{reason}: {detail}" if detail else reason)
        self.reason = reason


def _when(text: str) -> float:
    if len(text) == 10:
        return datetime.combine(date.fromisoformat(text), datetime.min.time(), timezone.utc).timestamp()
    return datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc).timestamp()


def verify(text: str | bytes, now: float | None = None, min_sequence: int = 0, allow_same: bool = False,
           signer_hex: str = SIGNER_HEX) -> dict[str, Any]:
    """Checks a pack envelope; returns its payload. Raises :class:`PackError`."""
    from Cryptodome.Signature import eddsa  # pycryptodomex (also used by yt-dlp)

    raw = text.encode("utf-8") if isinstance(text, str) else text
    if len(raw) > MAX_BYTES:
        raise PackError("too-large")
    try:
        env = json.loads(raw)
        if env.get("format") != FORMAT:
            raise PackError("wrong-format")
        data = base64.b64decode(env["payload"], validate=True)
        sig = base64.b64decode(env["signature"], validate=True)
    except PackError:
        raise
    except (ValueError, KeyError, TypeError, AttributeError, binascii.Error) as e:
        raise PackError("malformed", str(e)[:80]) from None
    try:
        eddsa.new(eddsa.import_public_key(bytes.fromhex(signer_hex)), "rfc8032").verify(data, sig)
    except ValueError:
        raise PackError("bad-signature") from None
    try:
        payload = json.loads(data)
        if payload.get("format") != FORMAT:
            raise PackError("wrong-format")
        seq = int(payload["sequence"])
        issued, expires = _when(payload["issued"]), _when(payload["expires"])
        if not isinstance(payload.get("ways"), list) or not payload["ways"]:
            raise PackError("malformed", "no ways in")
    except PackError:
        raise
    except (ValueError, KeyError, TypeError, AttributeError) as e:
        raise PackError("malformed", str(e)[:80]) from None
    now = time.time() if now is None else now
    if seq < min_sequence or (seq == min_sequence and not allow_same):
        raise PackError("not-newer", f"{seq} <= {min_sequence}")
    if expires <= now:
        raise PackError("expired")
    if issued > now + CLOCK_SKEW_S:
        raise PackError("not-yet-valid")
    return payload


def _download(url: str) -> bytes | None:
    """The pack file, or None when none is published (404). Size-capped."""
    if not url.startswith("https://"):
        raise PackError("malformed", "rules URL must be https://")
    req = urllib.request.Request(url, headers={"User-Agent": "BipPlay-server"})
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:  # noqa: S310 (https only, checked above)
            data = resp.read(MAX_BYTES + 1)
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise
    if len(data) > MAX_BYTES:
        raise PackError("too-large")
    return data


class RuleStore:
    """The server's current pack (file-backed), refreshed at most once a day."""

    def __init__(self, path: str, url: str = DEFAULT_URL, fetch: Callable[[str], bytes | None] = _download,
                 clock: Callable[[], float] = time.time, signer_hex: str = SIGNER_HEX):
        self.path, self.url, self.fetch, self.clock, self.signer_hex = path, url, fetch, clock, signer_hex
        self._lock = threading.Lock()
        self._text: str | None = None
        self._payload: dict[str, Any] | None = None
        self.checked_at = 0.0
        self.ok_at = 0.0
        self.problem: str | None = None
        self._load()

    def _load(self) -> None:
        try:
            with open(self.path, encoding="utf-8") as f:
                text = f.read()
            self._payload = verify(text, self.clock(), allow_same=True, signer_hex=self.signer_hex)
            self._text = text
        except FileNotFoundError:
            pass
        except (OSError, PackError) as e:
            log.warning("stored engine rules not used: %s", e)

    @property
    def sequence(self) -> int:
        return int(self._payload["sequence"]) if self._payload else 0

    def current(self) -> dict[str, Any] | None:
        """The envelope to serve (as JSON), or None (no pack, or it expired)."""
        with self._lock:
            if not self._text or not self._payload or _when(self._payload["expires"]) <= self.clock():
                return None
            return json.loads(self._text)

    def offer(self, text: str | bytes) -> bool:
        """Takes a pack if it passes every check and is newer. Returns True when it replaced the current one."""
        with self._lock:
            try:
                payload = verify(text, self.clock(), min_sequence=self.sequence, signer_hex=self.signer_hex)
            except PackError as e:
                self.problem = None if e.reason == "not-newer" else e.reason
                if self.problem:
                    log.warning("engine rules refused: %s", e)
                return False
            body = text.decode("utf-8") if isinstance(text, bytes) else text
            os.makedirs(os.path.dirname(self.path) or ".", exist_ok=True)
            tmp = self.path + ".tmp"
            with open(tmp, "w", encoding="utf-8") as f:
                f.write(body)
            os.replace(tmp, self.path)
            self._text, self._payload, self.problem = body, payload, None
            log.info("engine rules updated (sequence %s)", payload["sequence"])
            return True

    def refresh_if_due(self) -> bool:
        """At most once a day: fetch, check, keep if newer. Never raises."""
        now = self.clock()
        if now - self.checked_at < REFRESH_S:
            return False
        self.checked_at = now
        try:
            data = self.fetch(self.url)
        except Exception as e:  # network, HTTP error...: keep what we have
            log.info("engine rules check failed: %s", e)
            return False
        self.ok_at = now
        if data is None:
            return False
        return self.offer(data)

    def status(self) -> dict[str, Any]:
        p = self._payload
        return {"sequence": self.sequence, "issued": p.get("issued") if p else None,
                "expires": p.get("expires") if p else None, "checkedAt": int(self.checked_at),
                "okAt": int(self.ok_at), "problem": self.problem}

    def loop(self) -> None:
        time.sleep(120)  # let the server start first
        while True:
            self.refresh_if_due()
            time.sleep(3600)
