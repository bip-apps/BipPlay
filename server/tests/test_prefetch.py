import os
import sys
import tempfile
import time

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"
os.environ["BIPPLAY_FEED_THREAD"] = "false"
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from bipplay_server import prefetch  # noqa: E402

AUTH = {"Authorization": "Bearer " + "t" * 32}
A, B, C, D = "aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd"


def url(vid):
    return f"https://www.youtube.com/watch?v={vid}"


def fake_downloader(sizes=None, fail=()):
    """Writes small fake files instead of downloading from YouTube."""
    calls = []

    def dl(u, root, height, ratelimit=None):
        vid = prefetch.video_id(u)
        calls.append(vid)
        if vid in fail:
            raise RuntimeError(fail[vid] if isinstance(fail, dict) else "HTTP Error 403: Forbidden")
        tmp = tempfile.mkdtemp(prefix=".tmp-", dir=root)
        size = (sizes or {}).get(vid, 1000)
        with open(os.path.join(tmp, "137.mp4"), "wb") as f:
            f.write(b"v" * size)
        with open(os.path.join(tmp, "140.m4a"), "wb") as f:
            f.write(b"a" * 100)
        files = [{"name": "137.mp4", "kind": "video", "height": 1080, "fps": 30, "codec": "avc1.640028",
                  "container": "mp4", "bitrate": 4_000_000, "size": size},
                 {"name": "140.m4a", "kind": "audio", "height": 0, "fps": 0, "codec": "mp4a.40.2",
                  "container": "m4a", "bitrate": 128_000, "size": 100}]
        meta = {"url": u, "id": vid, "title": f"Video {vid}", "uploader": "Chan", "uploaderUrl": None,
                "durationSec": 600, "ageLimit": 0, "description": ""}
        return tmp, files, meta
    dl.calls = calls
    return dl


def test_video_ids_and_hours():
    assert prefetch.video_id("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3") == "dQw4w9WgXcQ"
    assert prefetch.video_id("https://youtu.be/dQw4w9WgXcQ") == "dQw4w9WgXcQ"
    assert prefetch.video_id("https://m.youtube.com/shorts/dQw4w9WgXcQ") == "dQw4w9WgXcQ"
    assert prefetch.video_id("https://example.com/watch?v=dQw4w9WgXcQ") is None
    assert prefetch.video_id("https://www.youtube.com/watch?v=../../etc") is None
    assert prefetch.parse_hours("23-5") == (23, 5) and prefetch.parse_hours("junk") == (2, 6)
    assert prefetch.in_window(3, (2, 6)) and not prefetch.in_window(6, (2, 6))
    assert prefetch.in_window(23, (23, 5)) and prefetch.in_window(1, (23, 5)) and not prefetch.in_window(12, (23, 5))


def test_night_run_downloads_in_order_and_signed_links(tmp_path):
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=10_000)
    dl = fake_downloader()
    items = [{"url": url(A), "reason": "Next episode", "durationSec": 600},
             {"url": url(B), "reason": "For you", "isLive": True},           # live: skipped
             {"url": url(C), "reason": "For you", "durationSec": 5 * 3600},  # too long: skipped
             {"url": url(D), "reason": "For you", "durationSec": 0}]
    p = prefetch.Prefetcher(cache, lambda: (items, set()), downloader=dl, pause_s=0)
    p.estimate = lambda it: 1000
    run = p.run_once()
    assert run["downloaded"] == 2 and dl.calls == [A, D]
    assert cache.has(A) and cache.listing()[0]["reason"] in ("Next episode", "For you")

    pay = cache.payload(url(A))
    assert pay["cached"] and pay["title"] == f"Video {A}" and len(pay["streams"]) == 2
    link = pay["streams"][0]["url"]
    assert link.startswith(f"/media/{A}/137.mp4?exp=")
    q = dict(kv.split("=") for kv in link.split("?")[1].split("&"))
    assert cache.check_link(A, "137.mp4", int(q["exp"]), q["sig"])
    assert cache.check_link(A, "140.m4a", int(q["exp"]), q["sig"]) is None        # signature is per file
    assert cache.check_link(A, "137.mp4", int(q["exp"]), "0" * 40) is None
    assert cache.check_link(A, "137.mp4", int(q["exp"]), q["sig"], now=time.time() + 13 * 3600) is None
    assert cache.check_link(A, "../index.json", int(q["exp"]), q["sig"]) is None
    # Quality cap: a 1080p home copy is not used for a device capped at 480p.
    assert cache.payload(url(A), max_height=480) is None
    assert cache.stats["hits"] == 1 and cache.stats["misses"] == 1

    # Survives a restart; leftovers of an interrupted download are cleaned up.
    os.makedirs(tmp_path / ".tmp-crash")
    again = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=10_000)
    assert again.has(A) and again.has(D) and not os.path.exists(tmp_path / ".tmp-crash")


def test_room_is_made_from_watched_and_unwanted_first(tmp_path):
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=3_500)
    dl = fake_downloader()
    first = [{"url": url(v), "durationSec": 60} for v in (A, B, C)]
    p = prefetch.Prefetcher(cache, lambda: (first, set()), downloader=dl, pause_s=0)
    p.estimate = lambda it: 1100
    assert p.run_once()["downloaded"] == 3

    # Next night: A was watched, B isn't wanted any more, D is new and most wanted.
    p.candidates = lambda: ([{"url": url(D), "durationSec": 60}, {"url": url(C), "durationSec": 60}], {A})
    run = p.run_once()
    assert run["downloaded"] == 1
    assert not cache.has(A) and cache.has(C) and cache.has(D) and cache.has(B)  # B: room was left
    assert cache.used_bytes() <= 3_500

    # Full with things wanted more than the new video: stop, don't throw them away.
    E = "eeeeeeeeeee"
    cache.budget = cache.used_bytes()
    p.candidates = lambda: ([{"url": url(v)} for v in (D, C, B, E)], set())
    run = p.run_once()
    assert run["stoppedBecause"] == "cache full" and all(cache.has(v) for v in (B, C, D)) and not cache.has(E)

    # E wanted more than B: B makes room.
    p.candidates = lambda: ([{"url": url(v)} for v in (D, E, C, B)], set())
    assert p.run_once()["downloaded"] == 1 and cache.has(E) and not cache.has(B)


def test_bot_check_stops_the_night(tmp_path):
    from bipplay_server.health import categorize

    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=10 ** 6)
    dl = fake_downloader(fail={A: "Sign in to confirm you're not a bot"})
    items = [{"url": url(v)} for v in (A, B, C)]
    p = prefetch.Prefetcher(cache, lambda: (items, set()), downloader=dl, pause_s=0, categorize=categorize)
    p.estimate = lambda it: 1000
    run = p.run_once()
    assert run["stoppedBecause"] == "YouTube asked for a check" and dl.calls == [A] and run["failed"] == 1


def test_extract_uses_home_copy_and_media_serves_ranges(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    monkeypatch.setenv("BIPPLAY_PREFETCH", "true")
    monkeypatch.setenv("BIPPLAY_PREFETCH_MIN_FREE_GB", "0")
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    c = TestClient(main.app)
    dl = fake_downloader(sizes={A: 5000})
    main.prefetcher.downloader = dl
    main.prefetcher.pause_s = 0
    main.prefetcher.candidates = lambda: ([{"url": url(A), "reason": "Next episode"}], set())
    main.prefetcher.run_once()

    called = []
    monkeypatch.setattr(main.extractor, "extract", lambda u: called.append(u) or {"streams": []})
    r = c.get("/extract", params={"url": url(A), "maxHeight": 1080}, headers=AUTH).json()
    assert r["cached"] and r["engine"] == "home-cache" and not called
    video = next(s for s in r["streams"] if s["kind"] == "video")
    assert video["contentLength"] == 5000

    part = c.get(video["url"], headers={"Range": "bytes=100-199"})   # no token: the link is the key
    assert part.status_code == 206 and len(part.content) == 100
    assert c.get(video["url"].replace("sig=", "sig=0")).status_code == 404
    # Device capped below the home copy: normal extraction.
    c.get("/extract", params={"url": url(A), "maxHeight": 480}, headers=AUTH)
    assert called == [url(A)]

    status = c.get("/prefetch", headers=AUTH).json()
    assert status["videos"][0]["id"] == A and status["bytes"] == 5100 and status["lastRun"]["downloaded"] == 1
    assert c.post("/prefetch/run", headers=AUTH).json()["started"] is True
    assert c.get("/prefetch").status_code == 401


def test_two_qualities_phone_away_gets_the_small_copy(tmp_path):
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=10 ** 6)
    src = tempfile.mkdtemp(prefix=".tmp-", dir=str(tmp_path))
    files = []
    for name, kind, h in (("137.mp4", "video", 1080), ("136.mp4", "video", 720), ("140.m4a", "audio", 0)):
        with open(os.path.join(src, name), "wb") as f:
            f.write(b"x" * 100)
        files.append({"name": name, "kind": kind, "height": h, "fps": 30, "codec": "avc1", "container": "mp4",
                      "bitrate": 1, "size": 100})
    cache.add(A, src, files, {"url": url(A), "title": "t"}, "For you")
    heights = lambda pay: sorted(s["height"] for s in pay["streams"] if s["kind"] == "video")
    assert heights(cache.payload(url(A))) == [720, 1080]
    assert heights(cache.payload(url(A), max_height=720)) == [720]          # away from home
    assert cache.payload(url(A), max_height=480) is None                    # nothing small enough
    assert cache.listing()[0]["heights"] == [720, 1080]
    assert prefetch.format_spec(1080, 720).count("bv[") == 4                # two video picks
    assert prefetch.format_spec(720, 720) == prefetch.format_spec(720)      # no duplicate copy


# --- the default (public build: off; family build: on) and the env override ---

def test_unset_env_follows_this_builds_default():
    # Family build: on; public build: off (the export flips PREFETCH_DEFAULT; tools/test_export_switches.py
    # checks both). This test holds in either build.
    assert isinstance(prefetch.PREFETCH_DEFAULT, bool)
    assert prefetch.enabled_from_env({}) is prefetch.PREFETCH_DEFAULT
    assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": ""}) is prefetch.PREFETCH_DEFAULT


def test_explicit_env_wins_over_the_default(monkeypatch):
    for default in (True, False):
        monkeypatch.setattr(prefetch, "PREFETCH_DEFAULT", default)
        assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": "true"}) is True
        assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": "TRUE"}) is True
        assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": "false"}) is False
        assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": "False"}) is False
        assert prefetch.enabled_from_env({}) is default
        assert prefetch.enabled_from_env({"BIPPLAY_PREFETCH": "maybe"}) is default


def test_unset_env_uses_the_default(monkeypatch):
    monkeypatch.delenv("BIPPLAY_PREFETCH", raising=False)
    monkeypatch.setattr(prefetch, "PREFETCH_DEFAULT", False)
    assert prefetch.enabled_from_env() is False
    monkeypatch.setenv("BIPPLAY_PREFETCH", "true")
    assert prefetch.enabled_from_env() is True



def test_lower_budget_protects_signed_links_even_after_restart(tmp_path):
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=5000)
    dl = fake_downloader()
    p = prefetch.Prefetcher(cache, lambda: ([{"url": url(A)}, {"url": url(B)}], set()), downloader=dl, pause_s=0)
    p.estimate = lambda it: 1100
    assert p.run_once()["downloaded"] == 2
    assert cache.payload(url(A))
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=1100)
    p = prefetch.Prefetcher(cache, lambda: ([], set()), downloader=dl, pause_s=0)
    assert p.run_once()["downloaded"] == 0
    assert cache.has(A) and not cache.has(B)
    cache.budget = 1
    assert p.run_once()["stoppedBecause"] == "cache full (protected copies)"
    assert cache.has(A)
    cache.entries[A]["lastUsedAt"] = time.time() - prefetch.LINK_TTL_S - 1
    assert p.run_once()["stoppedBecause"] == "done"
    assert not cache.has(A) and cache.used_bytes() == 0


def test_actual_size_cannot_exceed_budget(tmp_path):
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=1000)
    dl = fake_downloader()
    p = prefetch.Prefetcher(cache, lambda: ([{"url": url(A)}], set()), downloader=dl, pause_s=0)
    p.estimate = lambda it: 100
    result = p.run_once()
    assert result["downloaded"] == 0 and result["stoppedBecause"] == "cache full"
    assert not cache.has(A) and cache.used_bytes() == 0
    assert not list(tmp_path.glob(".tmp-*"))


def test_completed_cleanup_is_independent_of_night_and_never_downloads(tmp_path):
    from bipplay_server.cache_policy import finished_for_cleanup
    cache = prefetch.PrefetchCache(str(tmp_path), "s" * 32, budget_bytes=5000)
    dl = fake_downloader()
    p = prefetch.Prefetcher(cache, lambda: ([{"url": url(A), "wantedBy": ["first", "second"]}], set()),
                           downloader=dl, pause_s=0)
    p.estimate = lambda item: 1100
    assert p.run_once()["downloaded"] == 1
    h = {url(A): {"durationMs": 600_000, "positionMs": 600_000, "updatedAt": 1}}
    histories = {"first": h, "second": {}}
    p.completed_cleanup = lambda: finished_for_cleanup(histories, cache.reservations())
    assert p.sweep_finished() == 0 and cache.has(A)
    histories["second"] = h
    assert cache.payload(url(A))
    assert p.sweep_finished() == 0 and cache.has(A)
    cache.entries[A]["lastUsedAt"] = time.time() - prefetch.LINK_TTL_S - 1
    assert p.sweep_finished() == 1 and not cache.has(A) and dl.calls == [A]
