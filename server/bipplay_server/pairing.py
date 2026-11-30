"""Connecting a phone / TV without typing the long token: one-time pairing codes.

A connected device (or the server terminal) asks for a code such as ``K7QF-M2XD``. It is shown
as a QR code (``https://<server>/pair#c=K7QFM2XD``); the new device scans it, sends the code to
``POST /pair`` and gets the token back. Codes work once, expire after 10 minutes, and only their
hash is stored. Guessing is hopeless: 32^8 codes, and many wrong tries lock pairing for a while.

Terminal (first phone):  docker exec bipplay-server python -m bipplay_server.pairing https://<server>
"""

from __future__ import annotations

import hashlib
import json
import os
import secrets
import sys
import tempfile
import threading
import time

ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"  # no 0/O, 1/I: easy to read and type
CODE_LEN = 8
TTL_S = 10 * 60
MAX_ACTIVE = 10
LOCK_AFTER_FAILURES = 30
LOCK_WINDOW_S = 10 * 60


def normalize(code: str | None) -> str:
    return "".join(ch for ch in (code or "").upper() if ch.isalnum())[:32]


def pretty(code: str) -> str:
    return f"{code[:4]}-{code[4:]}"


def _hash(code: str) -> str:
    return hashlib.sha256(normalize(code).encode()).hexdigest()


class PairingCodes:
    """Codes live in a small file so the terminal command and the server share them."""

    def __init__(self, path: str, clock=time.time):
        self.path = path
        self.clock = clock
        self.lock = threading.Lock()
        self.failures: list[float] = []

    def _load(self) -> dict[str, float]:
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            return {k: float(v) for k, v in data.items() if isinstance(k, str)}
        except (OSError, ValueError, AttributeError):
            return {}

    def _save(self, codes: dict[str, float]) -> None:
        d = os.path.dirname(self.path) or "."
        os.makedirs(d, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=d, prefix=".pair-")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(codes, f)
        os.replace(tmp, self.path)

    def create(self) -> tuple[str, int]:
        """A new code and its lifetime in seconds."""
        now = self.clock()
        code = "".join(secrets.choice(ALPHABET) for _ in range(CODE_LEN))
        with self.lock:
            codes = {h: exp for h, exp in self._load().items() if exp > now}
            if len(codes) >= MAX_ACTIVE:  # keep the newest ones
                for h in sorted(codes, key=codes.get)[: len(codes) - MAX_ACTIVE + 1]:
                    codes.pop(h)
            codes[_hash(code)] = now + TTL_S
            self._save(codes)
        return code, TTL_S

    def locked(self) -> bool:
        now = self.clock()
        self.failures = [t for t in self.failures if now - t < LOCK_WINDOW_S]
        return len(self.failures) >= LOCK_AFTER_FAILURES

    def redeem(self, code: str | None) -> bool:
        """True once for a valid, unexpired code (then it is gone)."""
        now = self.clock()
        with self.lock:
            if self.locked():
                return False
            codes = {h: exp for h, exp in self._load().items() if exp > now}
            h = _hash(code or "")
            ok = len(normalize(code)) == CODE_LEN and codes.pop(h, None) is not None
            self._save(codes)
            if not ok:
                self.failures.append(now)
            return ok


def pair_link(server_url: str, code: str, lan: str | None = None) -> str:
    link = f"{server_url.rstrip('/')}/pair#c={normalize(code)}"
    return link + (f"&l={lan}" if lan else "")


PAGE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Connect BipPlay</title>
<style>
 body{font-family:system-ui,sans-serif;background:#111;color:#eee;margin:0;padding:32px 20px;text-align:center}
 h1{font-size:1.4em} p{color:#bbb;line-height:1.5;max-width:28em;margin:12px auto}
 a.btn{display:inline-block;background:#e53935;color:#fff;text-decoration:none;padding:14px 28px;border-radius:28px;font-weight:600;margin:16px}
 code{font-size:1.6em;letter-spacing:.12em;color:#fff}
</style></head><body>
<h1>Connect BipPlay to this home server</h1>
<p id="ok" hidden>Tap the button: BipPlay opens and asks you to confirm.</p>
<a class="btn" id="open" href="#" hidden>Open in BipPlay</a>
<p id="manual" hidden>Or in BipPlay: Settings &rarr; Home server, type this server's address and this code in the Token box:<br><code id="code"></code></p>
<p id="bad" hidden>This link has no code. Ask for a new QR code on a connected device (Settings &rarr; Connect another device).</p>
<p>The code works once and expires after 10 minutes.</p>
<script>
 const q = new URLSearchParams(location.hash.slice(1)); const c = q.get("c"), l = q.get("l");
 if (c) {
  const p = new URLSearchParams({s: location.origin, c: c}); if (l) p.set("l", l);
  document.getElementById("open").href = "intent://pair?" + p + "#Intent;scheme=bipplay;end";
  document.getElementById("code").textContent = c.slice(0, 4) + "-" + c.slice(4);
  for (const id of ["ok", "open", "manual"]) document.getElementById(id).hidden = false;
 } else document.getElementById("bad").hidden = false;
</script></body></html>
"""


def main(argv: list[str]) -> int:
    url = (argv[1] if len(argv) > 1 else os.environ.get("BIPPLAY_PUBLIC_URL", "")).strip()
    if not url.startswith("https://"):
        print("Usage: python -m bipplay_server.pairing https://<your server's Tailscale address>")
        return 2
    lan = argv[2] if len(argv) > 2 else None
    codes = PairingCodes(os.path.join(os.environ.get("BIPPLAY_DATA", "/data"), "pair-codes.json"))
    code, ttl = codes.create()
    link = pair_link(url, code, lan)
    try:
        import qrcode

        qr = qrcode.QRCode(border=2, error_correction=qrcode.constants.ERROR_CORRECT_M)
        qr.add_data(link)
        qr.print_ascii(invert=True)
    except ImportError:
        pass
    print(f"\nScan with the phone's camera (or BipPlay > Settings > Scan QR code).")
    print(f"Or type in BipPlay > Settings > Home server: address {url}  token {pretty(code)}")
    print(f"Valid {ttl // 60} minutes, once.  Link: {link}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
