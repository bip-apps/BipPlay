"""Crash reports from the family's own apps (owner, 2026-12-04: "reliable"; problems reach the home
server so they get fixed before anyone has to explain them).

A report is what the app saved when it closed unexpectedly: app version, Android version, device model,
time and the error's stack trace. No videos, no searches, no names. Only the newest MAX_KEPT are kept.
"""
import json
import os
import threading
import time
import uuid

MAX_KEPT = 30
MAX_TEXT = 32 * 1024


def _printable(s: str, limit: int) -> str:
    s = "".join(ch if ch.isprintable() or ch in "\n\t" else "?" for ch in s)
    return s[:limit]


class CrashBox:
    def __init__(self, folder: str):
        self.folder = folder
        self._lock = threading.Lock()

    def save(self, data: dict, device: str) -> dict:
        if not isinstance(data, dict):
            raise ValueError("a report is an object")
        text = data.get("text")
        if not isinstance(text, str) or not text.strip():
            raise ValueError("empty report")
        report = {
            "id": uuid.uuid4().hex[:12],
            "received": int(time.time()),
            "device": _printable(str(device or "phone"), 40),
            "app": _printable(str(data.get("app") or "BipPlay"), 40),
            "first": _printable(text.strip().splitlines()[0], 200),
            "text": _printable(text, MAX_TEXT),
        }
        with self._lock:
            os.makedirs(self.folder, exist_ok=True)
            path = os.path.join(self.folder, f"{time.time_ns():020d}-{report['id']}.json")
            with open(path, "w", encoding="utf-8") as f:
                json.dump(report, f)
            self._trim()
        return report

    def _files(self) -> list:
        if not os.path.isdir(self.folder):
            return []
        return sorted(n for n in os.listdir(self.folder) if n.endswith(".json"))

    def _trim(self) -> None:
        names = self._files()
        for old in names[:-MAX_KEPT]:
            try:
                os.remove(os.path.join(self.folder, old))
            except OSError:
                pass

    def recent(self, limit: int = 10) -> list:
        out = []
        for name in reversed(self._files()[-limit:]):
            try:
                with open(os.path.join(self.folder, name), encoding="utf-8") as f:
                    r = json.load(f)
                out.append({k: r.get(k) for k in ("id", "received", "device", "app", "first")})
            except (OSError, ValueError):
                continue
        return out
