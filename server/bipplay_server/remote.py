"""Phone <-> TV handoff and remote control, relayed by the home server.

TVs keep a long-poll open (POST /remote/poll): it registers the TV ("Living room TV"), reports
what it plays, and returns as soon as a command arrives (or after ~25 s, then the TV polls
again). Phones list the online TVs (GET /remote/devices) and send commands
(POST /remote/command): play a video at a position, pause / resume / seek, arrow keys + OK +
Back, or text for the TV's search box. Live state only, kept in memory.

Works over every path the apps already use (Tailscale or the home-Wi-Fi HTTPS proxy), so the
phone and the TV don't need to be on the same network.

Since 0.9.0 phones listen too while BipPlay is open (a TV can send its video to a phone), every
device reports its "Up next" queue, anyone can add to a TV's queue ("enqueue") or rename a TV,
the hub remembers what each profile last watched ("Continue here?"), and a command for a TV
whose app is closed asks the home server's TV helper to open BipPlay on it ("wake").
"""

from __future__ import annotations

import re
import threading
import time
from collections import deque
from typing import Any

ONLINE_S = 45          # a TV that hasn't polled for this long is shown as offline
POLL_WAIT_S = 25       # how long a poll waits for a command
MAX_QUEUE = 50
_ID = re.compile(r"^[A-Za-z0-9-]{8,64}$")
_URL = re.compile(r"^https://(www\.|m\.)?(youtube\.com|youtu\.be)/")
KEYS = ("up", "down", "left", "right", "ok", "back", "playpause")
TYPES = ("play", "pause", "resume", "seek", "seekBy", "next", "previous", "stop", "key", "text",
         "enqueue", "rename", "requestUpdate")
LAST_S = 3 * 3600      # "Continue here?" offers what was watched in the last 3 hours
WAKE_KEEP_S = 90       # commands for a TV being woken wait this long for it
UPDATE_REQUEST_TTL_S = 30  # do not deliver stale prompts
_IPV4 = re.compile(r"^(10|192\.168|172\.(1[6-9]|2[0-9]|3[01]))(\.\d{1,3}){2,3}$")


def _clean_state(raw: Any) -> dict[str, Any] | None:
    if not isinstance(raw, dict) or not isinstance(raw.get("url"), str) or not _URL.match(raw["url"]):
        return None
    num = lambda k: int(raw.get(k)) if isinstance(raw.get(k), (int, float)) and raw.get(k) >= 0 else 0  # noqa: E731
    return {"url": raw["url"][:300], "title": str(raw.get("title") or "")[:200],
            "uploader": str(raw.get("uploader") or "")[:120], "thumbnail": str(raw.get("thumbnail") or "")[:500] or None,
            "positionMs": num("positionMs"), "durationMs": num("durationMs"), "playing": bool(raw.get("playing")),
            # Up next on this device (videos queued, and who added them from a phone).
            "queue": [{"title": str(q.get("title") or "")[:200], "by": str(q.get("by") or "")[:60] or None}
                      for q in (raw.get("queue") or [])[:10] if isinstance(q, dict)]}


def clean_command(raw: Any) -> dict[str, Any]:
    if not isinstance(raw, dict) or raw.get("type") not in TYPES:
        raise ValueError(f"type must be one of {', '.join(TYPES)}")
    t = raw["type"]
    cmd: dict[str, Any] = {"type": t}
    if t in ("play", "enqueue"):
        state = _clean_state(raw)
        if state is None:
            raise ValueError(f"{t} needs a YouTube url")
        cmd.update({k: state[k] for k in ("url", "title", "uploader", "thumbnail", "positionMs")})
    elif t == "rename":
        name = raw.get("name")
        if not isinstance(name, str) or not 0 < len(name.strip()) <= 60:
            raise ValueError("rename needs a name of 1 to 60 characters")
        cmd["name"] = name.strip()
    elif t == "seek":
        if not isinstance(raw.get("positionMs"), int) or raw["positionMs"] < 0:
            raise ValueError("seek needs positionMs")
        cmd["positionMs"] = raw["positionMs"]
    elif t == "seekBy":
        if not isinstance(raw.get("deltaMs"), int) or abs(raw["deltaMs"]) > 3_600_000:
            raise ValueError("seekBy needs deltaMs")
        cmd["deltaMs"] = raw["deltaMs"]
    elif t == "key":
        if raw.get("key") not in KEYS:
            raise ValueError(f"key must be one of {', '.join(KEYS)}")
        cmd["key"] = raw["key"]
    elif t == "text":
        text = raw.get("text")
        if not isinstance(text, str) or not 0 < len(text) <= 200:
            raise ValueError("text needs 1 to 200 characters")
        cmd["text"] = text
    return cmd


class RemoteHub:
    def __init__(self):
        self.lock = threading.Condition()
        self.devices: dict[str, dict[str, Any]] = {}
        self.queues: dict[str, deque] = {}
        self.last: dict[str, dict[str, Any]] = {}     # profile -> last video watched, any device
        self.wake: dict[str, float] = {}              # TV home address -> asked at

    def _register(self, device: str, name: str, kind: str, profile: str, state: Any, ip: str | None = None,
                  supports_update: bool = False) -> None:
        d = self.devices.setdefault(device, {"id": device})
        now_playing = _clean_state(state)
        d.update(name=name[:60] or "TV", kind=kind if kind in ("tv", "phone") else "tv", profile=profile,
                 lastSeen=time.time(), nowPlaying=now_playing,
                 supportsUpdate=kind == "tv" and supports_update is True)
        if ip and _IPV4.match(ip):
            d["ip"] = ip
        self.queues.setdefault(device, deque(maxlen=MAX_QUEUE))
        if now_playing and now_playing["positionMs"] > 5_000:
            self.last[profile] = {**{k: v for k, v in now_playing.items() if k != "queue"},
                                  "device": device, "deviceName": d["name"], "kind": d["kind"], "at": time.time()}

    def poll(self, device: str, name: str, kind: str, profile: str, state: Any,
             wait_s: float = POLL_WAIT_S, ip: str | None = None,
             supports_update: bool = False) -> list[dict[str, Any]]:
        """Called by a TV (or a phone with BipPlay open): registers it, stores its state, waits
        for commands."""
        if not _ID.match(device or ""):
            raise ValueError("invalid device id")
        deadline = time.time() + wait_s
        with self.lock:
            self._register(device, name, kind, profile, state, ip, supports_update)
            # Commands kept for a TV that was being woken: drop them if it took too long.
            now = time.time()
            q = self.queues[device]
            while q and now - q[0].get("at", now * 1000) / 1000 > WAKE_KEEP_S and q[0].get("waking"):
                q.popleft()
            while not self.queues[device] and time.time() < deadline:
                self.lock.wait(timeout=max(0.0, deadline - time.time()))
                self.devices[device]["lastSeen"] = time.time()
            now_ms = int(time.time() * 1000)
            commands = [c for c in self.queues[device] if c.get("type") != "requestUpdate"
                        or (self.devices[device].get("supportsUpdate")
                            and 0 <= now_ms - c.get("at", 0) <= UPDATE_REQUEST_TTL_S * 1000)]
            self.queues[device].clear()
            return commands

    def send(self, target: str, command: dict[str, Any], sender: str = "") -> str | None:
        """"sent", "waking" (the TV's app is closed: the TV helper opens it, the command waits for
        it), or None (unknown device, or a phone that isn't listening)."""
        with self.lock:
            d = self.devices.get(target)
            if d is None:
                return None
            # An update invitation never wakes a sleeping TV or crosses to a phone.
            # Strip all caller-supplied payloads (including URLs) before queuing.
            if command.get("type") == "requestUpdate":
                if d.get("kind") != "tv" or not d.get("supportsUpdate") or not self.online(d):
                    return None
                if any(c.get("type") == "requestUpdate" for c in self.queues[target]):
                    return "sent"
                command = {"type": "requestUpdate"}
            entry = {**command, "from": sender[:60], "at": int(time.time() * 1000)}
            if self.online(d):
                self.queues[target].append(entry)
                self.lock.notify_all()
                return "sent"
            if d.get("kind") == "tv" and d.get("ip"):
                self.queues[target].append({**entry, "waking": True})
                self.wake[d["ip"]] = time.time()
                self.lock.notify_all()
                return "waking"
            return None

    def last_for(self, profile: str, exclude_device: str = "") -> dict[str, Any] | None:
        """What this profile watched last on another device (in the last 3 hours)."""
        with self.lock:
            last = self.last.get(profile)
            if not last or last["device"] == exclude_device or time.time() - last["at"] > LAST_S:
                return None
            return dict(last)

    def wake_wait(self, wait_s: float = POLL_WAIT_S) -> list[str]:
        """The TV helper (on the server, next to adb) waits here for TVs to open BipPlay on."""
        deadline = time.time() + wait_s
        with self.lock:
            while not self.wake and time.time() < deadline:
                self.lock.wait(timeout=max(0.0, deadline - time.time()))
            ips = list(self.wake)
            self.wake.clear()
            return ips

    @staticmethod
    def online(d: dict[str, Any]) -> bool:
        return time.time() - d.get("lastSeen", 0) < ONLINE_S

    def list(self, kind: str | None = None) -> list[dict[str, Any]]:
        with self.lock:
            out = [{k: d[k] for k in ("id", "name", "kind", "profile", "nowPlaying")}
                   | {"online": self.online(d), "canWake": d.get("kind") == "tv" and bool(d.get("ip")),
                      "supportsUpdate": d.get("supportsUpdate", False) and self.online(d)}
                   for d in self.devices.values() if kind is None or d.get("kind") == kind]
        # Online devices, plus TVs whose app is closed but that the helper can open.
        return sorted([d for d in out if d["online"] or d["canWake"]],
                      key=lambda d: (not d["online"], d["name"].casefold()))
