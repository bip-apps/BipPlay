"""Instant play: overnight downloads of the videos the household is most likely to watch next.

Each night (``BIPPLAY_PREFETCH_HOURS``, local time) the server downloads, one by one, the
recent unfinished videos and verified next episodes of every profile into
``/data/prefetch/<video id>/``: one H.264 video-only file (up to ``BIPPLAY_PREFETCH_HEIGHT``)
and one AAC audio file, exactly the two streams the apps already merge while playing,
so no ffmpeg is needed. ``/extract`` then answers with links to these files (signed,
time-limited, served by ``/media``) and the video starts at once with no buffering.

Space: at most ``BIPPLAY_PREFETCH_GB`` (default 8) and never below
``BIPPLAY_PREFETCH_MIN_FREE_GB`` free on the disk. Watched videos and videos nobody is
likely to watch any more go first, then the least recently used.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import logging
import os
import re
import shutil
import tempfile
import threading
import time
from typing import Any, Callable
from urllib.parse import parse_qs, urlparse

log = logging.getLogger("bipplay.prefetch")

_ID = re.compile(r"^[A-Za-z0-9_-]{11}$")
_NAME = re.compile(r"^[A-Za-z0-9_.-]{1,80}$")
LINK_TTL_S = 12 * 3600
STALE_S = 7 * 24 * 3600          # not a candidate and unused this long -> removed
MAX_DURATION_S = 3 * 3600         # longer videos (streams, films) are never pre-downloaded
BYTES_PER_SEC_ESTIMATE = 600_000  # ~1080p H.264 + AAC, used before the real size is known

# Whether instant play runs when BIPPLAY_PREFETCH is not set. On in the family's own build; the public
# export (tools/export_public.py) turns it off, so a public server only makes copies once its owner
# turns them on (owner decision, 2026-12-02). An explicit BIPPLAY_PREFETCH=true/false always wins.
PREFETCH_DEFAULT = False


def enabled_from_env(env: "dict[str, str] | None" = None) -> bool:
    """BIPPLAY_PREFETCH when it is set (true/false), else :data:`PREFETCH_DEFAULT`."""
    value = (os.environ if env is None else env).get("BIPPLAY_PREFETCH", "").strip().lower()
    if value in ("true", "1", "yes", "on"):
        return True
    if value in ("false", "0", "no", "off"):
        return False
    return PREFETCH_DEFAULT


def video_id(url: str | None) -> str | None:
    """YouTube video id of a watch / youtu.be / shorts / live URL."""
    if not url:
        return None
    try:
        p = urlparse(url)
    except ValueError:
        return None
    host = (p.hostname or "").lower()
    vid = None
    if host == "youtu.be":
        vid = p.path.strip("/").split("/")[0]
    elif host.endswith("youtube.com") or host.endswith("youtube-nocookie.com"):
        if p.path == "/watch":
            vid = (parse_qs(p.query).get("v") or [None])[0]
        else:
            parts = p.path.strip("/").split("/")
            if len(parts) >= 2 and parts[0] in ("shorts", "live", "embed", "v"):
                vid = parts[1]
    return vid if vid and _ID.match(vid) else None


def parse_hours(spec: str) -> tuple[int, int]:
    """"2-6" -> (2, 6): from 02:00 until 06:00 local time (may wrap midnight, e.g. "23-5")."""
    try:
        a, b = (int(x) for x in spec.split("-", 1))
        if 0 <= a <= 23 and 0 <= b <= 24 and a != b:
            return a, b
    except ValueError:
        pass
    return 2, 6


def in_window(hour: int, window: tuple[int, int]) -> bool:
    a, b = window
    return a <= hour < b if a < b else (hour >= a or hour < b)


class PrefetchCache:
    """The downloaded files and their index (``index.json``)."""

    def __init__(self, root: str, secret: str, budget_bytes: int, min_free_bytes: int = 0):
        self.root = root
        self.secret = secret.encode()
        self.budget = budget_bytes
        self.min_free = min_free_bytes
        self.lock = threading.RLock()
        os.makedirs(root, exist_ok=True)
        self.index_path = os.path.join(root, "index.json")
        self.entries: dict[str, dict[str, Any]] = self._load()
        self.stats = {"downloads": 0, "failures": 0, "hits": 0, "misses": 0, "evicted": 0,
                      "servedBytes": 0}
        self._dirty_at = 0.0
        self._cleanup_orphans()

    # ------------------------------------------------------------------ persistence
    def _load(self) -> dict[str, dict[str, Any]]:
        try:
            with open(self.index_path, encoding="utf-8") as f:
                data = json.load(f)
            return {k: v for k, v in data.get("entries", {}).items() if _ID.match(k)}
        except (OSError, ValueError):
            return {}

    def save(self) -> None:
        with self.lock:
            data = json.dumps({"entries": self.entries}, ensure_ascii=False)
            fd, tmp = tempfile.mkstemp(dir=self.root, prefix=".index-")
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(data)
            os.replace(tmp, self.index_path)
            self._dirty_at = 0.0

    def _cleanup_orphans(self) -> None:
        """Half-finished downloads and folders the index doesn't know (crash, restart)."""
        with self.lock:
            for name in os.listdir(self.root):
                path = os.path.join(self.root, name)
                if name.startswith(".tmp") or (os.path.isdir(path) and name not in self.entries):
                    shutil.rmtree(path, ignore_errors=True)
            for vid in list(self.entries):
                if not all(os.path.isfile(self.file_path(vid, f["name"])) for f in self.entries[vid]["files"]):
                    self.entries.pop(vid)
            self.save()

    # ------------------------------------------------------------------ queries
    def file_path(self, vid: str, name: str) -> str:
        return os.path.join(self.root, vid, name)

    def has(self, vid: str | None) -> bool:
        return bool(vid) and vid in self.entries

    def used_bytes(self) -> int:
        with self.lock:
            return sum(e["bytes"] for e in self.entries.values())

    def disk_free(self) -> int:
        try:
            return shutil.disk_usage(self.root).free
        except OSError:
            return 0

    def room_for(self, need: int, on_disk: bool = False) -> bool:
        # A completed temporary download already occupies disk space, but is not in the cache index.
        return self.used_bytes() + need <= self.budget and self.disk_free() - (0 if on_disk else need) >= self.min_free

    def sign(self, vid: str, name: str, exp: int) -> str:
        return hmac.new(self.secret, f"{vid}/{name}/{exp}".encode(), hashlib.sha256).hexdigest()[:40]

    def check_link(self, vid: str, name: str, exp: int, sig: str, now: float | None = None) -> str | None:
        """The file to serve for a signed link, or None (bad / expired link, unknown file)."""
        if not _ID.match(vid or "") or not _NAME.match(name or "") or name.startswith("."):
            return None
        if exp < (now or time.time()) or not hmac.compare_digest(self.sign(vid, name, exp), sig or ""):
            return None
        e = self.entries.get(vid)
        if not e or name not in {f["name"] for f in e["files"]}:
            return None
        path = self.file_path(vid, name)
        return path if os.path.isfile(path) else None

    def payload(self, url: str, max_height: int | None = None, now: float | None = None) -> dict[str, Any] | None:
        """``/extract`` answer with links to the local files, or None when not downloaded
        (or downloaded above the quality the device asked for: then it streams normally)."""
        vid = video_id(url)
        now = now or time.time()
        with self.lock:
            e = self.entries.get(vid) if vid else None
            if not e:
                self.stats["misses"] += 1
                return None
            # Home copies can exist in two qualities (e.g. 1080p + 720p): only the ones within the
            # device's limit are offered (a phone away from home asks for 720p).
            videos = [f for f in e["files"] if f["kind"] != "audio"]
            fitting = [f for f in videos if not max_height or f.get("height", 0) <= max_height]
            if not fitting:
                self.stats["misses"] += 1
                return None
            offered = [f for f in e["files"] if f["kind"] == "audio" or f in fitting]
            exp = int(now + LINK_TTL_S)
            streams = []
            for f in offered:
                streams.append({
                    "url": f"/media/{vid}/{f['name']}?exp={exp}&sig={self.sign(vid, f['name'], exp)}",
                    "kind": f["kind"], "height": f.get("height", 0), "fps": f.get("fps", 0),
                    "codec": f.get("codec", ""), "container": f.get("container", ""),
                    "bitrate": f.get("bitrate", 0), "contentLength": f["size"], "language": None,
                    "isOriginalAudio": True, "headers": {},
                })
            e["lastUsedAt"] = now
            e["hits"] = e.get("hits", 0) + 1
            self.stats["hits"] += 1
            self._dirty_at = self._dirty_at or now
            meta = dict(e["meta"])
            # Persist the lease before returning signed links: a restart must not lose protection.
            self.save()
        return {**meta, "url": url, "streams": streams, "hlsUrl": None, "isLive": False,
                "engine": "home-cache", "cached": True}

    def listing(self) -> list[dict[str, Any]]:
        with self.lock:
            return [{"id": vid, "url": e["meta"].get("url"), "title": e["meta"].get("title", ""),
                     "uploader": e["meta"].get("uploader", ""), "uploaderUrl": e["meta"].get("uploaderUrl"),
                     "height": e.get("height", 0), "bytes": e["bytes"], "reason": e.get("reason", ""),
                     "heights": sorted({f.get("height", 0) for f in e["files"] if f["kind"] != "audio"}),
                     "downloadedAt": e["downloadedAt"]}
                    for vid, e in sorted(self.entries.items(), key=lambda kv: -kv[1]["downloadedAt"])]

    # ------------------------------------------------------------------ changes
    def add(self, vid: str, src_dir: str, files: list[dict[str, Any]], meta: dict[str, Any], reason: str, wanted_by: list[str] = ()) -> None:
        dest = os.path.join(self.root, vid)
        with self.lock:
            shutil.rmtree(dest, ignore_errors=True)
            os.replace(src_dir, dest)
            video = [f for f in files if f["kind"] != "audio"]
            self.entries[vid] = {
                "files": files, "bytes": sum(f["size"] for f in files),
                "height": max((f.get("height", 0) for f in video), default=0),
                "meta": meta, "reason": reason, "downloadedAt": time.time(),
                "lastUsedAt": 0.0, "hits": 0, "wantedBy": list(wanted_by), "wantedAt": time.time(),
            }
            self.stats["downloads"] += 1
            self.save()

    def set_plan(self, items: list[dict]) -> None:
        """Keep private, short-lived household reservations separate from the public listing."""
        plan = {video_id(item.get("url")): list(item.get("wantedBy", [])) for item in items}
        with self.lock:
            for vid, entry in self.entries.items():
                entry["wantedBy"] = plan.get(vid, [])
                entry["wantedAt"] = time.time()
            self.save()

    def reservations(self, now: float | None = None) -> dict[str, set[str]]:
        now = time.time() if now is None else now
        with self.lock:
            return {vid: set(entry.get("wantedBy", [])) for vid, entry in self.entries.items()
                    if now - entry.get("wantedAt", 0) < 7 * 86400}

    def remove(self, vid: str) -> None:
        with self.lock:
            if self.entries.pop(vid, None) is not None:
                self.stats["evicted"] += 1
            shutil.rmtree(os.path.join(self.root, vid), ignore_errors=True)

    def remove_unleased(self, vid: str, now: float | None = None) -> bool:
        """Automatic eviction never removes a file with an unexpired signed playback link."""
        now = time.time() if now is None else now
        with self.lock:
            entry = self.entries.get(vid)
            if not entry:
                return False
            last_used = entry.get("lastUsedAt", 0.0)
            if last_used and now < last_used + LINK_TTL_S:
                return False
            self.remove(vid)
            self.save()
            return True

    def eviction_order(self, keep: dict[str, int], watched: set[str]) -> list[str]:
        """Who goes first: watched, then not wanted any more, then wanted least; oldest use first."""
        def rank(vid: str) -> tuple:
            e = self.entries[vid]
            used = max(e.get("lastUsedAt", 0.0), e["downloadedAt"])
            return (0 if vid in watched else 1, 1 if vid in keep else 0, -keep.get(vid, 0), used)
        with self.lock:
            return sorted(self.entries, key=rank)

    def make_room(self, need: int, keep: dict[str, int], watched: set[str], priority: int, *, on_disk: bool = False) -> bool:
        """Frees space for ``need`` bytes, only removing videos less wanted than ``priority``
        (keep: video id -> position in tonight's list, lower = more wanted)."""
        for vid in self.eviction_order(keep, watched):
            if self.room_for(need, on_disk=on_disk):
                return True
            if vid in keep and vid not in watched and keep[vid] <= priority:
                continue  # do not evict a more valuable (or equally valuable) video
            if self.remove_unleased(vid):
                log.info("prefetch: removed an unleased copy to make room")
        return self.room_for(need, on_disk=on_disk)

    def drop_stale(self, keep: dict[str, int], now: float | None = None) -> int:
        now = now or time.time()
        gone = 0
        with self.lock:
            for vid, e in list(self.entries.items()):
                used = max(e.get("lastUsedAt", 0.0), e["downloadedAt"])
                if vid not in keep and now - used > STALE_S:
                    if self.remove_unleased(vid, now):
                        gone += 1
            if gone:
                self.save()
        return gone


# ---------------------------------------------------------------------------- downloading

def _file_record(d: dict[str, Any]) -> dict[str, Any]:
    vcodec, acodec = d.get("vcodec") or "none", d.get("acodec") or "none"
    kind = "muxed" if vcodec != "none" and acodec != "none" else ("video" if vcodec != "none" else "audio")
    kbps = d.get("abr") if kind == "audio" else d.get("tbr")
    path = d["filepath"]
    return {"name": os.path.basename(path), "kind": kind, "height": int(d.get("height") or 0),
            "fps": int(d.get("fps") or 0), "codec": acodec if kind == "audio" else vcodec,
            "container": (d.get("ext") or "").lower(), "bitrate": int((kbps or 0) * 1000),
            "size": os.path.getsize(path)}


def format_spec(height: int, low: int = 0) -> str:
    """One H.264 video-only file and one AAC audio file (what the apps merge while playing);
    a single 360p file with both when YouTube has nothing else. With ``low`` (e.g. 720), a second,
    smaller video file too, for a phone on a slow link away from home."""
    def video(h: int) -> str:
        return f"bv[vcodec^=avc1][height<={h}][ext=mp4]/bv[height<={h}][ext=mp4]/b[height<={h}][ext=mp4]"
    videos = video(height) + (f",{video(low)}" if 0 < low < height else "")
    return f"{videos},ba[ext=m4a]/ba[acodec^=mp4a]"


def download(url: str, root: str, height: int, ratelimit: int | None = None,
             low: int = 0) -> tuple[str, list[dict], dict]:
    """Downloads one video into a temporary folder under ``root``.
    Returns (folder, file records, payload metadata). Raises on failure."""
    import yt_dlp

    from .extract import to_payload

    tmp = tempfile.mkdtemp(prefix=".tmp-", dir=root)
    opts = {
        "quiet": True, "no_warnings": True, "noplaylist": True, "socket_timeout": 30,
        "retries": 5, "fragment_retries": 5, "continuedl": False, "overwrites": True,
        "cachedir": "/data/yt-dlp-cache", "format": format_spec(height, low),
        "outtmpl": {"default": os.path.join(tmp, "%(format_id)s.%(ext)s")},
        "max_filesize": 4 * 1024 ** 3, "noprogress": True,
    }
    if ratelimit:
        opts["ratelimit"] = ratelimit
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=False)
            if info.get("is_live") or info.get("live_status") in ("is_live", "is_upcoming"):
                raise ValueError("live video")
            if (info.get("duration") or 0) > MAX_DURATION_S:
                raise ValueError("too long")
            info = ydl.process_ie_result(info, download=True)
            clean = ydl.sanitize_info(info)
        # Each download's own fields can be incomplete: complete them from its format entry.
        formats = {f.get("format_id"): f for f in clean.get("formats") or []}
        # (the second one of a "video,audio" pair can lack even its format_id: the file name has it).
        def fid(d):
            return d.get("format_id") or os.path.splitext(os.path.basename(d.get("filepath") or ""))[0]
        downloads = [{**formats.get(fid(d), {}), **{k: v for k, v in d.items() if v not in (None, "", "none")}}
                     for d in clean.get("requested_downloads") or []]
        files = [_file_record(d) for d in downloads if d.get("filepath") and os.path.isfile(d["filepath"])]
        # The small copy is the same file when the video is small anyway: keep it once.
        files = list({f["name"]: f for f in files}.values())
        if not any(f["kind"] != "audio" for f in files):
            raise ValueError("no video file")
        if not any(f["kind"] in ("audio", "muxed") for f in files):
            raise ValueError("no audio file")
        meta = to_payload({**clean, "formats": []})
        meta.pop("streams", None)
        meta["description"] = (meta.get("description") or "")[:5000]
        return tmp, files, meta
    except BaseException:
        shutil.rmtree(tmp, ignore_errors=True)
        raise


class Prefetcher:
    """The nightly run: candidates -> make room -> download, one video at a time."""

    def __init__(self, cache: PrefetchCache, candidates: Callable[[], tuple[list[dict], set[str]]],
                 window: tuple[int, int] = (2, 6), height: int = 1080, max_per_night: int = 40,
                 pause_s: float = 20.0, ratelimit: int | None = None,
                 downloader: Callable[..., tuple[str, list[dict], dict]] = download,
                 categorize: Callable[[str], str] = lambda e: "other", clock=time.localtime,
                 completed_cleanup: Callable[[], set[str]] | None = None):
        self.cache = cache
        self.candidates = candidates
        self.window = window
        self.height = height
        self.max_per_night = max_per_night
        self.pause_s = pause_s
        self.ratelimit = ratelimit
        self.downloader = downloader
        self.categorize = categorize
        self.clock = clock
        self.completed_cleanup = completed_cleanup
        self.running = False
        self.wake = threading.Event()
        self.force = False
        self.last_run: dict[str, Any] = {"startedAt": None, "finishedAt": None, "downloaded": 0,
                                          "failed": 0, "stoppedBecause": None}
        self._last_night: str | None = None

    def estimate(self, item: dict[str, Any]) -> int:
        dur = int(item.get("durationSec") or 0)
        return max(50_000_000, dur * BYTES_PER_SEC_ESTIMATE) if dur > 0 else 400_000_000

    def run_once(self, until: Callable[[], bool] = lambda: True) -> dict[str, Any]:
        """One pass over tonight's list. ``until()`` False = stop (window over)."""
        self.running = True
        run = {"startedAt": time.time(), "finishedAt": None, "downloaded": 0, "failed": 0,
               "stoppedBecause": "done"}
        try:
            items, watched = self.candidates()
            keep: dict[str, int] = {}
            for i, it in enumerate(items):
                vid = video_id(it.get("url"))
                if vid and vid not in keep:
                    keep[vid] = i
            self.cache.set_plan(items)
            self.cache.drop_stale(keep)
            for vid in watched & set(self.cache.entries):  # finished: not needed any more
                self.cache.remove_unleased(vid)
            # A reduced budget is enforced even when tonight's list is empty. Protect active links.
            if not self.cache.make_room(0, keep, watched, priority=-1):
                run["stoppedBecause"] = "cache full (protected copies)"
                return run
            for it in items:
                vid = video_id(it.get("url"))
                if not vid or self.cache.has(vid) or vid in watched:
                    continue
                if it.get("isLive") or int(it.get("durationSec") or 0) > MAX_DURATION_S:
                    continue
                if run["downloaded"] >= self.max_per_night:
                    run["stoppedBecause"] = "nightly limit"
                    break
                if not until():
                    run["stoppedBecause"] = "night is over"
                    break
                if not self.cache.make_room(self.estimate(it), keep, watched, keep[vid]):
                    run["stoppedBecause"] = "cache full"
                    break
                try:
                    folder, files, meta = self.downloader(f"https://www.youtube.com/watch?v={vid}",
                                                          self.cache.root, self.height, self.ratelimit)
                except Exception as e:  # noqa: BLE001 - any failure: count, maybe stop
                    run["failed"] += 1
                    self.cache.stats["failures"] += 1
                    category = self.categorize(str(e))
                    log.warning("prefetch: %s failed (%s): %s", vid, category, str(e)[:200])
                    if category == "bot":
                        run["stoppedBecause"] = "YouTube asked for a check"
                        break
                    if run["failed"] >= 5 and run["downloaded"] == 0:
                        run["stoppedBecause"] = "too many failures"
                        break
                    continue
                size = sum(f["size"] for f in files)
                # The estimate can be wrong. Admit only if the real copy fits; no permanent over-budget cache.
                if size > self.cache.budget or not self.cache.make_room(size, keep, watched, keep[vid], on_disk=True):
                    shutil.rmtree(folder, ignore_errors=True)
                    run["stoppedBecause"] = "cache full"
                    break
                self.cache.add(vid, folder, files, meta, it.get("reason") or "", it.get("wantedBy", []))
                run["downloaded"] += 1
                log.info("prefetch: %s ready (%.0f MB, %s)", vid, size / 1e6, it.get("reason") or "")
                # Real size known now: stay within budget (may remove the least wanted).
                self.cache.make_room(0, keep, watched, keep[vid])
                if self.pause_s:
                    time.sleep(self.pause_s)  # gentle on YouTube
        except Exception as e:  # noqa: BLE001
            log.warning("prefetch run failed: %s", e)
            run["stoppedBecause"] = f"error: {str(e)[:120]}"
        finally:
            run["finishedAt"] = time.time()
            self.last_run = run
            self.running = False
        return run

    def sweep_finished(self) -> int:
        """Maintenance only: no network searches or new downloads. A valid link always wins."""
        if self.completed_cleanup is None:
            return 0
        try:
            done = self.completed_cleanup()
            return sum(self.cache.remove_unleased(vid) for vid in done)
        except Exception:
            log.exception("prefetch: finished-copy cleanup deferred")
            return 0

    def trigger(self) -> bool:
        """Run now (outside the night window too). False when a run is already going."""
        if self.running:
            return False
        self.force = True
        self.wake.set()
        return True

    def loop(self) -> None:
        time.sleep(120)
        while True:
            self.sweep_finished()
            now = self.clock()
            night = time.strftime("%Y-%m-%d", now) if now.tm_hour >= self.window[0] else \
                time.strftime("%Y-%m-%d", time.localtime(time.mktime(now) - 86400))
            due = in_window(now.tm_hour, self.window) and self._last_night != night
            if self.force or due:
                forced, self.force = self.force, False
                if not forced:
                    self._last_night = night
                self.wake.clear()
                self.run_once(until=(lambda: True) if forced else
                              (lambda: in_window(self.clock().tm_hour, self.window)))
            self.wake.wait(300)
            if not self.force:
                self.wake.clear()
