"""Engine health autopilot and Prometheus metrics.

Every phone and TV reports how its engines did (NewPipe, BipPlay, home server): each stream
lookup (ok / failed + time) and each played video (stalls). The server also checks itself every
30 minutes with a real yt-dlp extraction and updates yt-dlp at once when that breaks.

From that, GET /engine-health gives the whole household one picture: per engine a recency
weighted success score, a status (ok / degraded / down / unknown) and the order to try them in.
A device that hasn't failed yet already skips an engine that broke on the TV ten minutes ago.

Only engine names, outcomes, timings and an error *category* are kept (no video URLs, no
error text), in memory plus a small JSON file.
"""

from __future__ import annotations

import json
import math
import os
import re
import threading
import time
from collections import deque
from typing import Any

ENGINES = ("NEWPIPE", "BIPPLAY", "SERVER")
DEFAULT_ORDER = list(ENGINES)
WINDOW_S = 24 * 3600          # what the dashboard shows
HALF_LIFE_S = 2 * 3600        # an outcome 2 h old counts half
MAX_EVENTS = 4000
MAX_SESSIONS = 1000
MIN_WEIGHT = 1.5              # below this much (decayed) evidence the status is "unknown"
OK_SCORE, DOWN_SCORE = 0.75, 0.4
SAVE_EVERY_S = 60

# Error text -> category; the text itself is never stored.
_CATEGORIES = [
    ("bot", re.compile(r"not a bot|sign in to confirm|captcha|429|too many requests|reCAPTCHA", re.I)),
    ("network", re.compile(r"timeout|timed out|unable to resolve|unknownhost|connect|network|socket|"
                           r"unreachable|reset|ssl|handshake|eof", re.I)),
    ("forbidden", re.compile(r"403|forbidden", re.I)),
    ("age", re.compile(r"age[- ]restrict|age limit|confirm your age|inappropriate", re.I)),
    ("unavailable", re.compile(r"video unavailable|private video|has been removed|not available in your country|"
                               r"copyright|members-only|premieres in", re.I)),
    ("format", re.compile(r"no playable|format|signature|cipher|nsig|decrypt|throttl|parse|extract", re.I)),
    ("playback", re.compile(r"^playback", re.I)),
]


def categorize(error: Any) -> str:
    text = str(error or "")
    for name, pattern in _CATEGORIES:
        if pattern.search(text):
            return name
    return "other" if text else ""


def _num(v: Any, lo: float = 0, hi: float = 10 ** 9) -> float | None:
    if isinstance(v, bool) or not isinstance(v, (int, float)) or not math.isfinite(v):
        return None
    return min(max(float(v), lo), hi)


class EngineHealth:
    def __init__(self, path: str | None = None, clock=time.time):
        self.path = path
        self.clock = clock
        self.lock = threading.Lock()
        self.events: deque[dict[str, Any]] = deque(maxlen=MAX_EVENTS)
        self.sessions: deque[dict[str, Any]] = deque(maxlen=MAX_SESSIONS)
        self.probe: dict[str, Any] = {"ok": None, "at": 0, "seconds": None, "category": "", "failStreak": 0}
        self._saved_at = 0.0
        self._load()

    # ------------------------------------------------------------------ input

    def report(self, items: Any, device: str = "phone") -> int:
        """Outcomes from a phone / TV. Returns how many were accepted."""
        if not isinstance(items, list):
            raise ValueError("events must be a list")
        now = self.clock()
        device = device if device in ("phone", "tv") else "phone"
        accepted = 0
        with self.lock:
            for raw in items[:500]:
                if not isinstance(raw, dict) or raw.get("engine") not in ENGINES:
                    continue
                at = _num(raw.get("at"), 0, 10 ** 13)
                at = min(now, at / 1000) if at else now
                if now - at > WINDOW_S:
                    continue
                if raw.get("stage") == "session":
                    played = _num(raw.get("playedMs"), 0, 24 * 3600_000)
                    if not played:
                        continue
                    self.sessions.append({
                        "engine": raw["engine"], "at": at, "device": device, "playedMs": played,
                        "rebuffers": _num(raw.get("rebuffers"), 0, 10_000) or 0,
                        "rebufferMs": _num(raw.get("rebufferMs"), 0, 24 * 3600_000) or 0,
                        "firstFrameMs": _num(raw.get("firstFrameMs"), 0, 600_000),
                    })
                else:
                    ok = raw.get("ok") is True
                    category = "" if ok else categorize(raw.get("error"))
                    if category in ("unavailable", "age"):
                        continue  # the video, not the engine
                    if (raw["engine"] == "SERVER" and category in ("network", "forbidden")
                            and raw.get("stage") != "playback"):
                        continue  # couldn't reach this server / kid rules: not a yt-dlp problem
                    self.events.append({
                        "engine": raw["engine"], "ok": ok, "at": at, "device": device,
                        "ms": _num(raw.get("ms"), 0, 600_000) or 0, "category": category,
                        "stage": "playback" if raw.get("stage") == "playback" else "resolve",
                    })
                accepted += 1
        self._maybe_save()
        return accepted

    def record_probe(self, ok: bool, seconds: float, error: Any = None) -> None:
        """The server's own yt-dlp check (also counts as a home-server outcome)."""
        with self.lock:
            p = self.probe
            p.update(ok=ok, at=self.clock(), seconds=round(seconds, 2), category="" if ok else categorize(error))
            p["failStreak"] = 0 if ok else p["failStreak"] + 1
            self.events.append({"engine": "SERVER", "ok": ok, "at": self.clock(), "device": "probe",
                                "ms": seconds * 1000, "category": p["category"], "stage": "resolve"})
        self._maybe_save(force=True)

    # ------------------------------------------------------------------ output

    def _engine_summary(self, engine: str, now: float) -> dict[str, Any]:
        evs = [e for e in self.events if e["engine"] == engine and now - e["at"] <= WINDOW_S]
        weight = good = 0.0
        for e in evs:
            w = 0.5 ** ((now - e["at"]) / HALF_LIFE_S)
            weight += w
            good += w if e["ok"] else 0.0
        # A light prior (one half-success) keeps one lucky / unlucky try from deciding.
        score = (good + 0.5) / (weight + 1.0)
        if weight < MIN_WEIGHT:
            status = "unknown"
        elif score >= OK_SCORE:
            status = "ok"
        elif score >= DOWN_SCORE:
            status = "degraded"
        else:
            status = "down"
        ok_ms = sorted(e["ms"] for e in evs if e["ok"] and e["ms"] > 0 and e["stage"] == "resolve")
        failures: dict[str, int] = {}
        for e in evs:
            if not e["ok"]:
                failures[e["category"] or "other"] = failures.get(e["category"] or "other", 0) + 1
        sessions = [s for s in self.sessions if s["engine"] == engine and now - s["at"] <= WINDOW_S]
        played = sum(s["playedMs"] for s in sessions)
        first = sorted(s["firstFrameMs"] for s in sessions if s["firstFrameMs"])
        last = max(evs, key=lambda e: e["at"], default=None)
        return {
            "score": round(score, 3), "status": status, "evidence": round(weight, 2),
            "ok": sum(1 for e in evs if e["ok"]), "failed": sum(1 for e in evs if not e["ok"]),
            "medianMs": int(ok_ms[len(ok_ms) // 2]) if ok_ms else None,
            "failures": failures,
            "lastOk": last["ok"] if last else None, "lastAt": int(last["at"] * 1000) if last else None,
            "videos": len(sessions),
            "rebuffersPerHour": round(sum(s["rebuffers"] for s in sessions) * 3_600_000 / played, 2) if played else None,
            "rebufferMsPerMin": round(sum(s["rebufferMs"] for s in sessions) * 60_000 / played) if played else None,
            "medianFirstFrameMs": int(first[len(first) // 2]) if first else None,
        }

    def summary(self) -> dict[str, Any]:
        now = self.clock()
        with self.lock:
            engines = {e: self._engine_summary(e, now) for e in ENGINES}
            probe = dict(self.probe)
        rank = {"ok": 0, "unknown": 1, "degraded": 2, "down": 3}
        order = sorted(ENGINES, key=lambda e: (rank[engines[e]["status"]],
                                               -round(engines[e]["score"], 1),
                                               engines[e]["medianMs"] or 10 ** 9,
                                               DEFAULT_ORDER.index(e)))
        return {"generatedAt": int(now * 1000), "engines": engines, "order": order,
                "avoid": [e for e in ENGINES if engines[e]["status"] == "down"],
                "probe": {**probe, "at": int(probe["at"] * 1000) if probe["at"] else None}}

    # ------------------------------------------------------------------ storage

    def _maybe_save(self, force: bool = False) -> None:
        if not self.path or (not force and self.clock() - self._saved_at < SAVE_EVERY_S):
            return
        with self.lock:
            data = {"events": list(self.events), "sessions": list(self.sessions), "probe": self.probe}
            self._saved_at = self.clock()
        tmp = self.path + ".tmp"
        try:
            with open(tmp, "w", encoding="utf-8") as f:
                json.dump(data, f)
            os.replace(tmp, self.path)
        except OSError:
            pass

    def _load(self) -> None:
        if not self.path or not os.path.exists(self.path):
            return
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            now = self.clock()
            self.events.extend(e for e in data.get("events", []) if now - e.get("at", 0) <= WINDOW_S)
            self.sessions.extend(s for s in data.get("sessions", []) if now - s.get("at", 0) <= WINDOW_S)
            self.probe.update(data.get("probe") or {})
        except (OSError, ValueError, TypeError, AttributeError):
            pass


# ---------------------------------------------------------------------- Prometheus text format

def _esc(v: Any) -> str:
    return str(v).replace("\\", "\\\\").replace('"', '\\"').replace("\n", " ")


class Metrics:
    """Tiny Prometheus exposition: request counters + gauges computed at scrape time."""

    def __init__(self):
        self.lock = threading.Lock()
        self.requests: dict[tuple[str, str, str], int] = {}
        self.seconds: dict[str, list[float]] = {}  # route -> [sum, count]

    def observe(self, method: str, route: str, status: int, seconds: float) -> None:
        with self.lock:
            key = (method, route, str(status))
            self.requests[key] = self.requests.get(key, 0) + 1
            s = self.seconds.setdefault(route, [0.0, 0])
            s[0] += seconds
            s[1] += 1

    def render(self, health: dict[str, Any], gauges: list[tuple[str, str, dict[str, Any], float]]) -> str:
        out: list[str] = []
        typed: set[str] = set()

        def line(name: str, kind: str, help_: str, labels: dict[str, Any], value: Any) -> None:
            if value is None:
                return
            if name not in typed:
                typed.add(name)
                out.append(f"# HELP {name} {help_}")
                out.append(f"# TYPE {name} {kind}")
            lab = ",".join(f'{k}="{_esc(v)}"' for k, v in labels.items())
            out.append(f"{name}{{{lab}}} {float(value):g}" if lab else f"{name} {float(value):g}")

        status_num = {"unknown": -1, "down": 0, "degraded": 1, "ok": 2}
        for engine, e in health["engines"].items():
            lab = {"engine": engine}
            line("bipplay_engine_score", "gauge", "Recency-weighted success (0..1), all devices", lab, e["score"])
            line("bipplay_engine_status", "gauge", "-1 unknown, 0 down, 1 degraded, 2 ok", lab, status_num[e["status"]])
            line("bipplay_engine_lookups_24h", "gauge", "Stream lookups in the last 24 h", {**lab, "result": "ok"}, e["ok"])
            line("bipplay_engine_lookups_24h", "gauge", "Stream lookups in the last 24 h", {**lab, "result": "failed"}, e["failed"])
            for cat, n in e["failures"].items():
                line("bipplay_engine_failures_24h", "gauge", "Failures by category, last 24 h", {**lab, "category": cat}, n)
            line("bipplay_engine_lookup_median_ms", "gauge", "Median successful lookup time", lab, e["medianMs"])
            line("bipplay_engine_videos_24h", "gauge", "Videos played, last 24 h", lab, e["videos"])
            line("bipplay_engine_rebuffers_per_hour", "gauge", "Stalls per hour of playback", lab, e["rebuffersPerHour"])
            line("bipplay_engine_rebuffer_ms_per_min", "gauge", "Stall time per minute of playback", lab, e["rebufferMsPerMin"])
            line("bipplay_engine_first_frame_median_ms", "gauge", "Median time to first frame", lab, e["medianFirstFrameMs"])
        for i, engine in enumerate(health["order"]):
            line("bipplay_engine_rank", "gauge", "Order devices try engines in (1 = first)", {"engine": engine}, i + 1)
        p = health["probe"]
        if p.get("ok") is not None:
            line("bipplay_probe_ok", "gauge", "Last yt-dlp self-check succeeded", {}, 1 if p["ok"] else 0)
            line("bipplay_probe_seconds", "gauge", "Duration of the last self-check", {}, p.get("seconds"))
            line("bipplay_probe_fail_streak", "gauge", "Failed self-checks in a row", {}, p.get("failStreak", 0))
            if p.get("at"):
                line("bipplay_probe_age_seconds", "gauge", "Seconds since the last self-check", {},
                     max(0.0, time.time() - p["at"] / 1000))
        for name, help_, labels, value in gauges:
            line(name, "gauge", help_, labels, value)
        with self.lock:
            for (method, route, status), n in sorted(self.requests.items()):
                line("bipplay_http_requests_total", "counter", "HTTP requests",
                     {"method": method, "route": route, "status": status}, n)
            for route, (total, count) in sorted(self.seconds.items()):
                line("bipplay_http_request_seconds_sum", "counter", "Time spent per route", {"route": route}, round(total, 4))
                line("bipplay_http_request_seconds_count", "counter", "Requests per route", {"route": route}, count)
        return "\n".join(out) + "\n"


def resident_bytes() -> float | None:
    try:
        with open("/proc/self/statm") as f:
            return int(f.read().split()[1]) * os.sysconf("SC_PAGE_SIZE")
    except (OSError, ValueError, IndexError, AttributeError):
        return None
