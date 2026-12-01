"""Sync state merging for BipPlay.

State format (shared with the Android app):

{
  "subscriptions": {"<channel url>": {"name": str, "avatar": str|None,
                                      "updatedAt": int(ms), "deleted": bool}},
  "history":       {"<video url>":   {"title": str, "uploader": str, "thumbnail": str|None,
                                      "durationMs": int, "positionMs": int,
                                      "updatedAt": int(ms), "deleted": bool}},
  "likes":         {"<video url>":   {"title": str, "uploader": str, "uploaderUrl": str|None,
                                      "thumbnail": str|None, "rating": 1 | -1,
                                      "updatedAt": int(ms), "deleted": bool}},
  "playlists":     {"pl-<id>":       {"title": str, "createdAt": int(ms),
                                      "updatedAt": int(ms), "deleted": bool},
                    "pl-<id> <video url>": {"title": str, "uploader": str, "thumbnail": str|None,
                                      "durationSec": int, "pos": float,
                                      "updatedAt": int(ms), "deleted": bool}}
}

"playlists" are the profile's own playlists ("My playlists"): one entry per playlist and one per
video in it, so adding, removing and moving videos on two devices merge without losing any.

Merging is per entry: the version with the newest ``updatedAt`` wins, so a delete on one
device (``deleted: true``) beats an older add on another, and vice versa.
"""

from __future__ import annotations

import json
import os
import re
import tempfile
import threading
from typing import Any

SECTIONS = ("subscriptions", "history", "likes", "playlists")
MAX_HISTORY = 3000
MAX_SUBSCRIPTIONS = 5000
MAX_PLAYLIST_ENTRIES = 20000   # playlists and their videos together (the app allows 200 x 5000 at most locally)
_PLAYLIST_KEY = re.compile(r"^pl-[A-Za-z0-9_-]{6,64}( https://\S{1,500})?$")


def _key_ok(section: str, key: Any) -> bool:
    if not isinstance(key, str):
        return False
    if section == "playlists":
        return bool(_PLAYLIST_KEY.match(key))
    return key.startswith("https://") and len(key) <= 500
MAX_STR = 2000


def empty_state() -> dict[str, Any]:
    return {s: {} for s in SECTIONS}


def _clean_entry(entry: Any) -> dict[str, Any] | None:
    """Keep only simple JSON values and require an integer updatedAt."""
    if not isinstance(entry, dict):
        return None
    updated = entry.get("updatedAt")
    if not isinstance(updated, int) or isinstance(updated, bool):
        return None
    out: dict[str, Any] = {}
    for key, value in entry.items():
        if not isinstance(key, str) or len(key) > 64:
            continue
        if isinstance(value, str):
            out[key] = value[:MAX_STR]
        elif isinstance(value, (int, float, bool)) or value is None:
            out[key] = value
    return out


def sanitize(state: Any) -> dict[str, Any]:
    clean = empty_state()
    if not isinstance(state, dict):
        return clean
    for section in SECTIONS:
        entries = state.get(section)
        if not isinstance(entries, dict):
            continue
        for key, entry in entries.items():
            if not _key_ok(section, key):
                continue
            e = _clean_entry(entry)
            if e is not None:
                clean[section][key] = e
    return clean


def merge(a: dict[str, Any], b: dict[str, Any]) -> dict[str, Any]:
    result = empty_state()
    for section in SECTIONS:
        merged = dict(a.get(section, {}))
        for key, entry in b.get(section, {}).items():
            current = merged.get(key)
            if current is None or entry["updatedAt"] >= current["updatedAt"]:
                merged[key] = entry
        result[section] = merged

    # Keep the stored file bounded.
    hist = sorted(result["history"].items(), key=lambda kv: kv[1]["updatedAt"], reverse=True)
    result["history"] = dict(hist[:MAX_HISTORY])
    subs = sorted(result["subscriptions"].items(), key=lambda kv: kv[1]["updatedAt"], reverse=True)
    result["subscriptions"] = dict(subs[:MAX_SUBSCRIPTIONS])
    likes = sorted(result["likes"].items(), key=lambda kv: kv[1]["updatedAt"], reverse=True)
    result["likes"] = dict(likes[:MAX_HISTORY])
    # Playlists: when over the limit, forget old deletions before anything still in a playlist.
    lists = sorted(result["playlists"].items(),
                   key=lambda kv: (not kv[1].get("deleted"), kv[1]["updatedAt"]), reverse=True)
    result["playlists"] = dict(lists[:MAX_PLAYLIST_ENTRIES])
    return result


class SyncStore:
    """Thread-safe JSON file store with atomic writes."""

    def __init__(self, path: str):
        self.path = path
        self._lock = threading.Lock()
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)

    def load(self) -> dict[str, Any]:
        try:
            with open(self.path, encoding="utf-8") as f:
                return sanitize(json.load(f))
        except (FileNotFoundError, json.JSONDecodeError):
            return empty_state()

    def merge_and_save(self, incoming: Any) -> dict[str, Any]:
        with self._lock:
            merged = merge(self.load(), sanitize(incoming))
            directory = os.path.dirname(self.path) or "."
            fd, tmp = tempfile.mkstemp(dir=directory, prefix=".sync-", suffix=".json")
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    json.dump(merged, f, ensure_ascii=False)
                os.replace(tmp, self.path)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
            return merged
