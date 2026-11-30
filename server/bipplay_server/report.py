"""Weekly family report: who watched how much, which channels, what was new.

Built from data the server already has: each profile's watch events (seconds per video, sent by
the apps every minute of playback) and its synced history (titles, channels). Nothing new is
collected. Days are counted in the server's local time (TZ).
"""

from __future__ import annotations

import time
from collections import defaultdict
from datetime import date, datetime, timedelta
from typing import Any


def _day(ts_ms: int) -> date:
    return datetime.fromtimestamp(ts_ms / 1000).date()


def profile_report(profile: dict[str, Any], events: list[dict[str, Any]], history: dict[str, dict[str, Any]],
                   days: int = 7, now: float | None = None) -> dict[str, Any]:
    now = now or time.time()
    today = datetime.fromtimestamp(now).date()
    first = today - timedelta(days=days - 1)
    before_start = first - timedelta(days=28)  # "new channel" = not watched in the 4 weeks before

    per_day = defaultdict(float)
    per_video = defaultdict(float)
    earlier_channels: set[str] = set()
    for e in events:
        if e.get("type") != "watch":
            continue
        d = _day(int(e.get("ts") or 0))
        url = e.get("url") or ""
        sec = float(e.get("seconds") or 0)
        if first <= d <= today:
            per_day[d] += sec
            per_video[url] += sec
        elif before_start <= d < first:
            ch = (history.get(url) or {}).get("uploader")
            if ch:
                earlier_channels.add(ch.casefold())

    per_channel = defaultdict(float)
    for url, sec in per_video.items():
        ch = (history.get(url) or {}).get("uploader") or "Unknown channel"
        per_channel[ch] += sec

    def minutes(sec: float) -> int:
        return int(round(sec / 60))

    top_videos = sorted(per_video.items(), key=lambda kv: -kv[1])[:5]
    kids = profile.get("kids") or {}
    return {
        "id": profile.get("id"), "name": profile.get("name") or profile.get("id"),
        "kind": profile.get("kind", "adult"), "avatar": profile.get("avatar"),
        "totalMinutes": minutes(sum(per_day.values())),
        "days": [{"date": (first + timedelta(days=i)).isoformat(),
                  "minutes": minutes(per_day.get(first + timedelta(days=i), 0))} for i in range(days)],
        "dailyLimitMinutes": (kids.get("dailyMinutes") or None) if profile.get("kind") == "kid" else None,
        "videos": len(per_video),
        "topChannels": [{"name": ch, "minutes": minutes(sec)}
                        for ch, sec in sorted(per_channel.items(), key=lambda kv: -kv[1])[:5]],
        "topVideos": [{"url": url, "title": (history.get(url) or {}).get("title") or url,
                       "uploader": (history.get(url) or {}).get("uploader") or "", "minutes": minutes(sec)}
                      for url, sec in top_videos],
        "newChannels": sorted({ch for ch in per_channel if ch != "Unknown channel"
                               and ch.casefold() not in earlier_channels})[:10],
        "recentVideos": _recent(events, history, first) if profile.get("kind") == "kid" else [],
    }


def _recent(events: list[dict[str, Any]], history: dict[str, dict[str, Any]], first: date, n: int = 15) -> list[dict[str, Any]]:
    """A kid's latest videos in the period (newest first), for a parent's "Not OK for kids"."""
    seen, out = set(), []
    for e in sorted((e for e in events if e.get("type") == "watch"), key=lambda e: -int(e.get("ts") or 0)):
        url = e.get("url") or ""
        if not url or url in seen or _day(int(e.get("ts") or 0)) < first:
            continue
        seen.add(url)
        h = history.get(url) or {}
        out.append({"url": url, "title": h.get("title") or url, "uploader": h.get("uploader") or "",
                    "uploaderUrl": h.get("uploaderUrl")})
        if len(out) >= n:
            break
    return out


def household_report(entries: list[tuple[dict[str, Any], list[dict], dict[str, dict]]], days: int = 7,
                     now: float | None = None) -> dict[str, Any]:
    now = now or time.time()
    profiles = [profile_report(p, ev, hist, days, now) for p, ev, hist in entries]
    profiles.sort(key=lambda r: -r["totalMinutes"])
    today = datetime.fromtimestamp(now).date()
    return {
        "from": (today - timedelta(days=days - 1)).isoformat(), "to": today.isoformat(), "days": days,
        "totalMinutes": sum(r["totalMinutes"] for r in profiles),
        "profiles": profiles, "generatedAt": int(now * 1000),
    }


def minutes_today(events: list[dict[str, Any]], now: float | None = None) -> float:
    today = datetime.fromtimestamp(now or time.time()).date()
    return sum(float(e.get("seconds") or 0) for e in events
               if e.get("type") == "watch" and _day(int(e.get("ts") or 0)) == today) / 60.0
