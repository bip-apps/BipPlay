"""Search, channel/playlist listings and InnerTube client definitions, all powered by yt-dlp."""

from __future__ import annotations

from datetime import datetime, timezone
import re
import os
import sqlite3
from contextlib import closing
from urllib.error import HTTPError
from concurrent.futures import ThreadPoolExecutor, wait
import urllib.request
import logging
import threading
import time
from typing import Any
from urllib.parse import urlparse, urlencode

import yt_dlp

from .extract import BadRequest, validate_url

log = logging.getLogger("bipplay.catalog")

_FLAT = {
    "quiet": True,
    "no_warnings": True,
    "skip_download": True,
    "extract_flat": "in_playlist",
    "socket_timeout": 20,
    "cachedir": "/data/yt-dlp-cache",
}

CACHE_TTL_S = 10 * 60
CACHE_MAX = 300
_cache: dict[str, tuple[float, Any]] = {}
_lock = threading.Lock()


def _cached(key: str, compute):
    now = time.time()
    with _lock:
        hit = _cache.get(key)
        if hit and now - hit[0] < CACHE_TTL_S:
            return hit[1]
    value = compute()
    with _lock:
        _cache.pop(key, None)
        _cache[key] = (now, value)
        # Drop only the oldest entries; never flush every cached search/listing at once.
        while len(_cache) > CACHE_MAX:
            _cache.pop(next(iter(_cache)))
    return value


def _best_thumb(entry: dict[str, Any]) -> str | None:
    thumbs = [t for t in entry.get("thumbnails") or [] if t.get("url")]
    if not thumbs:
        return entry.get("thumbnail")
    thumbs.sort(key=lambda t: (t.get("height") or 0))
    return thumbs[-1]["url"]


def _upload_epoch(e):
    stamp = e.get("timestamp") or e.get("release_timestamp")
    if isinstance(stamp, (int, float)) and stamp > 0:
        return int(stamp * 1000)
    value = e.get("upload_date") or e.get("release_date")
    try:
        return int(datetime.strptime(value, "%Y%m%d").replace(tzinfo=timezone.utc).timestamp() * 1000) if value else None
    except (ValueError, TypeError):
        return None


def _entry(e: dict[str, Any]) -> dict[str, Any] | None:
    vid = e.get("id")
    url = e.get("url") or (f"https://www.youtube.com/watch?v={vid}" if vid else None)
    if not url:
        return None
    if not url.startswith("https://"):
        url = f"https://www.youtube.com/watch?v={vid}"
    kind = "channel" if e.get("ie_key") == "YoutubeTab" and "/channel/" in url else "video"
    if kind == "video" and "watch?v=" not in url and "/shorts/" not in url:
        return None  # skip nested playlists etc.
    return {
        "kind": kind,
        "url": url,
        "title": e.get("title") or "",
        "uploader": e.get("channel") or e.get("uploader") or "",
        "uploaderUrl": e.get("channel_url") or e.get("uploader_url"),
        "durationSec": int(e.get("duration") or 0),
        "views": int(e.get("view_count") or -1),
        "thumbnail": _best_thumb(e),
        "uploadedEpochMs": _upload_epoch(e),
        "uploadedText": e.get("upload_date") or e.get("release_date"),
    }


# --------------------------------------------------------------------------- upload dates
#
# Flat search/listing results usually carry no upload date. A date is looked up by loading the
# video's page once; the result is kept forever in SQLite (dates don't change) and in a small
# memory cache of its own, so it never evicts cached searches. Lookups come from the home
# internet connection, which is also the backup playback engine, so they are kept rare:
#   * only the first few undated results of a request (DATE_LOOKUPS_PER_REQUEST),
#   * at most DATE_DAILY_BUDGET page loads per day,
#   * a pause when YouTube rate-limits (429) or answers with a bot-check / consent page,
#     and after several pages in a row without a date (a quiet block).

DATE_LOOKUPS_PER_REQUEST = int(os.environ.get("BIPPLAY_DATE_LOOKUPS", "10"))
DATE_DAILY_BUDGET = int(os.environ.get("BIPPLAY_DATE_BUDGET", "300"))
DATE_PAUSE_S = 30 * 60
_BLOCK_MARKERS = ("confirm you", "not a bot", "consent.youtube.com", "/sorry/", "unusual traffic")

_date_pool = ThreadPoolExecutor(max_workers=2, thread_name_prefix="upload-date")
_date_lock = threading.Lock()
_date_mem: dict[str, int | None] = {}
_date_state = {"pause_until": 0.0, "misses": 0, "day": "", "used": 0}


def _dates_db() -> str:
    return os.path.join(os.environ.get("BIPPLAY_DATA", "/data"), "video-dates.sqlite")


def _db_dates(urls: list[str]) -> dict[str, int]:
    if not urls:
        return {}
    try:
        with closing(sqlite3.connect(_dates_db(), timeout=3)) as db:
            db.execute("CREATE TABLE IF NOT EXISTS dates (url TEXT PRIMARY KEY, stamp INTEGER NOT NULL)")
            out = {}
            for i in range(0, len(urls), 500):
                chunk = urls[i:i + 500]
                q = "SELECT url, stamp FROM dates WHERE url IN (%s)" % ",".join("?" * len(chunk))
                out.update(dict(db.execute(q, chunk).fetchall()))
            return out
    except sqlite3.Error:
        return {}


def _remember(url: str, stamp: int | None) -> None:
    with _date_lock:
        _date_mem.pop(url, None)
        _date_mem[url] = stamp
        while len(_date_mem) > 5000:
            _date_mem.pop(next(iter(_date_mem)))
    if stamp:
        try:
            with closing(sqlite3.connect(_dates_db(), timeout=3)) as db:
                db.execute("CREATE TABLE IF NOT EXISTS dates (url TEXT PRIMARY KEY, stamp INTEGER NOT NULL)")
                db.execute("INSERT OR REPLACE INTO dates VALUES (?, ?)", (url, stamp))
                db.execute("DELETE FROM dates WHERE rowid NOT IN (SELECT rowid FROM dates ORDER BY rowid DESC LIMIT 20000)")
                db.commit()
        except sqlite3.Error:
            pass


def _may_fetch_date() -> bool:
    """Daily budget + pause after blocks. Reserves one lookup when allowed."""
    now = time.time()
    with _date_lock:
        if now < _date_state["pause_until"]:
            return False
        day = time.strftime("%Y-%m-%d", time.gmtime(now))
        if _date_state["day"] != day:
            _date_state.update(day=day, used=0)
        if _date_state["used"] >= DATE_DAILY_BUDGET:
            return False
        _date_state["used"] += 1
        return True


def _pause_dates(reason: str) -> None:
    with _date_lock:
        _date_state["pause_until"] = time.time() + DATE_PAUSE_S
        _date_state["misses"] = 0
    log.warning("upload-date lookups paused for %d min: %s", DATE_PAUSE_S // 60, reason)


def date_lookup_status() -> dict[str, Any]:
    with _date_lock:
        return {"usedToday": _date_state["used"], "dailyBudget": DATE_DAILY_BUDGET,
                "pausedForS": max(0, int(_date_state["pause_until"] - time.time()))}


def _fetch_page(url: str) -> str:
    request = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0", "Accept-Language": "en-US,en;q=0.8"})
    with urllib.request.urlopen(request, timeout=6) as response:
        return response.read(2_500_000).decode("utf-8", "replace")


def _exact_upload_date(url: str, fetch_page=None) -> int | None:
    with _date_lock:
        if url in _date_mem:
            return _date_mem[url]
    known = _db_dates([url]).get(url)
    if known:
        _remember(url, known)
        return known
    if not _may_fetch_date():
        return None
    try:
        html = (fetch_page or _fetch_page)(validate_url(url))
    except HTTPError as error:
        if error.code == 429:
            _pause_dates("YouTube answered 429 (rate limited)")
        return None
    except Exception:
        return None
    match = re.search(r'"uploadDate"\s*:\s*"([^"]+)"', html)
    if not match:
        low = html[:200_000].lower()
        if any(m in low for m in _BLOCK_MARKERS):
            _pause_dates("YouTube showed a bot-check / consent page")
        else:
            with _date_lock:
                _date_state["misses"] += 1
                misses = _date_state["misses"]
            if misses >= 5:
                _pause_dates("5 pages in a row without a date")
        _remember(url, None)
        return None
    with _date_lock:
        _date_state["misses"] = 0
    try:
        date = datetime.fromisoformat(match.group(1).replace("Z", "+00:00"))
    except ValueError:
        return None
    if date.tzinfo is None:
        date = date.replace(tzinfo=timezone.utc)
    stamp = int(date.timestamp() * 1000)
    _remember(url, stamp)
    return stamp


def known_dates(urls: list[str]) -> dict[str, int]:
    """Dates already known (memory + SQLite). Never touches the network."""
    out: dict[str, int] = {}
    missing = []
    with _date_lock:
        for u in urls:
            if _date_mem.get(u):
                out[u] = _date_mem[u]
            else:
                missing.append(u)
    out.update(_db_dates(missing))
    return out


def _with_date(video: dict[str, Any], stamp: int) -> None:
    video["uploadedEpochMs"] = stamp
    video["uploadedText"] = datetime.fromtimestamp(stamp / 1000, timezone.utc).date().isoformat()


def enrich_dates(entries, limit: int | None = None, wait_s: float = 2.5, fetch_page=None):
    """Adds upload dates: known ones at once, then at most `limit` page lookups, waiting at most
    `wait_s` seconds (lookups still running finish in the background and are cached)."""
    limit = DATE_LOOKUPS_PER_REQUEST if limit is None else limit
    output = [dict(v) for v in entries]
    undated = [v for v in output if not v.get("uploadedEpochMs") and v.get("kind", "video") == "video" and v.get("url")]
    known = known_dates([v["url"] for v in undated])
    for v in undated:
        if v["url"] in known:
            _with_date(v, known[v["url"]])
    todo = [v for v in undated if not v.get("uploadedEpochMs")][:max(0, limit)]
    if todo:
        jobs = {_date_pool.submit(_exact_upload_date, v["url"], fetch_page): v for v in todo}
        done, _ = wait(jobs, timeout=wait_s)
        for future in done:
            stamp = future.result()
            if stamp:
                _with_date(jobs[future], stamp)
    for v in output:  # raw YYYYMMDD from yt-dlp -> ISO date, like enriched ones
        text = v.get("uploadedText")
        if isinstance(text, str) and len(text) == 8 and text.isdigit():
            v["uploadedText"] = f"{text[:4]}-{text[4:6]}-{text[6:]}"
    return output


def search(query: str, limit: int = 30, order: str = "relevance") -> list[dict[str, Any]]:
    query = (query or "").strip()
    if not query or len(query) > 200:
        raise BadRequest("missing or too long query")
    if order not in ("relevance", "newest"):
        raise BadRequest("unsupported search order")
    limit = max(1, min(limit, 50))

    def run():
        target = ("https://www.youtube.com/results?" + urlencode({"search_query": query, "sp": "CAISAhAB"})) if order == "newest" else f"ytsearch{limit}:{query}"
        with yt_dlp.YoutubeDL(dict(_FLAT, playlistend=limit)) as ydl:
            info = ydl.extract_info(target, download=False)
        return [x for x in (_entry(e) for e in info.get("entries") or []) if x]

    return _cached(f"s:{order}:{limit}:{query}", run)


def listing(url: str, limit: int = 200) -> dict[str, Any]:
    """Videos of a channel (its Videos tab) or a playlist."""
    url = validate_url(url)
    path = urlparse(url).path.rstrip("/")
    is_channel = path.startswith(("/channel/", "/@", "/c/", "/user/"))
    target = url.rstrip("/") + "/videos" if is_channel and not path.endswith("/videos") else url
    limit = max(1, min(limit, 500))

    def run():
        opts = dict(_FLAT, playlistend=limit)
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(target, download=False)
        entries = [x for x in (_entry(e) for e in info.get("entries") or []) if x and x["kind"] == "video"]
        return {
            "title": info.get("channel") or info.get("title") or "",
            "uploader": info.get("uploader") or info.get("channel") or "",
            "url": info.get("channel_url") or info.get("webpage_url") or url,
            "subscribers": int(info.get("channel_follower_count") or -1),
            "thumbnail": _best_thumb(info),
            "entries": entries,
        }

    return _cached(f"l:{limit}:{target}", run)


# InnerTube clients the app's own engine may use. yt-dlp keeps these current, so the app
# picks up new YouTube app versions without an app update.
_CLIENT_KEYS = ("visionos", "android_vr", "ios", "web")
_CONTEXT_FIELDS = (
    "clientName", "clientVersion", "deviceMake", "deviceModel", "osName", "osVersion",
    "androidSdkVersion", "userAgent",
)


def clients() -> dict[str, Any]:
    try:
        from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS
    except Exception:  # yt-dlp internals moved; the app falls back to built-in values
        return {"engineVersion": yt_dlp.version.__version__, "clients": {}}
    out: dict[str, Any] = {}
    for key in _CLIENT_KEYS:
        c = INNERTUBE_CLIENTS.get(key)
        if not c:
            continue
        ctx = c.get("INNERTUBE_CONTEXT", {}).get("client", {})
        entry = {f: ctx[f] for f in _CONTEXT_FIELDS if f in ctx}
        entry["clientId"] = str(c.get("INNERTUBE_CONTEXT_CLIENT_NAME", ""))
        out[key] = entry
    return {"engineVersion": yt_dlp.version.__version__, "clients": out}
