import os
import sys

import pytest

os.environ["BIPPLAY_TOKEN"] = "t" * 32
os.environ["BIPPLAY_AUTO_UPDATE"] = "false"
os.environ["BIPPLAY_PROBE"] = "false"
os.environ["BIPPLAY_PREFETCH"] = "false"
os.environ["BIPPLAY_ML"] = "false"  # tests use a fake embedder, never download the model

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    import importlib

    import bipplay_server.main as main

    importlib.reload(main)
    from fastapi.testclient import TestClient

    return TestClient(main.app), main


AUTH = {"Authorization": "Bearer " + "t" * 32}


def test_requires_token(client):
    c, _ = client
    assert c.get("/health").status_code == 401
    assert c.get("/health", headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert c.get("/health", headers=AUTH).json()["ok"] is True


def test_rejects_non_youtube_urls(client):
    c, _ = client
    for bad in ["http://www.youtube.com/watch?v=x", "https://evil.com/watch?v=x", "file:///etc/passwd"]:
        r = c.get("/extract", params={"url": bad}, headers=AUTH)
        assert r.status_code == 400, bad


def test_sync_merge_newest_wins_and_deletes(client):
    c, _ = client
    a = {"subscriptions": {
        "https://www.youtube.com/channel/A": {"name": "A", "updatedAt": 100, "deleted": False},
        "https://www.youtube.com/channel/B": {"name": "B", "updatedAt": 100, "deleted": False},
    }, "history": {}}
    r1 = c.post("/sync", json=a, headers=AUTH).json()
    assert set(r1["subscriptions"]) == {"https://www.youtube.com/channel/A", "https://www.youtube.com/channel/B"}

    # Second device: deletes B later, has stale older A, adds C.
    b = {"subscriptions": {
        "https://www.youtube.com/channel/A": {"name": "A-old", "updatedAt": 50, "deleted": True},
        "https://www.youtube.com/channel/B": {"name": "B", "updatedAt": 200, "deleted": True},
        "https://www.youtube.com/channel/C": {"name": "C", "updatedAt": 150, "deleted": False},
    }, "history": {
        "https://www.youtube.com/watch?v=1": {"title": "x", "positionMs": 5000, "updatedAt": 10},
    }}
    r2 = c.post("/sync", json=b, headers=AUTH).json()
    subs = r2["subscriptions"]
    assert subs["https://www.youtube.com/channel/A"]["deleted"] is False  # newer add kept
    assert subs["https://www.youtube.com/channel/B"]["deleted"] is True   # newer delete wins
    assert subs["https://www.youtube.com/channel/C"]["name"] == "C"
    assert r2["history"]["https://www.youtube.com/watch?v=1"]["positionMs"] == 5000


def test_sync_sanitizes_garbage(client):
    c, _ = client
    junk = {"subscriptions": {"javascript:alert(1)": {"updatedAt": 1},
                              "https://ok": {"updatedAt": "nope"},
                              "https://fine": {"updatedAt": 5, "nested": {"x": 1}}},
            "evil": {"x": 1}}
    r = c.post("/sync", json=junk, headers=AUTH).json()
    assert list(r["subscriptions"]) == ["https://fine"]
    assert "nested" not in r["subscriptions"]["https://fine"]
    assert "evil" not in r


def test_payload_mapping():
    from bipplay_server.extract import to_payload

    info = {
        "webpage_url": "https://www.youtube.com/watch?v=abc", "id": "abc", "title": "T",
        "uploader": "U", "channel_url": "https://www.youtube.com/channel/UC1", "duration": 61,
        "view_count": 10, "upload_date": "20240131",
        "formats": [
            {"url": "https://a", "protocol": "https", "ext": "m4a", "acodec": "mp4a.40.2", "vcodec": "none",
             "abr": 129.5, "http_headers": {"User-Agent": "UA", "Cookie": "secret"}},
            {"url": "https://v", "protocol": "https", "ext": "mp4", "acodec": "none", "vcodec": "avc1.64001F",
             "height": 720, "fps": 30, "tbr": 1500},
            {"url": "https://h", "protocol": "m3u8_native", "ext": "mp4", "acodec": "mp4a", "vcodec": "avc1"},
            {"url": "https://sb", "protocol": "mhtml", "ext": "mhtml", "acodec": "none", "vcodec": "none"},
        ],
    }
    p = to_payload(info)
    assert p["uploadDate"] == "2024-01-31"
    kinds = sorted(s["kind"] for s in p["streams"])
    assert kinds == ["audio", "video"]
    audio = next(s for s in p["streams"] if s["kind"] == "audio")
    assert audio["bitrate"] == 129500
    assert audio["headers"] == {"User-Agent": "UA"}  # cookies never forwarded


def test_clients_endpoint(client):
    c, _ = client
    data = c.get("/clients", headers=AUTH).json()
    assert "visionos" in data["clients"]
    v = data["clients"]["visionos"]
    assert v["clientName"] == "VISIONOS" and v["clientVersion"] and v["clientId"] == "101"


def test_search_and_list_validation(client):
    c, _ = client
    assert c.get("/search", params={"q": ""}, headers=AUTH).status_code == 400
    assert c.get("/list", params={"url": "https://evil.com/@x"}, headers=AUTH).status_code == 400


def test_entry_mapping():
    from bipplay_server.catalog import _entry

    e = _entry({"id": "abc", "url": "https://www.youtube.com/watch?v=abc", "title": "T",
                "channel": "C", "channel_url": "https://www.youtube.com/channel/UC1", "duration": 12.0,
                "view_count": 5, "thumbnails": [{"url": "https://i/1", "height": 90}, {"url": "https://i/2", "height": 360}]})
    assert e == {"kind": "video", "url": "https://www.youtube.com/watch?v=abc", "title": "T", "uploader": "C",
                 "uploaderUrl": "https://www.youtube.com/channel/UC1", "durationSec": 12, "views": 5,
                 "thumbnail": "https://i/2", "uploadedEpochMs": None, "uploadedText": None}
    assert _entry({"id": "PL1", "url": "https://www.youtube.com/playlist?list=PL1", "ie_key": "YoutubePlaylist"}) is None


def test_upload_dates_are_utc_and_missing_dates_stay_unknown():
    from bipplay_server.catalog import _upload_epoch
    assert _upload_epoch({"upload_date": "20240131"}) == 1706659200000
    assert _upload_epoch({"timestamp": 1706659200}) == 1706659200000
    assert _upload_epoch({}) is None
    assert _upload_epoch({"upload_date": "not-a-date"}) is None


def test_search_history_auth_validation_and_clear(client):
    c, main = client
    for path in ["/suggestions", "/search-history", "/popular-interests"]:
        assert c.get(path).status_code == 401
    assert c.post("/search-history", json={"query": "Science"}, headers=AUTH).status_code == 200
    assert c.post("/search-history", json={"query": "science"}, headers=AUTH).status_code == 200
    rows = c.get("/search-history", headers=AUTH).json()["items"]
    assert len(rows) == 1 and rows[0]["query"] == "science"
    for query in ["", "x" * 201, {"not": "text"}]:
        assert c.post("/search-history", json={"query": query}, headers=AUTH).status_code == 400
    assert c.delete("/search-history", headers=AUTH).status_code == 200
    assert c.get("/search-history", headers=AUTH).json()["items"] == []


def test_newest_sort_is_forwarded(client, monkeypatch):
    c, main = client
    calls = []
    def search(query, limit, order):
        calls.append((query, limit, order))
        return []
    monkeypatch.setattr(main.catalog, "search", search)
    assert c.get("/search", params={"q": "science", "order": "newest"}, headers=AUTH).status_code == 200
    assert calls == [("science", 30, "newest")]


def test_server_suggestions_use_history_and_cached_upstream(client):
    c, main = client
    main.search_history.record("science for kids")
    main.search_hints.fetch = lambda q: ["science experiments", "SCIENCE FOR KIDS"]
    assert c.get("/suggestions", params={"q": "science"}, headers=AUTH).json()["suggestions"] == [
        "science for kids", "science experiments"]


def test_popular_interests_requires_recent_dates(client, monkeypatch):
    c, main = client
    now = int(__import__("time").time() * 1000)
    monkeypatch.setattr(main.feeds, "feed", lambda: {"items": [
        {"url": "old", "views": 9999999, "uploadedEpochMs": now - 40 * 86400000},
        {"url": "missing", "views": 99999999},
        {"url": "recent", "views": 1000, "uploadedEpochMs": now - 86400000},
        {"url": "new-popular", "views": 5000, "uploadedEpochMs": now - 86400000},
    ]})
    assert [v["url"] for v in c.get("/popular-interests", headers=AUTH).json()["results"]] == ["new-popular", "recent"]


def test_upload_date_cache_survives_memory_reset(tmp_path, monkeypatch):
    from bipplay_server import catalog
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    catalog._date_state.update(pause_until=0.0, misses=0, day="", used=0)
    catalog._date_mem.clear()
    calls = []
    class Response:
        def __enter__(self): return self
        def __exit__(self, *args): pass
        def read(self, size): return b'{"uploadDate":"2024-01-31T00:00:00Z"}'
    def fetch(*args, **kwargs):
        calls.append(1)
        return Response()
    monkeypatch.setattr(catalog.urllib.request, "urlopen", fetch)
    url = "https://www.youtube.com/watch?v=abcdefghijk"
    assert catalog._exact_upload_date(url) == 1706659200000
    catalog._date_mem.clear()  # memory reset: the date must come back from SQLite
    assert catalog._exact_upload_date(url) == 1706659200000
    assert len(calls) == 1


def test_rate_limit_pauses_further_metadata_requests(tmp_path, monkeypatch):
    from bipplay_server import catalog
    from urllib.error import HTTPError
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    catalog._date_state.update(pause_until=0.0, misses=0, day="", used=0)
    catalog._date_mem.clear()
    calls = []
    def fetch(*args, **kwargs):
        calls.append(1)
        raise HTTPError("https://www.youtube.com", 429, "rate limited", {}, None)
    monkeypatch.setattr(catalog.urllib.request, "urlopen", fetch)
    assert catalog._exact_upload_date("https://www.youtube.com/watch?v=abcdefghijk") is None
    assert catalog._exact_upload_date("https://www.youtube.com/watch?v=lmnopqrstuv") is None
    assert len(calls) == 1


def test_related_falls_back_to_matching_feed_and_excludes_current(client, monkeypatch):
    c, main = client
    current = {"url": "https://www.youtube.com/watch?v=abcdefghijk", "title": "Daily local news", "uploader": "News channel"}
    other = {"url": "https://www.youtube.com/watch?v=lmnopqrstuv", "title": "Latest report", "uploader": "News channel"}
    monkeypatch.setattr(main.catalog, "search", lambda *args: [current])
    monkeypatch.setattr(main.catalog, "enrich_dates", lambda values, **kw: values)
    monkeypatch.setattr(main.feeds, "feed", lambda: {"items": [current, other]})
    result = c.get("/related", params={**{k: current[k] for k in ("url", "title", "uploader")}}, headers=AUTH)
    assert result.status_code == 200
    assert [v["url"] for v in result.json()["results"]] == [other["url"]]


def _reset_dates(catalog):
    catalog._date_state.update(pause_until=0.0, misses=0, day="", used=0)
    catalog._date_mem.clear()


def test_date_lookups_never_flush_cached_searches(tmp_path, monkeypatch):
    from bipplay_server import catalog
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    _reset_dates(catalog)
    catalog._cache.clear()
    catalog._cached("s:relevance:30:lofi", lambda: ["cached search"])
    pages = {}
    for i in range(400):
        url = f"https://www.youtube.com/watch?v=v{i:010d}"
        pages[url] = '{"uploadDate":"2024-01-31T00:00:00Z"}'
    for url in list(pages)[:50]:
        catalog._exact_upload_date(url, fetch_page=lambda u: pages[u])
    # Dates live in their own cache: the search is still cached, nothing was flushed.
    assert catalog._cached("s:relevance:30:lofi", lambda: ["recomputed"]) == ["cached search"]
    # The shared cache drops only its oldest entries when full.
    for i in range(catalog.CACHE_MAX + 5):
        catalog._cached(f"k{i}", lambda: i)
    assert len(catalog._cache) == catalog.CACHE_MAX and "k0" not in catalog._cache


def test_bot_check_page_pauses_lookups(tmp_path, monkeypatch):
    from bipplay_server import catalog
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    _reset_dates(catalog)
    calls = []

    def bot_wall(url):
        calls.append(url)
        return "<html>Sign in to confirm you're not a bot</html>"
    assert catalog._exact_upload_date("https://www.youtube.com/watch?v=aaaaaaaaaaa", bot_wall) is None
    assert catalog._exact_upload_date("https://www.youtube.com/watch?v=bbbbbbbbbbb", bot_wall) is None
    assert len(calls) == 1 and catalog.date_lookup_status()["pausedForS"] > 0


def test_quiet_block_and_daily_budget(tmp_path, monkeypatch):
    from bipplay_server import catalog
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    _reset_dates(catalog)
    no_date = lambda url: "<html>no metadata here</html>"  # noqa: E731
    for i in range(5):
        catalog._exact_upload_date(f"https://www.youtube.com/watch?v=q{i:010d}", no_date)
    assert catalog.date_lookup_status()["pausedForS"] > 0   # 5 misses in a row = quiet block
    _reset_dates(catalog)
    monkeypatch.setattr(catalog, "DATE_DAILY_BUDGET", 3)
    calls = []
    page = lambda url: calls.append(url) or '{"uploadDate":"2024-01-31T00:00:00Z"}'  # noqa: E731
    for i in range(6):
        catalog._exact_upload_date(f"https://www.youtube.com/watch?v=b{i:010d}", page)
    assert len(calls) == 3


def test_enrich_limits_lookups_and_formats_dates(tmp_path, monkeypatch):
    from bipplay_server import catalog
    monkeypatch.setenv("BIPPLAY_DATA", str(tmp_path))
    _reset_dates(catalog)
    calls = []
    page = lambda url: calls.append(url) or '{"uploadDate":"2024-01-31T00:00:00Z"}'  # noqa: E731
    videos = [{"url": f"https://www.youtube.com/watch?v=e{i:010d}"} for i in range(20)]
    videos.append({"url": "https://www.youtube.com/watch?v=rawdate0000", "uploadedText": "20261117"})
    out = catalog.enrich_dates(videos, limit=4, wait_s=5, fetch_page=page)
    assert len(calls) == 4
    assert sum(1 for v in out if v.get("uploadedEpochMs")) == 4
    assert out[-1]["uploadedText"] == "2026-11-17"
    # Known dates come back without any new page load.
    again = catalog.enrich_dates(videos[:4], limit=0, fetch_page=page)
    assert len(calls) == 4 and all(v.get("uploadedEpochMs") for v in again)


def test_suggestions_have_their_own_rate_limit(client, monkeypatch):
    c, main = client
    monkeypatch.setattr(main.search_hints, "suggest", lambda q: ["x"])
    monkeypatch.setattr(main.rate_limit, "per_min", 2)
    monkeypatch.setattr(main.suggest_limit, "per_min", 1000)
    main.rate_limit.recent.clear(); main.suggest_limit.recent.clear()
    for _ in range(20):
        assert c.get("/suggestions", params={"q": "lo"}, headers=AUTH).status_code == 200
    # Typing did not use the playback/search budget.
    assert len(main.rate_limit.recent) == 0


def test_crash_reports_reach_the_server_and_only_the_newest_stay(client):
    c, main = client
    text = "BipPlay 0.23.1 · Android 15 (API 35) · Google Pixel\nTime: x\n\njava.lang.IllegalStateException: boom\n\tat a.b(c.kt:1)"
    r = c.post("/crash-report", headers=AUTH, json={"text": text, "device": "Kitchen TV", "app": "BipPlay TV"})
    assert r.status_code == 200
    got = c.get("/crash-reports", headers=AUTH).json()["reports"]
    assert got[0]["device"] == "Kitchen TV"
    assert got[0]["first"].startswith("BipPlay 0.23.1")
    assert "text" not in got[0]  # the list is summary lines only
    assert c.post("/crash-report", headers=AUTH, json={"text": "  "}).status_code == 400
    assert c.post("/crash-report", json={"text": text}).status_code == 401
    assert c.post("/crash-report", headers=AUTH, content=b"x" * (65 * 1024)).status_code == 413
    for i in range(main.crashes.MAX_KEPT + 5):
        main.crash_box.save({"text": f"crash {i}"}, "phone")
    assert len(main.crash_box._files()) == main.crashes.MAX_KEPT
    assert main.crash_box.recent(1)[0]["first"] == f"crash {main.crashes.MAX_KEPT + 4}"
