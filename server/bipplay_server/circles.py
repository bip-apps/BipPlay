"""Circles: who can see what you share, and what they get (owner, 2026-12-01; public apps only).

One code base with a switch: circles are ON in the public export and OFF in the family's own build and
server (``BIPPLAY_CIRCLES`` unset or 0: no ``/circles``, ``/friend`` or ``/s/`` routes, no friend role, no
tables; the family works exactly as before). Three circles, each with built-in rules the SERVER applies
(the app never decides what leaves). The same concepts and words as the photo app's circles (BipPic).

Videos here are mostly public online videos, so what is private is the people: profiles, watch history,
kids' rules and who shares. What each circle gets:

    |                      | Family            | Friends                         | Others (a link)                 |
    | profiles, names      | yes               | the sharer's first name only    | nothing about the family        |
    | watch history, likes | synced            | no                              | no                              |
    | send to TV, remote   | yes               | no                              | no                              |
    | kids' rules and info | yes               | no                              | no                              |
    | what they see        | everything        | playlists shared with friends   | ONE playlist: titles and links  |
    | the server's copies  | yes               | the owner's choice (off)        | never                           |
    | likes                | yes               | yes (optional)                  | no                              |
    | expiry               | never             | until stopped                   | always: 1, 7 or 30 days         |
    | extras               |                   |                                 | optional view limit             |
    | kids                 | normal            | can't share ("Ask a parent")    | can't share ("Ask a parent")    |

This is the ONE place those rules live: :func:`resolve` turns a circle plus a share's own choices into
the :class:`Policy` of that share and refuses any choice looser than its circle allows (a share may be
stricter than its circle, never looser). friends.py and share_gateway.py only serve what a policy allows.
"""
from __future__ import annotations

import ipaddress
import re
import os
import sqlite3
import threading
import time
import urllib.parse
from contextlib import contextmanager
from dataclasses import asdict, dataclass, fields, replace
from typing import Optional

# Circles are for the public apps: a server has them on unless its .env says BIPPLAY_CIRCLES=0. (The
# private source repository keeps this default off; its public export turns it on.)
CIRCLES_DEFAULT = True

FAMILY, FRIENDS, OTHERS = "family", "friends", "others"
NAME_LEVELS = ("none", "sharer_first", "all")    # strictest first
ASK_A_PARENT = "Ask a parent: kids can't share outside the family."
NOT_REACHABLE_IP = "Outside links need your server on the internet with its own domain. Yours is Home Wi-Fi only."
NOT_REACHABLE_TS = "Outside links need your server on the internet with its own domain. Yours is only reachable through Tailscale."
NOT_REACHABLE_LOCAL = "Outside links need your server on the internet with its own domain. Yours is only on your home network."
FRIENDS_AWAY = "Friends reach your server from their own phones: it needs its own domain on the internet."


def circles_enabled(env=None) -> bool:
    """BIPPLAY_CIRCLES=1/0 in the server's .env; unset: this build's default."""
    raw = ((env if env is not None else os.environ).get("BIPPLAY_CIRCLES") or "").strip().lower()
    if not raw:
        return CIRCLES_DEFAULT
    return raw in ("1", "true", "yes", "on")


class PolicyError(ValueError):
    """A share asked for something its circle doesn't allow. [kid]: refused because a kid asked."""

    def __init__(self, message: str, kid: bool = False):
        super().__init__(message)
        self.kid = kid


@dataclass(frozen=True)
class Policy:
    circle: str
    names: str                     # all | sharer_first | none: which family names they see
    profiles: bool                 # family profiles (who is who, avatars)
    history: bool                  # watch history, likes, resume positions
    tv: bool                       # send to TV, remote
    kids_info: bool                # kids' rules, ages, time limits
    offline: bool                  # the server's downloaded copies (instant play)
    likes: bool                    # they may like what is shared
    expiry_days: Optional[int]     # None: until stopped
    view_limit: Optional[int]      # the link stops after this many opens; None: no limit

    def as_dict(self) -> dict:
        return asdict(self)


@dataclass(frozen=True)
class Circle:
    name: str
    label: str
    summary: str                    # what it allows, in plain words (the app's "Who can see this?")
    default: Policy                 # what a share gets when it asks for nothing special
    loosest: Policy                 # the loosest a share in this circle may ever be
    expiry_choices: tuple           # the expiries a share may pick; () = never, no choice
    extras: bool                    # optional view limit
    kids_can_share: bool
    by_link: bool                   # served by the link gateway (/s/<token>)


def _p(circle, names, profiles, history, tv, kids_info, offline, likes, expiry_days, view_limit=None):
    return Policy(circle, names, profiles, history, tv, kids_info, offline, likes, expiry_days, view_limit)


_FAMILY = _p(FAMILY, "all", True, True, True, True, True, True, None)
_FRIENDS = _p(FRIENDS, "sharer_first", False, False, False, False, False, True, None)
_OTHERS = _p(OTHERS, "none", False, False, False, False, False, False, 7)

CIRCLES: dict[str, Circle] = {
    FAMILY: Circle(FAMILY, "Family", "Everyone in your family: profiles, history on every device, send to the TV, "
                                     "kids' rules. As today.",
                   _FAMILY, _FAMILY, (), False, True, False),
    FRIENDS: Circle(FRIENDS, "Friends", "Friends you invited see the playlists you share with them, and only your first "
                                        "name. No profiles, history or kids' details. Kids can't share here.",
                    _FRIENDS, replace(_FRIENDS, offline=True), (), False, False, False),
    OTHERS: Circle(OTHERS, "Others", "A link to one playlist: titles and links to the videos, nothing about your family. "
                                     "It expires. Kids can't share here.",
                   _OTHERS, replace(_OTHERS, expiry_days=30), (1, 7, 30), True, False, True),
}

OVERRIDABLE = {f.name for f in fields(Policy)} - {"circle"}


def looser(field: str, value, limit) -> bool:
    """Is [value] looser (shows more, lasts longer) than [limit] for this field?"""
    if field == "expiry_days":                        # None = never expires
        return limit is not None and (value is None or value > limit)
    if field == "names":
        return NAME_LEVELS.index(value) > NAME_LEVELS.index(limit)
    if field == "view_limit":                         # a view limit only ever makes a share stricter
        return False
    return bool(value) and not bool(limit)            # profiles, history, tv, kids_info, offline, likes


def stricter_or_equal(a: Policy, b: Policy) -> bool:
    """True when [a] shows nothing [b] wouldn't (each field as strict or stricter)."""
    return not any(looser(f, getattr(a, f), getattr(b, f)) for f in OVERRIDABLE)


def _check_type(field: str, value) -> None:
    if field in ("profiles", "history", "tv", "kids_info", "offline", "likes"):
        if not isinstance(value, bool):
            raise PolicyError(f"{field}: true or false")
    elif field == "names":
        if value not in NAME_LEVELS:
            raise PolicyError("names: all, sharer_first or none")
    elif field == "expiry_days":
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or value < 1):
            raise PolicyError("expiry_days: a number of days")
    elif field == "view_limit":
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 1000):
            raise PolicyError("view_limit: 1 to 1000")


def resolve(circle: str, overrides: Optional[dict] = None, kid: bool = False) -> Policy:
    """The policy of one share: its circle's defaults, with the share's own choices (only stricter ones)."""
    c = CIRCLES.get(circle)
    if c is None:
        raise PolicyError("No such circle")
    if kid and not c.kids_can_share:
        raise PolicyError(ASK_A_PARENT, kid=True)
    overrides = {k: v for k, v in dict(overrides or {}).items() if not (k == "view_limit" and v is None)}
    unknown = set(overrides) - OVERRIDABLE
    if unknown:
        raise PolicyError(f"Unknown setting: {', '.join(sorted(unknown))}")
    for f, v in overrides.items():
        _check_type(f, v)
        if f == "view_limit" and not c.extras:
            raise PolicyError(f"{c.label}: no view limit here")
        if f == "expiry_days" and v != c.default.expiry_days and v not in c.expiry_choices:
            choices = ", ".join(f"{d} day" + ("s" if d > 1 else "") for d in c.expiry_choices)
            raise PolicyError(f"{c.label}: the link can last {choices}" if choices else f"{c.label}: until you stop it")
        if looser(f, v, getattr(c.loosest, f)):
            raise PolicyError(f"{c.label}: {f} can't be looser than the circle allows")
    return replace(c.default, **overrides)


def describe() -> list[dict]:
    """The circles for the app's "Who can see this?" sheet (the server's own words and limits)."""
    return [{"name": c.name, "label": c.label, "summary": c.summary, "by_link": c.by_link,
             "kids_can_share": c.kids_can_share, "extras": c.extras,
             "expiry_choices": list(c.expiry_choices), "default": c.default.as_dict()} for c in CIRCLES.values()]


def first_name(name: str) -> str:
    return (name or "").strip().split(" ")[0][:40] or "Someone"


def internet_reachable(public_url: str) -> tuple[bool, Optional[str]]:
    """(True, None) for a server reachable from the internet by its own domain; else (False, why, in one line).
    An IP address is "Home Wi-Fi only" (a 100.64/10 one is Tailscale), *.ts.net is Tailscale only."""
    url = (public_url or "").strip()
    host = (urllib.parse.urlsplit(url if "://" in url else "https://" + url).hostname or "").lower()
    try:
        ip = ipaddress.ip_address(host)
        return False, NOT_REACHABLE_TS if ip in ipaddress.ip_network("100.64.0.0/10") else NOT_REACHABLE_IP
    except ValueError:
        pass
    if host.endswith(".ts.net"):
        return False, NOT_REACHABLE_TS
    if not host or "." not in host or host == "localhost" or host.endswith(
            (".local", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".localdomain", ".invalid", ".test")):
        return False, NOT_REACHABLE_LOCAL
    return True, None


def now() -> int:
    return int(time.time())


class Store:
    """The circles' own small database (<data>/circles.db), made only when circles are on."""

    def __init__(self, path: str):
        os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
        self.conn = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA foreign_keys=ON")
        self.lock = threading.RLock()

    def script(self, sql: str) -> None:
        with self.lock:
            self.conn.executescript(sql)

    @contextmanager
    def tx(self):
        with self.lock:
            self.conn.execute("BEGIN IMMEDIATE")
            try:
                yield self.conn
            except BaseException:
                self.conn.execute("ROLLBACK")
                raise
            self.conn.execute("COMMIT")

    def all(self, sql: str, args: tuple = ()) -> list[sqlite3.Row]:
        with self.lock:
            return self.conn.execute(sql, args).fetchall()

    def one(self, sql: str, args: tuple = ()) -> Optional[sqlite3.Row]:
        with self.lock:
            return self.conn.execute(sql, args).fetchone()


# ---------- what a shared playlist may hold: public videos only (titles, links, durations) ----------

MAX_ITEMS = 500
TITLE_MAX = 100
_VIDEO_ID = re.compile(r"^[A-Za-z0-9_-]{11}$")
_YT_HOSTS = ("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")


def video_id(url: str) -> Optional[str]:
    """The id of a public YouTube video page (watch?v=, youtu.be/, /shorts/, /live/), else None."""
    try:
        u = urllib.parse.urlsplit((url or "").strip())
    except ValueError:
        return None
    if u.scheme != "https":
        return None
    host = (u.hostname or "").lower()
    vid = None
    if host == "youtu.be":
        vid = u.path.strip("/").split("/")[0]
    elif host in _YT_HOSTS:
        if u.path == "/watch":
            vid = (urllib.parse.parse_qs(u.query).get("v") or [""])[0]
        elif u.path.startswith(("/shorts/", "/live/")):
            vid = u.path.split("/")[2] if len(u.path.split("/")) > 2 else None
    return vid if vid and _VIDEO_ID.match(vid) else None


def clean_text(text, limit: int = TITLE_MAX) -> str:
    return re.sub(r"[\x00-\x1f\x7f]", "", str(text or "")).strip()[:limit]


def clean_items(raw) -> list[dict]:
    """The videos of a shared playlist, as the server keeps and hands them over: the public video page
    (normalised), its title and its duration. Nothing else the app may have sent is kept."""
    if not isinstance(raw, list) or not raw:
        raise PolicyError("Add at least one video.")
    if len(raw) > MAX_ITEMS:
        raise PolicyError(f"At most {MAX_ITEMS} videos.")
    out, seen = [], set()
    for x in raw:
        if not isinstance(x, dict):
            raise PolicyError("Not a video.")
        vid = video_id(x.get("url"))
        if vid is None:
            raise PolicyError("Only public video pages can be shared.")
        if vid in seen:
            continue
        seen.add(vid)
        d = x.get("durationSec")
        out.append({"url": f"https://www.youtube.com/watch?v={vid}", "title": clean_text(x.get("title")) or "Video",
                     "durationSec": d if isinstance(d, int) and not isinstance(d, bool) and 0 <= d < 100 * 3600 else 0})
    return out
