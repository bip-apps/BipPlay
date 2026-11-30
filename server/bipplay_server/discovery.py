"""Private household search history and cached server-side completion hints."""
from __future__ import annotations

import json
import os
import sqlite3
import threading
import time
from contextlib import closing
from urllib.parse import urlencode
from urllib.request import Request, urlopen


class SearchHistory:
    def __init__(self, path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        self.path = path
        self.lock = threading.Lock()
        with closing(sqlite3.connect(path)) as db:
            db.execute("CREATE TABLE IF NOT EXISTS searches (key TEXT PRIMARY KEY, query TEXT NOT NULL, at INTEGER NOT NULL)")
            db.commit()

    def record(self, query):
        query = str(query).strip()
        if not query or len(query) > 200:
            raise ValueError("query must contain 1 to 200 characters")
        with self.lock, closing(sqlite3.connect(self.path)) as db:
            db.execute("INSERT INTO searches VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET query=excluded.query, at=excluded.at",
                       (query.casefold(), query, time.time_ns() // 1_000_000))
            db.execute("DELETE FROM searches WHERE key NOT IN (SELECT key FROM searches ORDER BY at DESC, key LIMIT 100)")
            db.commit()

    def list(self, query=""):
        with closing(sqlite3.connect(self.path)) as db:
            rows = db.execute("SELECT query, at FROM searches ORDER BY at DESC, key").fetchall()
        return [{"query": q, "searchedAt": at} for q, at in rows if query.casefold() in q.casefold()]

    def clear(self):
        with self.lock, closing(sqlite3.connect(self.path)) as db:
            db.execute("DELETE FROM searches")
            db.commit()


class Suggestions:
    def __init__(self, history, fetch=None):
        self.history = history
        self.fetch = fetch or self._fetch
        self.lock = threading.Lock()
        self.cache = {}

    @staticmethod
    def _fetch(query):
        # Fixed upstream, no client-supplied URLs and no personal identifiers.
        url = "https://suggestqueries.google.com/complete/search?" + urlencode({"client": "firefox", "ds": "yt", "q": query})
        with urlopen(Request(url, headers={"User-Agent": "BipPlay/1.0"}), timeout=6) as response:
            body = response.read(128_001)
        if len(body) > 128_000:
            raise ValueError("completion response too large")
        values = json.loads(body)[1]
        return [s for s in values if isinstance(s, str) and 0 < len(s) <= 200][:10]

    def suggest(self, query):
        query = query.strip()
        if len(query) > 200:
            raise ValueError("query too long")
        local = [s["query"] for s in self.history.list(query)]
        if not query:
            return local[:10]
        key = query.casefold()
        now = time.monotonic()
        with self.lock:
            hit = self.cache.get(key)
        if hit and now - hit[0] < (600 if hit[1] else 15):
            online = hit[1]
        else:
            try:
                online = self.fetch(query)
            except Exception:
                online = []  # history and normal search remain usable offline
            with self.lock:
                if len(self.cache) >= 256:
                    self.cache.pop(next(iter(self.cache)))
                self.cache[key] = (now, online)
        seen, out = set(), []
        for item in local + online:
            k = item.casefold()
            if k not in seen:
                seen.add(k)
                out.append(item)
        return out[:10]
