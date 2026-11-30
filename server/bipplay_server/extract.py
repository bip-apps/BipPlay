"""Backup extraction engine: turns a YouTube URL into playable stream URLs using yt-dlp."""

from __future__ import annotations

import threading
import time
from datetime import datetime
from typing import Any
from urllib.parse import urlparse

import yt_dlp

ALLOWED_HOSTS = {
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtu.be",
    "www.youtube-nocookie.com",
}

CACHE_TTL_S = 20 * 60
CACHE_MAX = 300


class BadRequest(ValueError):
    pass


def validate_url(url: str) -> str:
    if not url or len(url) > 300:
        raise BadRequest("missing or too long url")
    parsed = urlparse(url)
    if parsed.scheme != "https" or (parsed.hostname or "").lower() not in ALLOWED_HOSTS:
        raise BadRequest("only https YouTube URLs are accepted")
    return url


def _container(fmt: dict[str, Any]) -> str:
    return (fmt.get("ext") or "").lower()


def _stream(fmt: dict[str, Any]) -> dict[str, Any] | None:
    url = fmt.get("url")
    protocol = fmt.get("protocol") or ""
    if not url or protocol not in ("https", "http"):
        return None  # skip HLS/DASH fragments and storyboards
    if _container(fmt) in ("mhtml",):
        return None
    vcodec = fmt.get("vcodec") or "none"
    acodec = fmt.get("acodec") or "none"
    has_video = vcodec != "none"
    has_audio = acodec != "none"
    if not has_video and not has_audio:
        return None
    kind = "muxed" if has_video and has_audio else ("video" if has_video else "audio")
    bitrate_kbps = fmt.get("abr") if kind == "audio" else fmt.get("tbr")
    return {
        "url": url,
        "kind": kind,
        "height": int(fmt.get("height") or 0),
        "fps": int(fmt.get("fps") or 0),
        "codec": acodec if kind == "audio" else vcodec,
        "container": _container(fmt),
        "bitrate": int((bitrate_kbps or 0) * 1000),
        "contentLength": int(fmt.get("filesize") or 0),
        "language": fmt.get("language"),
        # Drop-in alternative tracks (dubs, descriptive audio) are marked by yt-dlp
        "isOriginalAudio": "original" in (fmt.get("format_note") or "").lower()
        or fmt.get("language_preference", -1) >= 10,
        "headers": {
            k: v
            for k, v in (fmt.get("http_headers") or {}).items()
            if k.lower() in ("user-agent", "referer", "origin")
        },
    }


def _upload_text(info: dict[str, Any]) -> str | None:
    raw = info.get("upload_date")
    if not raw:
        return None
    try:
        return datetime.strptime(raw, "%Y%m%d").strftime("%Y-%m-%d")
    except ValueError:
        return None


def _best_thumbnail(info: dict[str, Any]) -> str | None:
    thumbs = [t for t in info.get("thumbnails") or [] if t.get("url")]
    if not thumbs:
        return info.get("thumbnail")
    thumbs.sort(key=lambda t: (t.get("preference") or 0, t.get("height") or 0))
    return thumbs[-1]["url"]


def to_payload(info: dict[str, Any]) -> dict[str, Any]:
    streams = [s for s in (_stream(f) for f in info.get("formats") or []) if s]
    hls = None
    if info.get("is_live"):
        for f in info.get("formats") or []:
            if (f.get("protocol") or "").startswith("m3u8") and f.get("manifest_url"):
                hls = f["manifest_url"]
                break
    channel_url = info.get("channel_url") or info.get("uploader_url")
    return {
        "url": info.get("webpage_url") or info.get("original_url"),
        "id": info.get("id"),
        "title": info.get("title") or "",
        "uploader": info.get("uploader") or info.get("channel") or "",
        "uploaderUrl": channel_url,
        "thumbnail": _best_thumbnail(info),
        "durationSec": int(info.get("duration") or 0),
        "views": int(info.get("view_count") or -1),
        "likes": int(info.get("like_count") or -1),
        "subscribers": int(info.get("channel_follower_count") or -1),
        "uploadDate": _upload_text(info),
        "description": (info.get("description") or "")[:20000],
        "isLive": bool(info.get("is_live")),
        "ageLimit": int(info.get("age_limit") or 0),  # 18 = age-restricted (refused for kids)
        "hlsUrl": hls,
        "streams": streams,
        "engine": "yt-dlp",
        "engineVersion": yt_dlp.version.__version__,
    }


class Extractor:
    def __init__(self) -> None:
        self._cache: dict[str, tuple[float, dict[str, Any]]] = {}
        self._lock = threading.Lock()

    def extract(self, url: str) -> dict[str, Any]:
        url = validate_url(url)
        now = time.time()
        with self._lock:
            hit = self._cache.get(url)
            if hit and now - hit[0] < CACHE_TTL_S:
                return hit[1]

        options = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "noplaylist": True,
            "socket_timeout": 20,
            "cachedir": "/data/yt-dlp-cache",
        }
        with yt_dlp.YoutubeDL(options) as ydl:
            info = ydl.extract_info(url, download=False)
        payload = to_payload(ydl.sanitize_info(info))

        with self._lock:
            if len(self._cache) >= CACHE_MAX:
                oldest = min(self._cache, key=lambda k: self._cache[k][0])
                self._cache.pop(oldest, None)
            self._cache[url] = (now, payload)
        return payload
