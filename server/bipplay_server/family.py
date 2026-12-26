"""Family profiles and Kids mode.

Each profile has its own sync data (subscriptions, history, likes), interests, "For you" feed,
recommendation events and search history. The original single-user data is the "home" profile
and stays where it was (no migration). Other profiles live in <data>/profiles/<id>/.

Kid profiles are enforced here, on the server (the apps play through the server for kids):
  * allowed channels only (search, lists, related, feed and playback),
  * videos with an age limit are refused,
  * a daily time limit and a bedtime window, counted from "watch" events the apps send.
A kid's channels are the ones a parent added plus, once the parent sets the kid's age,
"BipPlay picks": kid-safe channels for that age and language from kids_catalog.json (a parent
can remove any of them). Topics the kid likes rank their videos higher.
Changing profiles needs a parent PIN once any adult profile has one.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import secrets
import threading
import time
from datetime import datetime, timedelta, timezone
from typing import Any, Callable
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from .discovery import SearchHistory, Suggestions
from .recommend import FeedService, JsonFile
from .sync import SyncStore

HOME = "home"
_ID = re.compile(r"^[a-z0-9][a-z0-9-]{0,31}$")
_URL = re.compile(r"^https://(www\.|m\.)?youtube\.com/")
_TIME = re.compile(r"^([01]\d|2[0-3]):[0-5]\d$")
LANGS = ("EN", "FR", "AR", "KAB")
COLORS = ("#4EE9FA", "#AB8BFF", "#93E6C0", "#FFB86B", "#FF6B9A", "#6BA8FF")
_CATALOG_FILE = os.path.join(os.path.dirname(__file__), "kids_catalog.json")
_catalog_cache: dict[str, Any] = {}


def kids_catalog() -> dict[str, Any]:
    """{"topics": {id: [EN label, FR label]}, "channels": [...]} (loaded once)."""
    if not _catalog_cache:
        with open(_CATALOG_FILE, encoding="utf-8") as f:
            _catalog_cache.update(json.load(f))
    return _catalog_cache


def topic_label(topic: str) -> str:
    return (kids_catalog()["topics"].get(topic) or [topic])[0]


def _hash_pin(pin: str, salt: str) -> str:
    return hashlib.pbkdf2_hmac("sha256", pin.encode(), bytes.fromhex(salt), 120_000).hex()


def _clean_channels(raw: Any) -> list[dict[str, str]]:
    out, seen = [], set()
    for c in (raw or [])[:200]:
        if not isinstance(c, dict):
            continue
        url, name = str(c.get("url") or "")[:300], str(c.get("name") or "")[:120].strip()
        if _URL.match(url) and url not in seen:
            seen.add(url)
            out.append({"url": url, "name": name or url})
    return out


def _clean_avatar(raw: Any) -> str | None:
    """A profile picture: one emoji (a few code points: skin tones, ZWJ sequences), or None."""
    if not isinstance(raw, str):
        return None
    text = raw.strip()
    if not text or len(text) > 16 or any(ch.isalnum() or ch.isspace() or ord(ch) < 32 for ch in text):
        return None
    return text


LEARNING_TOPICS = {"science", "space", "maths", "coding", "world", "languages", "stories", "animals", "building"}


def learning_stars(profile: dict[str, Any], history: dict[str, dict[str, Any]], now: float | None = None,
                   days: int = 7) -> int:
    """Kids: one star per learning video finished (90%) in the last ``days`` days, from a channel
    of theirs about a learning topic (science, maths, space, stories...)."""
    if profile.get("kind") != "kid":
        return 0
    now_ms = (now or time.time()) * 1000
    topics_of = {}
    for c in kid_channels(profile):
        t = set(c.get("topics") or [])
        topics_of[(c.get("url") or "").rstrip("/")] = t
        if c.get("name"):
            topics_of[c["name"].strip().casefold()] = t
    stars = 0
    for e in history.values():
        if e.get("deleted") or now_ms - (e.get("updatedAt") or 0) > days * 86_400_000:
            continue
        dur, pos = e.get("durationMs") or 0, e.get("positionMs") or 0
        if dur <= 0 or pos < 0.9 * dur:
            continue
        t = topics_of.get((e.get("uploaderUrl") or "").rstrip("/")) or topics_of.get((e.get("uploader") or "").strip().casefold())
        if t and t & LEARNING_TOPICS:
            stars += 1
    return stars


def _clean_kids(raw: Any) -> dict[str, Any]:
    raw = raw if isinstance(raw, dict) else {}
    bed = raw.get("bedtime") if isinstance(raw.get("bedtime"), dict) else {}
    start, end = str(bed.get("from") or ""), str(bed.get("to") or "")
    minutes = raw.get("dailyMinutes")
    offset = raw.get("utcOffsetMin")
    age = raw.get("age")
    topics = kids_catalog()["topics"]
    return {
        "allowedChannels": _clean_channels(raw.get("allowedChannels")),
        "dailyMinutes": int(minutes) if isinstance(minutes, int) and 0 <= minutes <= 24 * 60 else 0,  # 0 = no limit
        "bedtime": {"from": start, "to": end} if _TIME.match(start) and _TIME.match(end) else None,
        # Kept for older apps only; the kids rules use "timeZone" (or the home server's zone).
        "utcOffsetMin": int(offset) if isinstance(offset, int) and -14 * 60 <= offset <= 14 * 60 else 0,
        # The phone's time zone (e.g. "America/Los_Angeles"): bedtime and "today" follow summer time.
        "timeZone": _clean_zone(raw.get("timeZone")),
        # Age turns on "BipPlay picks" for that age (None = only the channels added by hand).
        "age": int(age) if isinstance(age, int) and not isinstance(age, bool) and 3 <= age <= 17 else None,
        "suggestions": raw.get("suggestions") is not False,
        # Strictness for videos from other channels: little / kid / older (None = from the age).
        "level": raw.get("level") if raw.get("level") in ("little", "kid", "older") else None,
        "topics": list(dict.fromkeys(t for t in (raw.get("topics") or []) if isinstance(t, str) and t in topics))[:12],
        "blockedPicks": [u for u in dict.fromkeys(str(x)[:300] for x in (raw.get("blockedPicks") or [])) if _URL.match(u)][:100],
    }


class ProfileRegistry:
    """profiles.json: the household's profiles. PINs are stored as salted PBKDF2 hashes."""

    def __init__(self, path: str):
        self.file = JsonFile(path)
        self.lock = threading.Lock()
        data = self.file.load({"profiles": []})
        if not any(p.get("id") == HOME for p in data["profiles"]):
            data["profiles"].insert(0, {"id": HOME, "name": "Home", "kind": "adult", "color": COLORS[0],
                                        "languages": [], "pin": None, "kids": None})
            self.file.save(data)

    def _all(self) -> list[dict[str, Any]]:
        return self.file.load({"profiles": []})["profiles"]

    def get(self, pid: str) -> dict[str, Any] | None:
        return next((p for p in self._all() if p["id"] == pid), None)

    @staticmethod
    def public(p: dict[str, Any]) -> dict[str, Any]:
        return {k: v for k, v in p.items() if k != "pin"} | {"hasPin": bool(p.get("pin"))}

    def list(self) -> list[dict[str, Any]]:
        return [self.public(p) for p in self._all()]

    def parent_pin_required(self) -> bool:
        return any(p.get("kind") == "adult" and p.get("pin") for p in self._all())

    def check_parent_pin(self, pin: str | None) -> bool:
        """True if no adult has a PIN yet (first setup) or `pin` matches an adult's PIN."""
        adults = [p for p in self._all() if p.get("kind") == "adult" and p.get("pin")]
        if not adults:
            return True
        if not pin:
            return False
        return any(hmac.compare_digest(_hash_pin(pin, a["pin"]["salt"]), a["pin"]["hash"]) for a in adults)

    @staticmethod
    def _pin_epoch(profiles: list[dict[str, Any]]) -> str:
        # Random salts change with PIN changes; no PIN value or verifier is returned to clients.
        material = sorted((p["id"], p.get("kind", "adult"), (p.get("pin") or {}).get("salt", ""))
                          for p in profiles)
        return hashlib.sha256(json.dumps(material, separators=(",", ":")).encode()).hexdigest()

    def pin_epoch(self) -> str:
        return self._pin_epoch(self._all())

    def verify_pin(self, pid: str, pin: str) -> tuple[bool, str | None, str]:
        """Use one snapshot for authorization and revision; only actual matched PINs can enroll offline."""
        profiles = self._all()
        epoch = self._pin_epoch(profiles)
        target = next((p for p in profiles if p["id"] == pid), None)
        if target is None:
            return False, None, epoch
        adults = [p for p in profiles if p.get("kind") == "adult" and p.get("pin")]
        def matches(profile):
            entry = profile.get("pin")
            return bool(entry and isinstance(pin, str) and pin.isdigit() and 4 <= len(pin) <= 8
                        and hmac.compare_digest(_hash_pin(pin, entry["salt"]), entry["hash"]))
        if any(matches(p) for p in adults):
            return True, "parent", epoch
        if matches(target):
            return True, "own", epoch
        # First setup has no parent PIN. Never accept arbitrary digits for a protected child profile.
        return not adults and not target.get("pin"), None, epoch

    def check_pin(self, pid: str, pin: str) -> bool:
        return self.verify_pin(pid, pin)[0]

    def upsert(self, raw: Any) -> dict[str, Any]:
        if not isinstance(raw, dict):
            raise ValueError("profile must be an object")
        with self.lock:
            data = self.file.load({"profiles": []})
            pid = str(raw.get("id") or "").strip().lower()
            existing = next((p for p in data["profiles"] if p["id"] == pid), None) if pid else None
            if existing is None:
                pid = pid or re.sub(r"[^a-z0-9-]", "", str(raw.get("name", "")).lower().replace(" ", "-"))[:24] \
                    or "p" + secrets.token_hex(3)
                if not _ID.match(pid) or any(p["id"] == pid for p in data["profiles"]):
                    pid = (pid[:24] if _ID.match(pid[:24] or "x") else "p") + "-" + secrets.token_hex(2)
                existing = {"id": pid, "pin": None, "kids": None}
                data["profiles"].append(existing)
            name = str(raw.get("name") or existing.get("name") or "").strip()[:40]
            if not name:
                raise ValueError("a name is required")
            kind = raw.get("kind", existing.get("kind", "adult"))
            if kind not in ("adult", "kid") or (pid == HOME and kind != "adult"):
                raise ValueError("kind must be adult or kid (Home stays adult)")
            existing.update(
                name=name, kind=kind,
                color=raw.get("color") if raw.get("color") in COLORS else existing.get("color", COLORS[len(data["profiles"]) % len(COLORS)]),
                languages=[x for x in (raw.get("languages") or existing.get("languages") or []) if x in LANGS][:4],
                avatar=_clean_avatar(raw.get("avatar")) if "avatar" in raw else existing.get("avatar"),
                kids=_clean_kids(raw.get("kids") if "kids" in raw else existing.get("kids")) if kind == "kid" else None,
            )
            if "pin" in raw:
                pin = raw.get("pin")
                if pin in (None, ""):
                    existing["pin"] = None
                elif isinstance(pin, str) and pin.isdigit() and 4 <= len(pin) <= 8:
                    salt = secrets.token_hex(16)
                    existing["pin"] = {"salt": salt, "hash": _hash_pin(pin, salt)}
                else:
                    raise ValueError("PIN must be 4 to 8 digits")
            self.file.save(data)
            return self.public(existing)

    def delete(self, pid: str) -> bool:
        if pid == HOME:
            raise ValueError("the Home profile cannot be deleted")
        with self.lock:
            data = self.file.load({"profiles": []})
            before = len(data["profiles"])
            data["profiles"] = [p for p in data["profiles"] if p["id"] != pid]
            self.file.save(data)
            return len(data["profiles"]) < before


class ProfileContext:
    """Everything one profile owns on the server."""

    def __init__(self, pid: str, base: str, make_feeds: Callable[[str, Callable], FeedService]):
        self.id = pid
        self.dir = base if pid == HOME else os.path.join(base, "profiles", pid)
        os.makedirs(self.dir, exist_ok=True)
        self.store = SyncStore(os.path.join(self.dir, "sync.json"))
        self.feeds = make_feeds(self.dir, self.store.load)
        self.search_history = SearchHistory(os.path.join(self.dir, "search-history.sqlite"))
        self.hints = Suggestions(self.search_history)


class Household:
    def __init__(self, data_dir: str, make_feeds: Callable[[str, Callable], FeedService]):
        self.data_dir = data_dir
        self.registry = ProfileRegistry(os.path.join(data_dir, "profiles.json"))
        self.make_feeds = make_feeds
        self.contexts: dict[str, ProfileContext] = {}
        self.lock = threading.Lock()

    def context(self, pid: str | None) -> tuple[dict[str, Any], ProfileContext]:
        pid = (pid or HOME).strip().lower()
        profile = self.registry.get(pid)
        if profile is None:
            raise KeyError(pid)
        with self.lock:
            ctx = self.contexts.get(pid)
            if ctx is None:
                ctx = self.contexts[pid] = ProfileContext(pid, self.data_dir, self.make_feeds)
        if profile.get("kind") == "kid":
            self.sync_kid_feed_profile(profile, ctx)
        return profile, ctx

    @staticmethod
    def sync_kid_feed_profile(profile: dict[str, Any], ctx: ProfileContext) -> None:
        """A kid's feed is built from the kid's channels only (no interest searches)."""
        rules = profile.get("kids") or {}
        wanted = {"interests": [], "allowedChannels": kid_channels(profile), "languages": profile.get("languages", []),
                  "kidTopics": rules.get("topics", [])}
        current = ctx.feeds.profile_file.load(None) or {}
        if {k: current.get(k) for k in wanted} != wanted:
            ctx.feeds.profile_file.save({**wanted, "notInterested": current.get("notInterested", []),
                                         "blockedChannels": [], "updatedAt": int(time.time() * 1000)})
            ctx.feeds.request_rebuild()


# --------------------------------------------------------------------------- kids rules

def kid_picks(profile: dict[str, Any]) -> list[dict[str, Any]]:
    """BipPlay picks for a kid: catalog channels for the kid's age and languages, minus the ones
    a parent removed. Empty until a parent sets the age (or when picks are turned off)."""
    if profile.get("kind") != "kid":
        return []
    rules = profile.get("kids") or {}
    age = rules.get("age")
    if not isinstance(age, int) or rules.get("suggestions") is False:
        return []
    langs = set(profile.get("languages") or [])
    blocked = set(rules.get("blockedPicks") or [])
    return [{"url": c["url"], "name": c["name"], "topics": c["topics"], "pick": True}
            for c in kids_catalog()["channels"]
            if c["minAge"] <= age <= c["maxAge"] and (not langs or c["lang"] in langs) and c["url"] not in blocked]


def kid_channels(profile: dict[str, Any]) -> list[dict[str, Any]]:
    """Everything a kid may watch: channels a parent added, then BipPlay picks."""
    if profile.get("kind") != "kid":
        return []
    topics = {c["url"]: c["topics"] for c in kids_catalog()["channels"]}
    added = [{**c, "topics": topics.get(c["url"], [])} for c in (profile.get("kids") or {}).get("allowedChannels", [])]
    have = {c["url"].rstrip("/") for c in added}
    return added + [p for p in kid_picks(profile) if p["url"].rstrip("/") not in have]


def _on_list(channels: list[dict[str, Any]], uploader: str | None, uploader_url: str | None) -> bool:
    url = (uploader_url or "").rstrip("/")
    name = (uploader or "").strip().casefold()
    return any((url and c["url"].rstrip("/") == url) or (name and c["name"].strip().casefold() == name)
               for c in channels)


def allowed_channel(profile: dict[str, Any], uploader: str | None, uploader_url: str | None) -> bool:
    if profile.get("kind") != "kid":
        return True
    return _on_list(kid_channels(profile), uploader, uploader_url)


def filter_for_kid(profile: dict[str, Any], videos: list[dict[str, Any]]) -> list[dict[str, Any]]:
    if profile.get("kind") != "kid":
        return videos
    channels = kid_channels(profile)
    return [v for v in videos if _on_list(channels, v.get("uploader"), v.get("uploaderUrl"))]


def _clean_zone(name: Any) -> str | None:
    if not isinstance(name, str) or not name or len(name) > 64:
        return None
    try:
        ZoneInfo(name)
        return name
    except (ZoneInfoNotFoundError, ValueError):
        return None


def home_zone():
    """The home server's time zone (TZ, e.g. America/Los_Angeles), with summer time; never UTC by mistake."""
    name = _clean_zone(os.environ.get("TZ"))
    return ZoneInfo(name) if name else datetime.now().astimezone().tzinfo


def kid_zone(rules: dict[str, Any]):
    """Kids rules follow home time: the home server's zone (TZ), with summer time. A device's own
    zone can be wrong (owner, 2026-11-25: one Fire TV was on Denver time), and a fixed offset would
    be an hour off after a summer-time change. The zone a device sent is used only when the server
    has no TZ."""
    if _clean_zone(os.environ.get("TZ")):
        return home_zone()
    name = _clean_zone(rules.get("timeZone"))
    return ZoneInfo(name) if name else home_zone()


def minutes_watched_today(events: list[dict[str, Any]], tz, now: float | None = None) -> float:
    now = now or time.time()
    if isinstance(tz, int):          # older callers: a fixed offset in minutes
        tz = timezone(timedelta(minutes=tz))
    today = datetime.fromtimestamp(now, tz).date()
    seconds = sum(e.get("seconds", 0) for e in events
                  if e.get("type") == "watch" and datetime.fromtimestamp(e.get("ts", 0) / 1000, tz).date() == today)
    return seconds / 60.0


def kid_status(profile: dict[str, Any], events: list[dict[str, Any]], now: float | None = None) -> dict[str, Any]:
    """Time used/left today and whether playback is allowed right now (and why not)."""
    if profile.get("kind") != "kid":
        return {"kid": False, "allowed": True}
    rules = profile.get("kids") or {}
    now = now or time.time()
    zone = kid_zone(rules)
    used = minutes_watched_today(events, zone, now)
    limit = rules.get("dailyMinutes", 0)
    left = max(0.0, limit - used) if limit else None
    reason = None
    bed = rules.get("bedtime")
    if bed:
        local = datetime.fromtimestamp(now, zone).strftime("%H:%M")
        start, end = bed["from"], bed["to"]
        sleeping = (start <= local or local < end) if start > end else (start <= local < end)
        if sleeping:
            reason = f"Bedtime ({start} to {end}). See you tomorrow!"
    if reason is None and limit and used >= limit:
        reason = f"Today's {limit} minutes are used up. See you tomorrow!"
    return {"kid": True, "allowed": reason is None, "reason": reason, "minutesUsed": round(used, 1),
            "minutesLeft": None if left is None else round(left, 1), "dailyMinutes": limit, "bedtime": bed}
