"""BipPlay home server.

Endpoints (all require ``Authorization: Bearer <BIPPLAY_TOKEN>``):
  GET  /health          quick liveness + yt-dlp version
  GET  /health/deep     runs a real extraction to prove YouTube still works
  GET  /extract?url=..  stream URLs for one video (backup engine)
  POST /sync            merge this device's subscriptions/history, returns merged state
  GET  /search?q=..     search results (backup for the app's search)
  GET  /list?url=..     videos of a channel or playlist (backup)
  GET  /clients         current YouTube app versions for the app's own engine
  GET  /rules           the signed engine rules pack for the app's own engine (data only; checked daily)
  POST /profile         the phone's interests ("For you"); triggers a feed rebuild
  GET  /feed            the prepared "For you" feed (?refresh=true asks for a rebuild)
  POST /events          recommendations shown / opened, watch time (ranker, Kids limits)
  GET  /profiles        family profiles; POST/DELETE need the parent PIN once one is set
  GET  /kid-status      time left / bedtime for a kid profile
  GET  /continue        resume unfinished episodes / next episodes (series autopilot)
  GET  /next-episode    the episode after ?title= (played automatically when one ends)
  POST /remote/poll     a TV waits for commands and reports what it plays (long-poll)
  GET  /remote/devices  online TVs;  POST /remote/command  play on TV, keys, seek, text
  POST /engine-report   phones / TVs report engine outcomes and stalls
  GET  /engine-health   household engine health + the order to try engines in
  GET  /metrics         Prometheus metrics (separate read-only BIPPLAY_METRICS_TOKEN)
  GET  /prefetch        instant play: videos downloaded overnight; POST /prefetch/run fills it now
  GET  /report?days=7   weekly family report (parent PIN once one is set)
  GET  /media/{id}/{f}  a downloaded file (signed, time-limited link from /extract; no token)
  POST /pair/code       one-time code for connecting another device (shown as a QR code)
  POST /pair            (no token) trades a valid code for the token;  GET /pair  the QR's web page
  POST /invites, GET /invites, DELETE /invites/{id}   family invites (parent PIN); POST answers the
                        app link (bipplay://invite?..., shown as a QR code) and the family page link if set
  POST /invites/redeem  (no token) an invite's code -> the token and the invited profile, once
  GET  /invites/page/{code}[/app]   for the public family page only (BIPPLAY_INVITE_PAGE_TOKEN)
  POST /invites/internal  the BipPic server makes the video half of a circle invite (same token, private
                        network only: refused when it came through any proxy)
  GET  /ours, /ours/v/{id}  "Our videos": the family's own videos from BipPic (family token; kids get the kids
                        set); /ours/picture|media/{id} signed, expiring links (ours.py, BIPPLAY_BIPPIC_URL)
  Circles (public apps only, BIPPLAY_CIRCLES=1; absent otherwise): GET /circles, /circles/friends...,
                        /circles/links, /circles/shares, /circles/stop-all (family token); POST
                        /circles/friends/join and /friend/... (a friend's own key); /s/<token> (public link page)
  Header X-BipPlay-Profile selects the profile (default "home", the original data).
"""

from __future__ import annotations

from pathlib import Path
import secrets
import asyncio
import hmac
import json
import logging
import os
import subprocess
import sys
import threading
import time
import urllib.request
from collections import deque
from concurrent.futures import ThreadPoolExecutor
import itertools

import yt_dlp
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, PlainTextResponse

from . import catalog, crashes, kidsafe
from . import circles as circles_policy
from .safety import HELD, NO, OK, KidsSafety, level_of
from . import sources_safety
from .themes import watch_themes
from .family import HOME, Household, allowed_channel, filter_for_kid, kid_channels, kid_status, learning_stars
from .series import SeriesFinder, parse_episode
from .remote import POLL_WAIT_S, RemoteHub, clean_command
from .health import EngineHealth, Metrics, categorize, resident_bytes
from .prefetch import PrefetchCache, Prefetcher, download, parse_hours, video_id
from .prefetch import enabled_from_env as prefetch_enabled_from_env
from .cache_policy import profile_candidates, playback_states, finished_for_cleanup
from .pairing import PAGE as PAIR_PAGE, PairingCodes, pretty as pretty_code
from .invites import Invites, app_link as invite_app_link, circle_code, fingerprint as tls_fingerprint
from .invites import pin_applies
from .ours import BipPicLink, is_ours, ours_router
from .report import household_report
from .crashes import CrashBox
from .ml import Embedder
from .recommend import FeedService, JsonFile
from .extract import BadRequest, Extractor
from .rules import DEFAULT_URL as RULES_DEFAULT_URL, RuleStore

log = logging.getLogger("bipplay")
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

TOKEN = os.environ.get("BIPPLAY_TOKEN", "")
DATA_DIR = os.environ.get("BIPPLAY_DATA", "/data")
AUTO_UPDATE = os.environ.get("BIPPLAY_AUTO_UPDATE", "true").lower() == "true"
MAX_BODY = 5 * 1024 * 1024
RATE_LIMIT_PER_MIN = int(os.environ.get("BIPPLAY_RATE_LIMIT", "60"))
HEALTH_VIDEO = "https://www.youtube.com/watch?v=jNQXAC9IVRw"  # "Me at the zoo"
# Prometheus scrapes with this token only: it can read /metrics and nothing else.
METRICS_TOKEN = os.environ.get("BIPPLAY_METRICS_TOKEN", "")
PROBE_ENABLED = os.environ.get("BIPPLAY_PROBE", "true").lower() == "true"
PROBE_MINUTES = max(5.0, float(os.environ.get("BIPPLAY_PROBE_MINUTES", "30")))
STARTED_AT = time.time()
# Instant play: overnight downloads of what the household will likely watch next.
PREFETCH_ENABLED = prefetch_enabled_from_env()  # BIPPLAY_PREFETCH, or prefetch.PREFETCH_DEFAULT when unset
PREFETCH_GB = float(os.environ.get("BIPPLAY_PREFETCH_GB", "8"))
PREFETCH_MIN_FREE_GB = float(os.environ.get("BIPPLAY_PREFETCH_MIN_FREE_GB", "20"))
PREFETCH_HOURS = parse_hours(os.environ.get("BIPPLAY_PREFETCH_HOURS", "2-6"))
PREFETCH_HEIGHT = int(os.environ.get("BIPPLAY_PREFETCH_HEIGHT", "1080"))
# A second, smaller copy of each home video for phones on a slow link away from home (0 = off).
PREFETCH_LOW_HEIGHT = int(os.environ.get("BIPPLAY_PREFETCH_LOW_HEIGHT", "720"))
PREFETCH_MAX_PER_NIGHT = int(os.environ.get("BIPPLAY_PREFETCH_MAX_PER_NIGHT", "12"))
PREFETCH_FEED_PER_PROFILE = int(os.environ.get("BIPPLAY_PREFETCH_FEED", "0"))
# Engine rules for the apps' own engine: a signed data file, fetched once a day (docs/ENGINES.md).
RULES_ENABLED = os.environ.get("BIPPLAY_RULES", "true").lower() == "true"
RULES_URL = os.environ.get("BIPPLAY_RULES_URL", RULES_DEFAULT_URL)

if len(TOKEN) < 24:
    sys.exit("BIPPLAY_TOKEN must be set to a random secret of at least 24 characters")

app = FastAPI(title="BipPlay server", docs_url=None, redoc_url=None, openapi_url=None)
extractor = Extractor()
rule_store = RuleStore(os.path.join(DATA_DIR, "rules", "pack.json"), url=RULES_URL)
FEED_INTERVAL_MIN = float(os.environ.get("BIPPLAY_FEED_INTERVAL_MIN", "90"))
# Multilingual meaning model for "For you" (downloaded once into /data/models, ~220 MB).
ML_ENABLED = os.environ.get("BIPPLAY_ML", "true").lower() == "true"
embedder = Embedder(
    cache_path=os.path.join(DATA_DIR, "embeddings.npz"),
    model_dir=os.path.join(DATA_DIR, "models"),
    threads=int(os.environ.get("BIPPLAY_ML_THREADS", "2")),
) if ML_ENABLED else None
FEED_THREADS = os.environ.get("BIPPLAY_FEED_THREAD", "true").lower() == "true"


def _make_feeds(directory: str, load_state) -> FeedService:
    return FeedService(
        directory, load_state, catalog.search, catalog.listing,
        interval_min=FEED_INTERVAL_MIN, start_thread=FEED_THREADS, embedder=embedder,
        known_dates=catalog.known_dates, enrich_dates=catalog.enrich_dates,
    )


# Phone <-> TV handoff and remote control (live state in memory).
remote_hub = RemoteHub()

# Engine health autopilot (household-wide) + request metrics for Prometheus.
engine_health = EngineHealth(os.path.join(DATA_DIR, "engine-health.json"))
metrics = Metrics()
# Crash reports from the family's apps (newest 30, in /data/crashes).
crash_box = CrashBox(os.path.join(DATA_DIR, "crashes"))

# Instant play cache (files in /data/prefetch; links are signed with the app token).
prefetch_cache = PrefetchCache(os.path.join(DATA_DIR, "prefetch"), TOKEN,
                               budget_bytes=int(PREFETCH_GB * 1024 ** 3),
                               min_free_bytes=int(PREFETCH_MIN_FREE_GB * 1024 ** 3))


@app.middleware("http")
async def _count_requests(request: Request, call_next):
    started = time.perf_counter()
    status = 500
    try:
        response = await call_next(request)
        status = response.status_code
        return response
    finally:
        route = getattr(request.scope.get("route"), "path", None) or "unmatched"
        metrics.observe(request.method, route, status, time.perf_counter() - started)

# Series autopilot: finds next episodes (cached; searches only when the feed doesn't have it).
series_finder = SeriesFinder(lambda q, n: catalog.search(q, n))

# Family profiles: each one has its own sync data, feed, events and search history.
household = Household(DATA_DIR, _make_feeds)


class KidAlerts:
    """What a parent should know at once (a kid's search that was refused), for parents' phones."""

    def __init__(self, path: str):
        self.file = JsonFile(path)
        self.lock = threading.Lock()

    def add(self, profile: dict, kind: str, text: str, **extra) -> None:
        """kind: "blocked_search" (a refused search), "ask" (Ask a parent, extra: ask=<id>) or
        "doubtful_search" (most results need a parent: they were asked for at once)."""
        _push_parents(profile, kind, text, extra)
        with self.lock:
            items = self.file.load([])
            next_id = (items[-1]["id"] + 1) if items else 1
            items.append({"id": next_id, "at": int(time.time()), "kind": kind, "profile": profile.get("id"),
                          "name": profile.get("name"), "text": text[:200], **extra})
            self.file.save(items[-300:])

    def since(self, after: int) -> list[dict]:
        return [a for a in self.file.load([]) if a["id"] > after]


kid_alerts = KidAlerts(os.path.join(DATA_DIR, "kid_alerts.json"))

# Instant alerts on the parents' phones (optional): a topic on the home ntfy server
# (BIPPLAY_NTFY_URL, e.g. http://ntfy/<secret-topic>; BIPPLAY_NTFY_TOKEN if it needs one). Without
# it, the BipPlay app checks every 15 minutes.
NTFY_URL = os.environ.get("BIPPLAY_NTFY_URL", "").strip()


def _push_parents(profile: dict, kind: str, text: str, extra: dict) -> None:
    if not NTFY_URL:
        return
    name = profile.get("name") or "A kid"
    title, body = {
        "blocked_search": (f"{name} searched for something not for kids", f"“{text}”: blocked, nothing was shown."),
        "ask": (f"{name} asks to watch a video", f"“{text}”. Open BipPlay to allow it or say no."),
        "doubtful_search": (f"{name}'s search needs you", f"“{text}”: {extra.get('held', 'some')} videos wait for your OK"
                            + (f" (from {', '.join(extra.get('channels') or [])})" if extra.get("channels") else "")
                            + ". Open BipPlay to allow or say no."),
    }.get(kind, (f"{name}", text))

    def send() -> None:
        try:
            req = urllib.request.Request(NTFY_URL, data=body.encode("utf-8"), method="POST", headers={
                "Title": title.encode("utf-8").decode("latin-1", "ignore"), "Priority": "high", "Tags": "child",
                "Click": "bipplay://report", **({"Authorization": "Bearer " + os.environ["BIPPLAY_NTFY_TOKEN"]}
                                              if os.environ.get("BIPPLAY_NTFY_TOKEN") else {})})
            urllib.request.urlopen(req, timeout=5).close()
        except Exception as e:
            log.warning("parent push failed: %s", e)
    threading.Thread(target=send, daemon=True).start()


class KidSearchLog:
    """Each kid's searches and what came of them (for the parents' activity page)."""

    def __init__(self, path: str):
        self.file = JsonFile(path)
        self.lock = threading.Lock()

    def add(self, pid: str, q: str, outcome: str, shown: int = 0, held: int = 0, near: list[str] | None = None,
            sources: bool = False) -> None:
        """near: up to 3 titles of results near the line (shown with a note, held, or hidden for a
        weak reason), for the weekly report. sources: results from the legal sources (not YouTube)."""
        with self.lock:
            d = self.file.load({})
            items = d.setdefault(pid, [])
            now = int(time.time())
            last = items[-1] if items else None
            # The same search a moment ago (YouTube and the sources answer separately): one entry.
            if last and last.get("q") == q[:120] and now - int(last.get("at") or 0) <= 120 and \
                    "refused" not in (last.get("outcome"), outcome):
                rank = {"ok": 0, "near": 1, "doubtful": 2}
                if rank.get(outcome, 0) > rank.get(last.get("outcome"), 0):
                    last["outcome"] = outcome
                last["shown"] = int(last.get("shown") or 0) + shown
                last["held"] = int(last.get("held") or 0) + held
                if near:
                    last["near"] = list(dict.fromkeys((last.get("near") or []) + [str(t)[:120] for t in near]))[:3]
                if sources:
                    last["sources"] = True
                self.file.save(d)
                return
            entry = {"q": q[:120], "at": now, "outcome": outcome, "shown": shown, "held": held}
            if near:
                entry["near"] = [str(t)[:120] for t in near[:3]]
            if sources:
                entry["sources"] = True
            items.append(entry)
            d[pid] = items[-400:]
            self.file.save(d)

    def of(self, pid: str, since: float) -> list[dict]:
        return [x for x in self.file.load({}).get(pid, []) if x["at"] >= since]


kid_searches = KidSearchLog(os.path.join(DATA_DIR, "kid_searches.json"))


def _kids_watched_titles() -> list[str]:
    """Safe examples for the kids model: what kids watched from their own channels."""
    titles = []
    for p in household.registry.list():
        if p.get("kind") != "kid":
            continue
        try:
            prof, ctx = household.context(p["id"])
        except KeyError:
            continue
        for h in (ctx.store.load().get("history") or {}).values():
            if h.get("title") and allowed_channel(prof, h.get("uploader"), h.get("uploaderUrl")):
                titles.append(h["title"])
    return titles


# Kids safety that learns (meaning model + thumbnail check + parents' "Not OK" + channel trust).
kids_safety = KidsSafety(
    DATA_DIR, embedder=embedder,
    # Thumbnail check (CLIP): needs ~1 GB more memory; off unless the server has room (raise mem_limit first).
    clip=ML_ENABLED and os.environ.get("BIPPLAY_KIDS_THUMBNAILS", "false").lower() == "true",
    model_dir=os.path.join(DATA_DIR, "models"), positives=_kids_watched_titles,
)
_home_profile, _home = household.context(HOME)
# The original single-user objects are the "home" profile (kept as names for compatibility).
store, feeds, search_history, search_hints = _home.store, _home.feeds, _home.search_history, _home.hints


def require_token(request: Request) -> None:
    header = request.headers.get("authorization", "")
    supplied = header[7:] if header.lower().startswith("bearer ") else ""
    if not hmac.compare_digest(supplied.encode(), TOKEN.encode()):
        # Small delay slows down guessing.
        time.sleep(0.5)
        raise HTTPException(status_code=401, detail="unauthorized")


def who(request: Request):
    """The profile a request is for (header X-BipPlay-Profile, default "home")."""
    try:
        return household.context(request.headers.get("x-bipplay-profile") or HOME)
    except KeyError:
        raise HTTPException(status_code=404, detail="unknown profile")


def require_parent(request: Request) -> None:
    """Changing profiles needs a parent PIN once an adult profile has one."""
    if not household.registry.check_parent_pin(request.headers.get("x-bipplay-parent-pin")):
        time.sleep(0.5)
        raise HTTPException(status_code=403, detail="parent PIN required")


class RateLimiter:
    """Requests per minute for one group of endpoints. Groups are independent, so fast typing
    (suggestions) can never use up the budget that playback (/extract) and search need."""

    def __init__(self, per_min: int):
        self.per_min = per_min
        self.recent: deque = deque()
        self.lock = threading.Lock()

    def __call__(self) -> None:
        now = time.time()
        with self.lock:
            while self.recent and now - self.recent[0] > 60:
                self.recent.popleft()
            if len(self.recent) >= self.per_min:
                raise HTTPException(status_code=429, detail="slow down")
            self.recent.append(now)


rate_limit = RateLimiter(RATE_LIMIT_PER_MIN)  # extract / search / lists / related
suggest_limit = RateLimiter(int(os.environ.get("BIPPLAY_SUGGEST_RATE_LIMIT", "120")))  # typing hints
remote_limit = RateLimiter(int(os.environ.get("BIPPLAY_REMOTE_RATE_LIMIT", "240")))  # phone remote buttons
pair_limit = RateLimiter(10)  # code tries (no token there): slow on purpose
pairing = PairingCodes(os.path.join(DATA_DIR, "pair-codes.json"))


# --------------------------------------------------------------------------- QR pairing

@app.post("/pair/code", dependencies=[Depends(require_token), Depends(suggest_limit), Depends(require_parent)])
def pair_code():
    """A one-time code (10 min) for another device; the app shows it as a QR code."""
    code, ttl = pairing.create()
    # Home Wi-Fi address (TVs without Tailscale type it with the code); optional.
    return {"code": code, "display": pretty_code(code), "expiresInS": ttl,
            "lan": os.environ.get("BIPPLAY_LAN_ADDRESS") or None}


@app.post("/pair", dependencies=[Depends(pair_limit)])
async def pair_redeem(request: Request):
    """No token: a valid code is the permission. Answers with the token, once."""
    body = await request.body()
    try:
        code = json.loads(body or b"{}").get("code") if len(body) < 1000 else None
    except (json.JSONDecodeError, AttributeError):
        code = None
    ok = await asyncio.to_thread(pairing.redeem, code if isinstance(code, str) else None)
    if not ok:
        await asyncio.sleep(1.0)
        raise HTTPException(status_code=403, detail="This code is wrong or expired. Ask for a new QR code.")
    log.info("a device was connected with a pairing code")
    return {"token": TOKEN}


# --------------------------------------------------------------------------- family invites

invites = Invites(os.path.join(DATA_DIR, "invites.json"))
INVITE_PAGE_URL = os.environ.get("BIPPLAY_INVITE_PAGE_URL", "").rstrip("/")      # e.g. https://photos.example.org
INVITE_PAGE_TOKEN = os.environ.get("BIPPLAY_INVITE_PAGE_TOKEN", "")
# "Home Wi-Fi only" server (own certificate, no domain): its SHA-256 fingerprint, put in invite links
# as &fp= so the new phone trusts exactly this certificate. A malformed value is ignored (and logged).
_TLS_FP_RAW = os.environ.get("BIPPLAY_TLS_FINGERPRINT", "").strip()
TLS_FINGERPRINT = tls_fingerprint(_TLS_FP_RAW)
if _TLS_FP_RAW and TLS_FINGERPRINT is None:
    log.error("BIPPLAY_TLS_FINGERPRINT is not a SHA-256 fingerprint (64 hex characters): ignored")


def _circle_ready() -> bool:
    """Circle invites (photos + videos in one QR code) need the family page and its token."""
    return bool(INVITE_PAGE_URL and len(INVITE_PAGE_TOKEN) >= 32)


def _invite_links(code: str, profile: dict, server: str) -> tuple[str, str | None]:
    """(app link, family page link or None). The app link always works: scanned as a QR code or opened."""
    lan = os.environ.get("BIPPLAY_LAN_ADDRESS") or None
    link = invite_app_link(code, server, kind=profile.get("kind") or "adult", name=profile.get("name") or "",
                           age=(profile.get("kids") or {}).get("age"), lan=lan, fp=TLS_FINGERPRINT)
    return link, (f"{INVITE_PAGE_URL}/join/bipplay/{code}" if INVITE_PAGE_URL else None)


@app.post("/invites", dependencies=[Depends(require_token), Depends(suggest_limit), Depends(require_parent)])
async def create_invite(request: Request, who_=Depends(who)):
    """A parent invites someone: {"profile": id} (existing) or {"name", "kind", "kids": {...}} (new),
    plus "server" (this server's address as the parent's phone knows it). Answers with the links:
    "app_link" (bipplay://invite?..., always; the parent shows it as a QR code), "page_url" (the family
    page, only when BIPPLAY_INVITE_PAGE_URL is set) and "url" (what to send: the page, else the app link).
    "photos": true (Also invite to photos) makes a circle invite: "url" / "qr_link" are then BipPic's photo
    invite page, which also offers BipPlay (see invites.py); "circle": true says so."""
    if who_[0].get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    body = await request.body()
    if len(body) > 16 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        if not isinstance(data, dict):
            raise ValueError("object expected")
        server = str(data.get("server") or "").rstrip("/")
        if not server.startswith("https://") or len(server) > 200:
            raise ValueError("server must be this server's https:// address")
        if data.get("profile"):
            profile = household.registry.get(str(data["profile"]))
            if profile is None:
                raise ValueError("unknown profile")
            profile = household.registry.public(profile)
        else:
            profile = household.registry.upsert({k: data[k] for k in ("name", "kind", "kids", "languages", "color", "avatar")
                                                 if k in data})
            household.context(profile["id"])
    except (json.JSONDecodeError, ValueError, TypeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    if data.get("photos") is True:
        if not _circle_ready():
            raise HTTPException(status_code=409, detail="Photos invites need the family page (BIPPLAY_INVITE_PAGE_URL and its token)")
        photo_code = secrets.token_urlsafe(18)
        code, entry = invites.create(profile, who_[0].get("name") or "A parent", server,
                                     code=circle_code(INVITE_PAGE_TOKEN, photo_code), photos=True)
        link, _ = _invite_links(code, profile, server)
        page = f"{INVITE_PAGE_URL}/join/{photo_code}"
        # The BipPic server on the same machine with its own certificate ("Home Wi-Fi only"): the same pin.
        qr = page + (f"#fp={TLS_FINGERPRINT}" if TLS_FINGERPRINT and pin_applies(INVITE_PAGE_URL) else "")
        return {"url": page, "app_link": link, "page_url": page, "qr_link": qr, "circle": True,
                "invite": entry, "profile": profile}
    code, entry = invites.create(profile, who_[0].get("name") or "A parent", server)
    link, page = _invite_links(code, profile, server)
    return {"url": page or link, "app_link": link, "page_url": page, "invite": entry, "profile": profile,
            "circle": False}


@app.get("/invites", dependencies=[Depends(require_token), Depends(require_parent)])
def list_invites(who_=Depends(who)):
    if who_[0].get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    return {"items": invites.list()}


@app.delete("/invites/{invite_id}", dependencies=[Depends(require_token), Depends(require_parent)])
def revoke_invite(invite_id: str, who_=Depends(who)):
    if who_[0].get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    return {"ok": invites.revoke(invite_id)}


@app.post("/invites/redeem", dependencies=[Depends(pair_limit)])
async def redeem_invite(request: Request):
    """No token: the invite's code is the permission. Once: the token and the invited profile."""
    try:
        code = (json.loads(await request.body() or b"{}") or {}).get("code")
    except (json.JSONDecodeError, AttributeError):
        raise HTTPException(status_code=400, detail="invalid json")
    entry = await asyncio.to_thread(invites.redeem, code if isinstance(code, str) else None)
    if entry is None:
        await asyncio.sleep(1.0)
        raise HTTPException(status_code=403, detail="This invite is used or expired. Ask for a new one.")
    profile = household.registry.get(entry["profile"])
    log.info("invite used (%s)", entry["profile"])
    return {"token": TOKEN, "profile": household.registry.public(profile) if profile else None,
            "lan": os.environ.get("BIPPLAY_LAN_ADDRESS") or None}


def _invite_page_auth(request: Request) -> None:
    """Only the public family page's server (its own token, never the app token)."""
    supplied = request.headers.get("x-bipplay-invite-page", "")
    if not INVITE_PAGE_TOKEN or not hmac.compare_digest(supplied.encode(), INVITE_PAGE_TOKEN.encode()):
        raise HTTPException(status_code=404, detail="not found")


@app.get("/share", dependencies=[Depends(require_token)])
def share_links():
    """What "Share with a friend" sends: the family page's public download page (the apps with no link
    to this home), or null when the family page isn't set up."""
    # circle: the parent's invite can offer "Also invite to photos" (BipPic's page is linked).
    return {"friends": f"{INVITE_PAGE_URL}/family/get" if INVITE_PAGE_URL else None, "circle": _circle_ready()}


@app.get("/invites/page/{code}", dependencies=[Depends(_invite_page_auth), Depends(pair_limit)])
def invite_page_info(code: str):
    """What the family page shows: who is invited, by whom, until when, and where to connect."""
    entry = invites.find(code)
    if entry is None:
        raise HTTPException(status_code=404, detail="This invite is used or expired. Ask for a new one.")
    profile = household.registry.get(entry["profile"]) or {}
    link, _ = _invite_links(code, {"kind": profile.get("kind") or entry["kind"], "name": entry["name"],
                                   "kids": profile.get("kids")}, entry.get("server") or "")
    return {"name": entry["name"], "kind": profile.get("kind") or entry["kind"],
            "age": (profile.get("kids") or {}).get("age"), "by": entry["by"], "expiresAt": entry["expiresAt"],
            "server": entry.get("server"), "lan": os.environ.get("BIPPLAY_LAN_ADDRESS") or None,
            "fp": TLS_FINGERPRINT, "app_link": link, "photos": bool(entry.get("photos"))}


# Headers a proxy adds (Tailscale serve, the Wi-Fi proxy, a tunnel). The BipPic server calls straight over
# the private Docker network, so a request carrying one of these did not come from there: refused.
_PROXY_HEADERS = ("x-forwarded-for", "x-forwarded-proto", "x-forwarded-host", "x-real-ip", "forwarded",
                  "cf-connecting-ip", "tailscale-user-login")


def _internal_only(request: Request) -> None:
    _invite_page_auth(request)
    if not _circle_ready() or any(h in request.headers for h in _PROXY_HEADERS):
        raise HTTPException(status_code=404, detail="not found")


@app.post("/invites/internal", dependencies=[Depends(_internal_only), Depends(pair_limit)])
async def internal_invite(request: Request):
    """The video half of a circle invite made in BipPic ("Photos and videos"): {"code" (worked out from the
    photo code, invites.circle_code), "name", "kind": adult|kid, "age" (kids, 3-17), "by"}. Uses the
    profile with that name and kind, or makes it. Answers the app link, like POST /invites."""
    body = await request.body()
    if len(body) > 4 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        if not isinstance(data, dict):
            raise ValueError("object expected")
        code, name = str(data.get("code") or ""), str(data.get("name") or "").strip()[:40]
        kind, age = data.get("kind"), data.get("age")
        if not (16 <= len(code) <= 64 and all(c.isascii() and (c.isalnum() or c in "-_") for c in code)):
            raise ValueError("bad code")
        if not name or kind not in ("adult", "kid"):
            raise ValueError("name and kind (adult or kid) are needed")
        if age is not None and not (isinstance(age, int) and not isinstance(age, bool) and 3 <= age <= 17):
            raise ValueError("age must be 3 to 17")
    except (json.JSONDecodeError, ValueError, TypeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    # Where the new phone connects: this server's own address, or the one the parents' phones use.
    server = os.environ.get("BIPPLAY_PUBLIC_URL", "").strip().rstrip("/") or invites.last_server()
    if not server.startswith("https://"):
        raise HTTPException(status_code=409, detail="BipPlay doesn't know its own address yet: set BIPPLAY_PUBLIC_URL "
                                                    "on its server, or make one invite from the BipPlay app first")
    same = [p for p in household.registry.list()
            if (p.get("name") or "").strip().lower() == name.lower() and p.get("kind") == kind]
    if same:
        profile = same[0]
    else:
        profile = household.registry.upsert({"name": name, "kind": kind, **({"kids": {"age": age}} if kind == "kid" else {})})
        household.context(profile["id"])
    try:
        code, entry = invites.create(profile, str(data.get("by") or "Your family")[:40], server, code=code)
    except ValueError as e:
        raise HTTPException(status_code=409, detail=str(e))
    link, _ = _invite_links(code, profile, server)
    log.info("circle invite made by the photo server (%s)", profile["id"])
    return {"app_link": link, "expiresAt": entry["expiresAt"], "profile": profile["id"]}


@app.get("/invites/page/{code}/app", dependencies=[Depends(_invite_page_auth), Depends(rate_limit)])
def invite_page_app(code: str):
    """The phone app, for the family page's "Download BipPlay" (valid invites only)."""
    if invites.find(code) is None:
        raise HTTPException(status_code=404, detail="This invite is used or expired. Ask for a new one.")
    _, apk = _update_files("phone")
    if not os.path.isfile(apk):
        raise HTTPException(status_code=503, detail="The app isn't on the home server yet. Ask the family admin.")
    return FileResponse(apk, media_type="application/vnd.android.package-archive", filename="BipPlay.apk")


# --------------------------------------------------------------------------- circles (public apps only)
# Family / Friends / Others (circles.py). Off unless BIPPLAY_CIRCLES=1 (or the build's default): then there
# are no /circles, /friend or /s/ routes, no friend role and no circles.db at all; the family is unchanged.

CIRCLES = circles_policy.circles_enabled(os.environ)
if CIRCLES:
    from .friends import Deps as _CircleDeps, friends_router
    from .share_gateway import share_router

    def _outside_url(hint: str) -> str:
        """This server's address as outsiders reach it: BIPPLAY_PUBLIC_URL, else the address the phone uses."""
        return os.environ.get("BIPPLAY_PUBLIC_URL", "").strip() or (hint or "").strip()

    circles_store = circles_policy.Store(os.path.join(DATA_DIR, "circles.db"))
    _circle_deps = _CircleDeps(
        require_token=require_token, who=who, require_parent=require_parent, limit=suggest_limit,
        join_limit=RateLimiter(10), page_limit=RateLimiter(60), friend_limit=RateLimiter(240),
        public_url=_outside_url,
        fingerprint=TLS_FINGERPRINT,
        copy=lambda url: prefetch_cache.payload(url) if PREFETCH_ENABLED else None,
    )
    app.include_router(friends_router(circles_store, _circle_deps))
    app.include_router(share_router(circles_store, _circle_deps))
    log.info("circles are on (Friends and outside links)")


@app.get("/pair")
def pair_page():
    """Where the QR code leads when a camera app opens it in the browser: opens BipPlay."""
    return HTMLResponse(PAIR_PAGE, headers={"Cache-Control": "no-store", "Referrer-Policy": "no-referrer"})


# BipPlay version (same as the apps: VERSION at the repository root, copied next to this file).
VERSION = (Path(__file__).with_name("VERSION").read_text().strip()
           if Path(__file__).with_name("VERSION").exists() else "unknown")


@app.get("/health", dependencies=[Depends(require_token)])
def health():
    return {"ok": True, "version": VERSION, "engine": "yt-dlp", "engineVersion": yt_dlp.version.__version__,
            "uploadDates": catalog.date_lookup_status()}


@app.get("/health/deep", dependencies=[Depends(require_token), Depends(rate_limit)])
def health_deep():
    ok, seconds, error, streams = _probe_once()
    if ok:
        return {"ok": True, "streams": streams, "seconds": round(seconds, 1), "engineVersion": yt_dlp.version.__version__}
    return JSONResponse(status_code=503, content={"ok": False, "error": (error or "no playable streams")[:500]})


def _probe_once() -> tuple[bool, float, str | None, int]:
    """A real yt-dlp extraction of a known video; recorded for the engine autopilot."""
    started = time.time()
    try:
        data = extractor.extract(HEALTH_VIDEO)
        ok = any(s["kind"] in ("audio", "muxed") for s in data["streams"])
        error, streams = (None if ok else "no playable streams"), len(data["streams"])
    except Exception as e:  # report, don't crash
        ok, error, streams = False, str(e), 0
    engine_health.record_probe(ok, time.time() - started, error)
    return ok, time.time() - started, error, streams


@app.post("/engine-report", dependencies=[Depends(require_token), Depends(remote_limit)])
async def engine_report(request: Request):
    """Phones / TVs: engine outcomes (lookups ok / failed, stalls). Only engine, outcome, timings."""
    body = await request.body()
    if len(body) > 256 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        accepted = engine_health.report(data.get("events"), str(data.get("device") or "phone"))
    except (json.JSONDecodeError, ValueError, AttributeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    return {"accepted": accepted}


@app.post("/crash-report", dependencies=[Depends(require_token), Depends(remote_limit)])
async def crash_report(request: Request):
    """Phones / TVs: what the app saved when it closed unexpectedly (versions, device, stack trace)."""
    body = await request.body()
    if len(body) > 64 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        report = crash_box.save(data, str(data.get("device") or "phone") if isinstance(data, dict) else "phone")
    except (json.JSONDecodeError, ValueError, AttributeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    log.warning("app crash report %s from %s: %s", report["id"], report["device"], report["first"])
    return {"id": report["id"]}


@app.get("/crash-reports", dependencies=[Depends(require_token), Depends(require_parent)])
def crash_reports():
    """The newest crash reports (summary lines only), for whoever looks after the server."""
    return {"reports": crash_box.recent()}


@app.get("/engine-health", dependencies=[Depends(require_token)])
def engine_health_endpoint():
    """Household engine health: score + status per engine and the order to try them in."""
    return engine_health.summary()


@app.get("/metrics")
def prometheus_metrics(request: Request):
    """Prometheus text format. Needs BIPPLAY_METRICS_TOKEN (not the app token)."""
    if len(METRICS_TOKEN) < 24:
        raise HTTPException(status_code=404, detail="Not Found")
    header = request.headers.get("authorization", "")
    supplied = header[7:] if header.lower().startswith("bearer ") else ""
    if not hmac.compare_digest(supplied.encode(), METRICS_TOKEN.encode()):
        time.sleep(0.5)
        raise HTTPException(status_code=401, detail="unauthorized")
    dates = catalog.date_lookup_status()
    feed_at = (feeds.feed_file.load({"generatedAt": 0}) or {}).get("generatedAt") or 0
    gauges = [
        ("bipplay_up", "The server is running", {}, 1),
        ("bipplay_ytdlp_info", "yt-dlp version in use", {"version": yt_dlp.version.__version__}, 1),
        ("bipplay_uptime_seconds", "Seconds since the server started", {}, round(time.time() - STARTED_AT)),
        ("bipplay_process_resident_bytes", "Memory used by the server", {}, resident_bytes()),
        ("bipplay_tvs_online", "TVs reachable for Play on TV / remote", {}, len(remote_hub.list("tv"))),
        ("bipplay_profiles", "Family profiles", {}, len(household.registry.list())),
        ("bipplay_date_lookups_today", "Upload-date lookups used today", {}, dates["usedToday"]),
        ("bipplay_date_lookups_budget", "Daily upload-date lookup budget", {}, dates["dailyBudget"]),
        ("bipplay_date_lookups_paused_seconds", "Date lookups paused (YouTube pushed back)", {}, dates["pausedForS"]),
        ("bipplay_feed_age_seconds", "Age of the main profile's prepared feed", {},
         round(time.time() - feed_at / 1000) if feed_at else None),
    ]
    for r in _family_report(1)["profiles"]:
        gauges.append(("bipplay_watch_minutes_today", "Minutes watched today per profile",
                       {"profile": r["name"], "kind": r["kind"]}, r["totalMinutes"]))
    st, last = prefetch_cache.stats, prefetcher.last_run
    gauges += [
        ("bipplay_prefetch_bytes", "Instant play cache: bytes on disk", {}, prefetch_cache.used_bytes()),
        ("bipplay_prefetch_budget_bytes", "Instant play cache: size limit", {}, prefetch_cache.budget),
        ("bipplay_prefetch_videos", "Instant play cache: videos ready", {}, len(prefetch_cache.entries)),
        ("bipplay_prefetch_disk_free_bytes", "Free space on the server's disk", {}, prefetch_cache.disk_free()),
        ("bipplay_prefetch_hits_total", "Plays served from the home copy (since start)", {}, st["hits"]),
        ("bipplay_prefetch_misses_total", "Plays not in the cache (since start)", {}, st["misses"]),
        ("bipplay_prefetch_downloads_total", "Videos downloaded (since start)", {}, st["downloads"]),
        ("bipplay_prefetch_failures_total", "Failed downloads (since start)", {}, st["failures"]),
        ("bipplay_prefetch_evicted_total", "Videos removed to make room (since start)", {}, st["evicted"]),
        ("bipplay_prefetch_running", "A download run is going on", {}, int(prefetcher.running)),
        ("bipplay_prefetch_last_run_downloaded", "Videos downloaded in the last run", {}, last.get("downloaded")),
        ("bipplay_prefetch_last_run_timestamp_seconds", "When the last run finished", {}, last.get("finishedAt")),
    ]
    return PlainTextResponse(metrics.render(engine_health.summary(), gauges),
                             media_type="text/plain; version=0.0.4")


def _kid_gate(profile, ctx) -> None:
    """Bedtime / daily limit for kid profiles (403 with a friendly reason)."""
    status = kid_status(profile, ctx.feeds.events.load())
    if not status["allowed"]:
        raise HTTPException(status_code=403, detail=status["reason"])


@app.get("/extract", dependencies=[Depends(require_token), Depends(rate_limit)])
def extract(url: str, maxHeight: int = 0, who_=Depends(who)):
    profile, ctx = who_
    if profile.get("kind") == "kid":
        _kid_gate(profile, ctx)
    try:
        # Downloaded overnight: links to the home copy (starts at once). maxHeight: the
        # device's quality cap; a bigger home copy isn't used then (mobile data).
        data = (prefetch_cache.payload(url, maxHeight or None) if PREFETCH_ENABLED else None) \
            or extractor.extract(url)
    except BadRequest as e:
        raise HTTPException(status_code=400, detail=str(e))
    except yt_dlp.utils.DownloadError as e:
        log.warning("extraction failed: %s", e)
        raise HTTPException(status_code=502, detail=str(e)[:500])
    if profile.get("kind") == "kid":
        if data.get("ageLimit", 0) > 0 or kids_safety.blocked({**data, "url": data.get("url") or url}):
            raise HTTPException(status_code=403, detail="This video is not for kids.")
        # The kid's channels play; another video plays unless there is a reason to doubt it
        # (words, meaning model, thumbnail, channel trust). A doubtful one waits for a parent.
        if not allowed_channel(profile, data.get("uploader"), data.get("uploaderUrl")):
            verdict = kids_safety.play_verdict({**data, "url": data.get("url") or url}, level_of(profile), profile.get("id") or "")
            if verdict.decision == HELD:
                # Remembered so "Ask a parent" from the player only needs the link.
                _held_info[data.get("url") or url] = {k: data.get(k) for k in ("title", "uploader", "uploaderUrl", "thumbnail")}
                while len(_held_info) > 500:
                    _held_info.pop(next(iter(_held_info)))
                raise HTTPException(status_code=403, detail="Ask a parent to watch this one.",
                                    headers={"X-BipPlay-Kids": "ask"})
            if verdict.decision == NO:
                raise HTTPException(status_code=403, detail="This video is not for kids. Let's find another one!")
    return data


_held_info: dict[str, dict] = {}


# --------------------------------------------------------------------------- "Our videos" (ours.py)
# The family's own videos from its BipPic server, over the private Docker network with the token shared
# for circle invites. Off (nothing shown, no error) unless BIPPLAY_BIPPIC_URL is set, e.g. http://bippic:8790.
ours_link = BipPicLink(os.environ.get("BIPPLAY_BIPPIC_URL", ""), INVITE_PAGE_TOKEN)
app.include_router(ours_router(ours_link, TOKEN, require_token, who, _kid_gate))


def _run(fn, *args):
    try:
        return fn(*args)
    except BadRequest as e:
        raise HTTPException(status_code=400, detail=str(e))
    except yt_dlp.utils.DownloadError as e:
        log.warning("%s failed: %s", fn.__name__, e)
        raise HTTPException(status_code=502, detail=str(e)[:500])


@app.get("/search", dependencies=[Depends(require_token), Depends(rate_limit)])
def search(q: str, limit: int = 30, order: str = "relevance", held: int = 0, who_=Depends(who)):
    """held=1 (apps that know "Ask a parent"): a kid's results also list held-back videos, marked
    "held": true, after the others."""
    profile, _ = who_
    if profile.get("kind") == "kid":
        return {"results": catalog.enrich_dates(_kid_search(profile, q, limit, order, bool(held)), wait_s=2.0)}
    # "newest" is already sorted by YouTube (upload date); re-sorting around missing dates
    # would scramble it. Dates: known ones at once, a few lookups, never a long wait.
    results = _run(catalog.search, q, limit, order)
    return {"results": catalog.enrich_dates(results, wait_s=2.0)}


def _kid_search(profile: dict, q: str, limit: int, order: str, with_held: bool = False) -> list[dict]:
    """Kids search everything. Only a search for something clearly not for kids is refused (and
    tells a parent). The search runs as typed ("pink panther") and steered towards kids content
    ("pink panther for kids"), side by side; results: the kid's channels and everything with no
    reason to doubt it; held-back ones (Ask a parent) after them, only for apps that show them."""
    word = kidsafe.blocked_word(q)
    if word:
        kid_alerts.add(profile, "blocked_search", q.strip())
        kid_searches.add(profile.get("id") or "", q.strip(), "refused")
        kids_safety.label(q.strip(), 0, "search")
        log.info("kid search refused (%s)", profile.get("id"))
        raise HTTPException(status_code=403, detail="Let's search for something else!")
    steered = kidsafe.kid_query(q, profile.get("languages"))
    queries = [q] if steered == q else [q, steered]
    with ThreadPoolExecutor(max_workers=2) as pool:
        pages = list(pool.map(lambda x: _run(catalog.search, x, limit, order), queries))
    found, seen = [], set()
    for v in (x for pair in itertools.zip_longest(*pages) for x in pair if x):
        if v.get("url") not in seen:
            seen.add(v.get("url"))
            found.append(v)
    pid = profile.get("id") or ""
    mine = {v.get("url") for v in filter_for_kid(profile, found)
            if not kids_safety.blocked(v) and not kids_safety.denied_for(pid, v.get("url") or "")}
    others = [v for v in found if v.get("url") not in mine and not filter_for_kid(profile, [v])]
    verdicts = {v.get("url"): r for v, r in zip(others, kids_safety.kid_search_verdicts(q, others, level_of(profile), pid))}
    shown = [v for v in found if v.get("url") in mine or (v.get("url") in verdicts and verdicts[v.get("url")].decision == OK)]
    held_all = [v for v in others if verdicts[v.get("url")].decision == HELD]
    kid_searches.add(pid, q.strip(), "doubtful" if held_all and len(held_all) >= len(shown) else "ok",
                     len(shown), len(held_all), near=[str(v.get("title") or "") for v in held_all if v.get("title")][:3])
    if len(held_all) >= 3 and len(held_all) >= len(shown):
        _ask_parent_now(profile, q.strip(), held_all)
    held = [{**v, "held": True} for v in held_all] if with_held else []
    return (shown + held)[: max(limit, 1) * 2]


def _ask_parent_now(profile: dict, q: str, held: list[dict]) -> None:
    """Most results of a kid's search need a parent (owner, 2026-11-30: "if there is confusion the
    parent is contacted right away"): one request per channel (up to 3) goes to the parents at once,
    so they can allow the channel in one tap. Once per kid and search a day."""
    pid = profile.get("id") or ""
    day = time.strftime("%Y-%m-%d")
    if any(a.get("kind") == "doubtful_search" and a.get("profile") == pid and a.get("text") == q[:200]
           and time.strftime("%Y-%m-%d", time.localtime(a["at"])) == day for a in kid_alerts.since(0)[-200:]):
        return
    by_channel: dict[str, dict] = {}
    for v in held:
        k = (v.get("uploaderUrl") or v.get("uploader") or "").strip()
        if k and k not in by_channel:
            by_channel[k] = v
    picks = list(by_channel.values())[:3]
    for v in picks:
        try:
            kids_safety.ask(profile, v)
        except ValueError:
            pass
    kid_alerts.add(profile, "doubtful_search", q, held=len(held),
                   channels=[str(v.get("uploader") or "")[:60] for v in picks if v.get("uploader")])


@app.get("/suggestions", dependencies=[Depends(require_token), Depends(suggest_limit)])
def suggestions(q: str = "", who_=Depends(who)):
    profile, ctx = who_
    try:
        if profile.get("kind") == "kid":
            # Kids: their own searches and their allowed channels only, nothing from outside.
            q = q.strip().casefold()
            names = [c["name"] for c in kid_channels(profile)]
            local = [s["query"] for s in ctx.search_history.list(q)] + [n for n in names if q in n.casefold()]
            return {"suggestions": [x for x in dict.fromkeys(local) if not kidsafe.blocked_word(x)][:10]}
        return {"suggestions": ctx.hints.suggest(q)}
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))


@app.get("/search-history", dependencies=[Depends(require_token)])
def get_search_history(who_=Depends(who)):
    return {"items": who_[1].search_history.list()}


@app.post("/search-history", dependencies=[Depends(require_token), Depends(suggest_limit)])
async def record_search(request: Request, who_=Depends(who)):
    body = await request.body()
    if len(body) > 2048:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body)
        if not isinstance(data, dict) or not isinstance(data.get("query"), str):
            raise ValueError("query must be text")
        if not (who_[0].get("kind") == "kid" and kidsafe.blocked_word(data["query"])):
            who_[1].search_history.record(data["query"])
    except (ValueError, TypeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    return {"ok": True}


@app.delete("/search-history", dependencies=[Depends(require_token)])
def clear_search_history(who_=Depends(who)):
    who_[1].search_history.clear()
    return {"ok": True}


@app.get("/list", dependencies=[Depends(require_token), Depends(rate_limit)])
def listing(url: str, limit: int = 200, who_=Depends(who)):
    profile, _ = who_
    if profile.get("kind") == "kid" and not allowed_channel(profile, None, url):
        raise HTTPException(status_code=403, detail="This channel isn't on your list. Ask a parent to add it.")
    return _run(catalog.listing, url, limit)


@app.get("/popular-interests", dependencies=[Depends(require_token)])
def popular_interests(who_=Depends(who)):
    profile, ctx = who_
    # Popularity within the prepared interest feed, not an official global trend chart.
    items = catalog.enrich_dates(ctx.feeds.feed().get("items", [])[:40], limit=10, wait_s=4.0)
    now_ms = int(time.time() * 1000)
    dated = [v for v in filter_for_kid(profile, items) if isinstance(v.get("uploadedEpochMs"), (int, float))
             and 0 <= now_ms - v["uploadedEpochMs"] <= 30 * 86400000 and v.get("views", -1) >= 0]
    dated.sort(key=lambda v: v["views"] / max(1, (now_ms - v["uploadedEpochMs"]) / 86400000), reverse=True)
    return {"results": dated[:20], "basis": "Recent interest-feed videos ranked by views per day"}


@app.get("/related", dependencies=[Depends(require_token), Depends(rate_limit)])
def related(url: str, title: str, uploader: str = "", who_=Depends(who)):
    profile, ctx = who_
    if not title.strip() or len(title) > 200 or len(uploader) > 150:
        raise HTTPException(status_code=400, detail="invalid video context")
    candidates = _run(catalog.search, title, 20)
    stop = {"the", "and", "for", "with", "this", "that", "from", "une", "les", "des", "dans", "pour"}
    words = lambda s: {w.casefold() for w in s.split() if len(w) > 2 and w.casefold() not in stop}
    topic = words(title)
    candidates = [v for v in candidates if v.get("url") != url and v.get("title", "").casefold() != title.casefold()]
    candidates = filter_for_kid(profile, candidates)
    if not candidates:
        candidates = [v for v in ctx.feeds.feed().get("items", [])
                      if v.get("url") != url and
                      ((uploader and v.get("uploader", "").casefold() == uploader.casefold())
                       or len(topic & words(v.get("title", ""))) >= 2)]
    if not candidates and uploader.strip():
        candidates = [v for v in _run(catalog.search, uploader, 20)
                      if v.get("url") != url and v.get("title", "").casefold() != title.casefold()]
    candidates = filter_for_kid(profile, candidates)
    candidates.sort(key=lambda v: (len(topic & words(v.get("title", ""))) +
                    (2 if uploader and v.get("uploader", "").casefold() == uploader.casefold() else 0)), reverse=True)
    return {"results": catalog.enrich_dates(candidates[:15], limit=6, wait_s=2.0)}


@app.get("/clients", dependencies=[Depends(require_token)])
def clients():
    return catalog.clients()


@app.get("/rules", dependencies=[Depends(require_token)])
def rules():
    """The newest engine rules pack this server checked (phones check its signature again), or null."""
    return {"pack": rule_store.current(), "status": rule_store.status()}


@app.post("/sync", dependencies=[Depends(require_token)])
async def sync(request: Request, who_=Depends(who)):
    _, ctx = who_
    body = await request.body()
    if len(body) > MAX_BODY:
        raise HTTPException(status_code=413, detail="too large")
    try:
        incoming = json.loads(body or b"{}")
    except json.JSONDecodeError:
        raise HTTPException(status_code=400, detail="invalid json")
    previous = ctx.store.load()
    before = _likes_version(previous)
    merged = ctx.store.merge_and_save(incoming)
    if PREFETCH_ENABLED and playback_states(merged.get("history", {}))[0] - playback_states(previous.get("history", {}))[0]:
        # Wake maintenance, not the downloader. A protected copy remains until its signed link expires.
        prefetcher.wake.set()
    if _likes_version(merged) != before:
        ctx.feeds.request_rebuild()  # a new like/dislike changes the "For you" feed
    return merged


def _likes_version(state: dict) -> tuple:
    likes = state.get("likes", {})
    return len(likes), max((e.get("updatedAt", 0) for e in likes.values()), default=0)


@app.post("/profile", dependencies=[Depends(require_token)])
async def profile(request: Request, who_=Depends(who)):
    prof, ctx = who_
    body = await request.body()
    if len(body) > MAX_BODY:
        raise HTTPException(status_code=413, detail="too large")
    if prof.get("kind") == "kid":
        # A kid's feed comes from the parent's allowed channels, not from interests.
        return {"ok": True, "interests": 0, "kid": True}
    try:
        saved = ctx.feeds.save_profile(json.loads(body or b"{}"))
    except (json.JSONDecodeError, ValueError) as e:
        raise HTTPException(status_code=400, detail=f"invalid profile: {e}")
    return {"ok": True, "interests": len(saved["interests"])}


@app.post("/events", dependencies=[Depends(require_token)])
async def events(request: Request, who_=Depends(who)):
    """Which recommendations were shown / opened, and watch time: what the ranker learns from."""
    body = await request.body()
    if len(body) > MAX_BODY:
        raise HTTPException(status_code=413, detail="too large")
    try:
        added = who_[1].feeds.add_events(json.loads(body or b"{}"))
    except (json.JSONDecodeError, ValueError) as e:
        raise HTTPException(status_code=400, detail=f"invalid events: {e}")
    return {"ok": True, "added": added}


@app.get("/feed", dependencies=[Depends(require_token)])
def feed(refresh: bool = False, who_=Depends(who)):
    profile, ctx = who_
    if refresh:
        ctx.feeds.request_rebuild()
    data = ctx.feeds.feed()
    if profile.get("kind") == "kid":
        data = {**data, "items": filter_for_kid(profile, data.get("items", [])), "suggestions": []}
    return data


# --------------------------------------------------------------------------- instant play cache

def _household_histories() -> dict[str, dict]:
    histories = {}
    for p in household.registry.list():
        try:
            _, ctx = household.context(p["id"])
        except KeyError:
            continue
        histories[p["id"]] = ctx.store.load().get("history", {})
    return histories


def _cleanup_completed() -> set[str]:
    return finished_for_cleanup(_household_histories(), prefetch_cache.reservations())


def _prefetch_candidates() -> tuple[list[dict], set[str]]:
    """Tonight's list, most wanted first (profiles take turns)."""
    lists, histories = [], {}
    now_ms = int(time.time() * 1000)
    for p in household.registry.list():
        try:
            profile, ctx = household.context(p["id"])
        except KeyError:
            continue
        state = ctx.store.load()
        histories[p["id"]] = state.get("history", {})
        items, _ = profile_candidates(
            histories[p["id"]], state.get("likes", {}), ctx.feeds.feed().get("items", []),
            series_finder, now_ms, speculative=PREFETCH_FEED_PER_PROFILE,
        )
        if profile.get("kind") == "kid":
            items = filter_for_kid(profile, items)
        lists.append((p["id"], items))
    merged, seen = [], {}
    for i in range(max((len(items) for _, items in lists), default=0)):
        for profile_id, items in lists:
            if i < len(items) and (vid := video_id(items[i].get("url"))):
                if vid not in seen:
                    seen[vid] = {**items[i], "wantedBy": []}
                    merged.append(seen[vid])
                if profile_id not in seen[vid]["wantedBy"]:
                    seen[vid]["wantedBy"].append(profile_id)
    reservations = {vid: set(item["wantedBy"]) for vid, item in seen.items()}
    return merged, finished_for_cleanup(histories, reservations) - set(seen)


prefetcher = Prefetcher(prefetch_cache, _prefetch_candidates, window=PREFETCH_HOURS, height=PREFETCH_HEIGHT,
                        max_per_night=PREFETCH_MAX_PER_NIGHT, categorize=categorize, completed_cleanup=_cleanup_completed,
                        downloader=lambda url, root, height, ratelimit=None:
                            download(url, root, height, ratelimit, low=PREFETCH_LOW_HEIGHT))


@app.get("/media/{vid}/{name}")
def media(vid: str, name: str, exp: int = 0, sig: str = ""):
    """A downloaded file. The link itself is the permission (signed, expires after 12 h)."""
    path = prefetch_cache.check_link(vid, name, exp, sig)
    if path is None:
        time.sleep(0.2)
        raise HTTPException(status_code=404, detail="Not Found")
    kind = "audio/mp4" if name.endswith(".m4a") else ("video/webm" if name.endswith(".webm") else "video/mp4")
    return FileResponse(path, media_type=kind, headers={"Cache-Control": "private, max-age=3600"})


@app.get("/prefetch", dependencies=[Depends(require_token)])
def prefetch_status(who_=Depends(who)):
    profile, _ = who_
    videos = prefetch_cache.listing()
    if profile.get("kind") == "kid":
        videos = filter_for_kid(profile, videos)
    return {
        "enabled": PREFETCH_ENABLED, "videos": videos, "bytes": prefetch_cache.used_bytes(),
        "budgetBytes": prefetch_cache.budget, "maxHeight": PREFETCH_HEIGHT,
        "hours": f"{PREFETCH_HOURS[0]:02d}:00-{PREFETCH_HOURS[1] % 24:02d}:00",
        "running": prefetcher.running, "lastRun": prefetcher.last_run,
    }


@app.post("/prefetch/run", dependencies=[Depends(require_token), Depends(suggest_limit), Depends(require_parent)])
def prefetch_run():
    """Fill the cache now instead of waiting for the night."""
    if not PREFETCH_ENABLED:
        raise HTTPException(status_code=409, detail="Instant play is turned off on the server")
    return {"started": prefetcher.trigger(), "running": True}


# --------------------------------------------------------------------------- family report

_report_cache: dict[int, tuple[float, dict]] = {}


def _family_report(days: int = 7) -> dict:
    """All profiles' watch time, channels and new channels (cached 5 minutes)."""
    hit = _report_cache.get(days)
    if hit and time.time() - hit[0] < 300:
        return hit[1]
    entries = []
    for p in household.registry.list():
        try:
            prof, ctx = household.context(p["id"])
        except KeyError:
            continue
        entries.append((prof, ctx.feeds.events.load(), ctx.store.load().get("history", {})))
    report = household_report(entries, days)
    stars = {prof["id"]: learning_stars(prof, hist, days=days) for prof, _, hist in entries}
    since_ms = int((time.time() - days * 86400) * 1000)
    by_id = {prof["id"]: (ev, hist) for prof, ev, hist in entries}
    for r in report["profiles"]:
        if r.get("kind") == "kid":
            r["stars"] = stars.get(r["id"], 0)
            # What the kid searched, and what came of it (newest first).
            r["searches"] = list(reversed(kid_searches.of(r["id"], time.time() - days * 86400)))[:60]
        # "Watched mostly: dinosaurs, Minecraft, songs" (grouped by meaning, named by typical words).
        try:
            ev, hist = by_id.get(r["id"], ([], {}))
            r["themes"] = watch_themes(ev, hist, since_ms, embedder)
        except Exception as e:
            log.warning("themes skipped: %s", e)
            r["themes"] = []
    _report_cache[days] = (time.time(), report)
    return report


@app.get("/report", dependencies=[Depends(require_token), Depends(rate_limit), Depends(require_parent)])
def family_report(days: int = 7):
    """Weekly family report: watch time per day, top channels and videos, new channels."""
    return _family_report(max(1, min(days, 31)))


@app.get("/report/summary", dependencies=[Depends(require_token), Depends(rate_limit)])
def family_report_summary(days: int = 7, who_=Depends(who)):
    """The weekly notification on a parent's phone: each kid's minutes, stars and top channel.
    Totals only (the full report needs the parent PIN); never answered to a kid profile."""
    profile, _ = who_
    if profile.get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    rep = _family_report(max(1, min(days, 31)))
    kids = [{"id": r["id"], "name": r["name"], "avatar": r.get("avatar"), "minutes": r["totalMinutes"],
             "stars": r.get("stars", 0), "topChannel": r["topChannels"][0]["name"] if r["topChannels"] else None,
             "themes": [t["label"] for t in r.get("themes") or []],
             "refused": sum(1 for s in r.get("searches") or [] if s["outcome"] == "refused"),
             "doubtful": sum(1 for s in r.get("searches") or [] if s["outcome"] == "doubtful"),
             # Searches with results near the line (shown with a note, held, hidden for a weak reason).
             "nearLine": sum(1 for s in r.get("searches") or [] if s.get("near")),
             "searches": len(r.get("searches") or [])}
            for r in rep["profiles"] if r.get("kind") == "kid"]
    return {"from": rep["from"], "to": rep["to"], "kids": kids}


# --------------------------------------------------------------------------- app updates

UPDATES_DIR = os.path.join(DATA_DIR, "updates")


def _update_files(which: str) -> tuple[str, str]:
    if which not in ("phone", "tv"):
        raise HTTPException(status_code=400, detail="which must be phone or tv")
    return os.path.join(UPDATES_DIR, f"{which}.json"), os.path.join(UPDATES_DIR, f"{which}.apk")


@app.get("/app/update", dependencies=[Depends(require_token)])
def app_update(which: str = "phone"):
    """The newest signed app the TV updater fetched from GitHub (version, build number), so a
    phone can update itself without a PC. Files: /data/updates/<which>.json + .apk."""
    meta_path, apk = _update_files(which)
    if not (os.path.isfile(meta_path) and os.path.isfile(apk)):
        return {"available": False}
    try:
        with open(meta_path, encoding="utf-8") as f:
            meta = json.load(f)
        return {"available": True, "version": str(meta["version"]), "build": int(meta["build"]),
                "size": os.path.getsize(apk), "sha256": meta.get("sha256")}
    except (OSError, ValueError, KeyError):
        return {"available": False}


@app.get("/app/update/download", dependencies=[Depends(require_token), Depends(rate_limit)])
def app_update_download(which: str = "phone"):
    _, apk = _update_files(which)
    if not os.path.isfile(apk):
        raise HTTPException(status_code=404, detail="no update")
    return FileResponse(apk, media_type="application/vnd.android.package-archive",
                        filename=f"bipplay-{which}.apk")


# --------------------------------------------------------------------------- series autopilot

@app.get("/continue", dependencies=[Depends(require_token), Depends(rate_limit)])
def continue_watching(who_=Depends(who)):
    """Unfinished episodes to resume, then the next episodes of series you finished."""
    profile, ctx = who_
    state = ctx.store.load()
    liked = {u for u, e in state.get("likes", {}).items() if not e.get("deleted") and (e.get("rating", 1) or 0) > 0}
    disliked = {video_id(u) for u, e in state.get("likes", {}).items()
                if not e.get("deleted") and (e.get("rating") or 0) < 0}
    items = series_finder.continue_list(state.get("history", {}), ctx.feeds.feed().get("items", []), liked=liked)
    items = [item for item in items if video_id(item.get("url")) not in disliked or item.get("positionMs", 0) > 0]
    return {"results": catalog.enrich_dates(filter_for_kid(profile, items), limit=4, wait_s=2.0)}


@app.get("/next-episode", dependencies=[Depends(require_token), Depends(rate_limit)])
def next_episode(title: str, uploader: str = "", uploaderUrl: str = "", who_=Depends(who)):
    """What to play when an episode ends (null when the title isn't an episode)."""
    profile, ctx = who_
    if len(title) > 300 or len(uploader) > 150 or len(uploaderUrl) > 500:
        raise HTTPException(status_code=400, detail="invalid video context")
    ep = parse_episode(title)
    if not ep:
        return {"result": None}
    last = {**ep, "uploader": uploader, "uploaderUrl": uploaderUrl}
    feed_items = ctx.feeds.feed().get("items", [])
    state = ctx.store.load()
    blocked = {video_id(u) for u, e in state.get("likes", {}).items()
               if not e.get("deleted") and (e.get("rating") or 0) < 0}
    found = series_finder.strict_next_episode(last, feed_items)
    allowed = filter_for_kid(profile, [found]) if found and video_id(found.get("url")) not in blocked else []
    if allowed:
        return {"result": allowed[0], "series": True, "suggestion": None}
    possible = series_finder.next_episode(last, feed_items)
    review = filter_for_kid(profile, [possible]) if possible and video_id(possible.get("url")) not in blocked else []
    return {"result": None, "series": True, "suggestion": review[0] if review else None}


# --------------------------------------------------------------------------- phone <-> TV

@app.post("/remote/poll", dependencies=[Depends(require_token)])
async def remote_poll(request: Request):
    """A TV waits here for commands (up to ~25 s) and reports what it is playing."""
    body = await request.body()
    if len(body) > 8192:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        if not isinstance(data, dict):
            raise ValueError("expected an object")
        profile = request.headers.get("x-bipplay-profile") or HOME
        commands = await asyncio.to_thread(
            remote_hub.poll, str(data.get("device") or ""), str(data.get("name") or "TV"),
            str(data.get("kind") or "tv"), profile, data.get("state"), POLL_WAIT_S,
            str(data.get("ip") or "") or None, data.get("supportsUpdate") is True)
    except (json.JSONDecodeError, ValueError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    return {"commands": commands}


@app.get("/remote/devices", dependencies=[Depends(require_token)])
def remote_devices(kind: str = "tv"):
    """Online TVs (name, profile, what they are playing and where); kind=all: TVs and phones."""
    return {"devices": remote_hub.list(None if kind in ("", "all") else kind)}


@app.get("/remote/last", dependencies=[Depends(require_token)])
def remote_last(device: str = "", who_=Depends(who)):
    """"Continue here?": what this profile was watching on another device (last 3 hours)."""
    profile, _ = who_
    return {"last": remote_hub.last_for(profile.get("id") or HOME, device)}


@app.post("/remote/wake-wait", dependencies=[Depends(require_token)])
async def remote_wake_wait():
    """For the TV helper on the server: home addresses of TVs to open BipPlay on."""
    return {"tvs": await asyncio.to_thread(remote_hub.wake_wait)}


@app.post("/remote/command", dependencies=[Depends(require_token), Depends(remote_limit)])
async def remote_command(request: Request):
    """Play on TV, pause/resume/seek, arrow keys + OK + Back, or text for the TV's search."""
    body = await request.body()
    if len(body) > 8192:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        command = clean_command(data)
    except (json.JSONDecodeError, ValueError, AttributeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    if command["type"] == "requestUpdate":
        profile, _ = who(request)
        if profile.get("kind") != "adult":
            raise HTTPException(status_code=403, detail="an adult profile is required")
    result = remote_hub.send(str(data.get("target") or ""), command, str(data.get("from") or ""))
    if result is None:
        raise HTTPException(status_code=404, detail="That device is not online")
    return {"ok": True, "waking": result == "waking"}


# --------------------------------------------------------------------------- family profiles

@app.get("/profiles", dependencies=[Depends(require_token)])
def list_profiles():
    profiles = []
    for p in household.registry.list():
        if p.get("kind") == "kid":
            try:
                prof, ctx = household.context(p["id"])
                p = {**p, "stars": learning_stars(prof, ctx.store.load().get("history", {}))}
            except KeyError:
                pass
        profiles.append(p)
    # lan: the server on the home Wi-Fi (served by lan-proxy): phones use it while at home.
    return {"profiles": profiles, "parentPinSet": household.registry.parent_pin_required(),
            "pinEpoch": household.registry.pin_epoch(),
            "lan": os.environ.get("BIPPLAY_LAN_ADDRESS") or None,
            # Home time: devices check kids rules in it while the server is away.
            "timeZone": os.environ.get("TZ") or None}


@app.post("/profiles", dependencies=[Depends(require_token), Depends(suggest_limit), Depends(require_parent)])
async def save_profile_entry(request: Request):
    body = await request.body()
    if len(body) > 256 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        saved = household.registry.upsert(json.loads(body or b"{}"))
    except (json.JSONDecodeError, ValueError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    household.context(saved["id"])  # creates its storage; for kids, (re)builds the allowed-channels feed
    return saved


@app.delete("/profiles/{pid}", dependencies=[Depends(require_token), Depends(require_parent)])
def delete_profile(pid: str):
    try:
        if not household.registry.delete(pid):
            raise HTTPException(status_code=404, detail="unknown profile")
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    return {"ok": True}


@app.post("/profiles/{pid}/unlock", dependencies=[Depends(require_token), Depends(suggest_limit)])
async def unlock_profile(pid: str, request: Request, offline: bool = False):
    """Checks a profile's own PIN (or the parent PIN, to leave a kid profile)."""
    body = await request.body()
    try:
        pin = str((json.loads(body or b"{}") or {}).get("pin") or "")
    except json.JSONDecodeError:
        raise HTTPException(status_code=400, detail="invalid json")
    ok, authority, epoch = await asyncio.to_thread(household.registry.verify_pin, pid, pin)
    if not ok:
        await asyncio.sleep(0.5)
    # Only opt-in clients receive the non-secret revision and authority label.
    # No PIN, salt, PIN hash or reusable secret leaves the server.
    if offline:
        return {"ok": bool(ok), "authority": authority, "pinEpoch": epoch}
    return {"ok": bool(ok)}


@app.post("/kids/block", dependencies=[Depends(require_token), Depends(require_parent)])
async def kids_block(request: Request, who_=Depends(who)):
    """A parent's "Not OK for kids": a video or its whole channel, never shown to kids again
    (and an example the kids model learns from)."""
    if who_[0].get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    try:
        data = json.loads(await request.body())
        scope = data.get("scope", "video")
        if scope not in ("video", "channel"):
            raise ValueError("scope must be video or channel")
        entry = kids_safety.block(data, scope, who_[0].get("name") or "a parent")
    except (ValueError, TypeError, AttributeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    _report_cache.clear()
    return {"ok": True, "blocked": entry}


@app.get("/kids/blocked", dependencies=[Depends(require_token), Depends(require_parent)])
def kids_blocked():
    return {"items": kids_safety.blocked_list()}


@app.delete("/kids/blocked", dependencies=[Depends(require_token), Depends(require_parent)])
def kids_unblock(key: str):
    return {"ok": kids_safety.unblock(key)}


@app.post("/kids/ask", dependencies=[Depends(require_token), Depends(suggest_limit)])
async def kids_ask(request: Request, who_=Depends(who)):
    """A kid asks a parent to watch a held-back video (parents' phones get a notification)."""
    profile = who_[0]
    if profile.get("kind") != "kid":
        raise HTTPException(status_code=400, detail="for kid profiles")
    body = await request.body()
    if len(body) > 8192:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body)
        if not isinstance(data, dict):
            raise ValueError("object expected")
        known = _held_info.get(str(data.get("url") or "")) or {}
        data = {**{k: v for k, v in known.items() if v}, **{k: v for k, v in data.items() if v}}
        entry = kids_safety.ask(profile, data)
    except (ValueError, TypeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    if not any(a.get("kind") == "ask" and a.get("ask") == entry["id"] for a in kid_alerts.since(0)[-50:]):
        kid_alerts.add(profile, "ask", entry["title"] or entry["url"], ask=entry["id"])
    return {"ok": True, "ask": entry}


@app.get("/kids/asks", dependencies=[Depends(require_token)])
def kids_asks(who_=Depends(who)):
    """A kid: their own requests and the answers. A parent: requests waiting for an answer."""
    profile = who_[0]
    if profile.get("kind") == "kid":
        return {"items": kids_safety.asks_of(profile.get("id") or "")}
    return {"items": kids_safety.asks()}


@app.post("/kids/asks/{ask_id}", dependencies=[Depends(require_token), Depends(require_parent)])
async def kids_answer(ask_id: int, request: Request, who_=Depends(who)):
    """A parent's answer: {"decision": "video" | "channel" | "no"}."""
    if who_[0].get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    try:
        decision = (json.loads(await request.body() or b"{}") or {}).get("decision")
        entry = kids_safety.answer(ask_id, decision, who_[0].get("name") or "a parent")
    except KeyError:
        raise HTTPException(status_code=404, detail="unknown request")
    except (ValueError, TypeError, AttributeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    if decision == "channel":
        kid = household.registry.get(entry["profile"])
        if kid and kid.get("kind") == "kid" and (entry.get("uploaderUrl") or entry.get("uploader")):
            rules = dict(kid.get("kids") or {})
            channels = list(rules.get("allowedChannels") or [])
            if not allowed_channel(kid, entry.get("uploader"), entry.get("uploaderUrl")):
                channels.append({"url": entry.get("uploaderUrl") or "", "name": entry.get("uploader") or ""})
            household.registry.upsert({"id": kid["id"], "kids": {**rules, "allowedChannels": channels}})
            household.context(kid["id"])
    _report_cache.clear()
    return {"ok": True, "ask": entry}


@app.post("/kids/check-items", dependencies=[Depends(require_token), Depends(suggest_limit)])
async def kids_check_items(request: Request, who_=Depends(who)):
    """A kid's results from the legal sources (NASA, Blender, Internet Archive, Wikimedia Commons,
    PeerTube, podcasts), or one item before it plays: the server's verdict for each (it stays the
    authority while it can be reached; see sources_safety.py). {"q": "...", "purpose": "search" |
    "play", "items": [...]}. A search with a clearly-not-for-kids word is refused, as /search does."""
    profile = who_[0]
    body = await request.body()
    if len(body) > 256 * 1024:
        raise HTTPException(status_code=413, detail="too large")
    try:
        data = json.loads(body or b"{}")
        if not isinstance(data, dict):
            raise ValueError("object expected")
        q = str(data.get("q") or "").strip()[:200]
        purpose = "play" if data.get("purpose") == "play" else "search"
        raw = data.get("items") if isinstance(data.get("items"), list) else []
        items = [it for it in (sources_safety.clean_item(x) for x in raw[:80]) if it]
    except (ValueError, TypeError) as e:
        raise HTTPException(status_code=400, detail=str(e))
    if profile.get("kind") != "kid":
        return {"items": [{"url": it["url"], "decision": sources_safety.SHOW} for it in items]}
    pid = profile.get("id") or ""
    if q and purpose == "search" and kidsafe.blocked_word(q):
        kid_alerts.add(profile, "blocked_search", q)
        kid_searches.add(pid, q, "refused", sources=True)
        kids_safety.label(q, 0, "search")
        return {"refused": True, "items": []}
    rules = profile.get("kids") or {}
    topics = [c.get("name") or "" for c in kid_channels(profile)] + [str(t) for t in rules.get("topics") or []]
    verdicts = sources_safety.check_items(
        profile, level_of(profile), q, items,
        blocked=lambda it: kids_safety.blocked(it) or kids_safety.denied_for(pid, it["url"]),
        approved=lambda it: kids_safety.allowed_for(pid, it["url"]) or allowed_channel(profile, it["uploader"], it["uploaderUrl"]),
        p_safe=kids_safety.p_safe, topics=topics,
        family=lambda it: is_ours(it, lambda: ours_link.videos("kid")))
    for it, v in zip(items, verdicts):
        if v["decision"] == sources_safety.HOLD:
            _held_info[it["url"]] = {"title": it["title"], "uploader": it["uploader"], "uploaderUrl": it["uploaderUrl"]}
    while len(_held_info) > 500:
        _held_info.pop(next(iter(_held_info)))
    if purpose == "search" and q:
        shown = sum(v["decision"] in (sources_safety.SHOW, sources_safety.NOTE) for v in verdicts)
        held = sum(v["decision"] == sources_safety.HOLD for v in verdicts)
        near = sources_safety.near_titles(items, verdicts)
        kid_searches.add(pid, q, "doubtful" if held and held >= shown else ("near" if near else "ok"), shown, held,
                         near=near, sources=True)
        _report_cache.clear()
    return {"items": [{k: v[k] for k in ("url", "decision", "note") if k in v} for v in verdicts]}


@app.get("/kid-alerts", dependencies=[Depends(require_token)])
def kid_alerts_endpoint(since: int = 0, who_=Depends(who)):
    """For parents' phones: alerts newer than `since` (never answered to a kid profile)."""
    profile, _ = who_
    if profile.get("kind") == "kid":
        raise HTTPException(status_code=403, detail="for parents")
    items = kid_alerts.since(max(0, since))
    return {"alerts": items, "last": items[-1]["id"] if items else max(0, since)}


@app.get("/kid-status", dependencies=[Depends(require_token)])
def kid_status_endpoint(who_=Depends(who)):
    profile, ctx = who_
    return kid_status(profile, ctx.feeds.events.load())


_update_lock = threading.Lock()


def _update_ytdlp(reason: str) -> None:
    """Upgrade yt-dlp if PyPI has a newer version, then exit so Docker restarts us on it."""
    if not _update_lock.acquire(blocking=False):
        return
    try:
        with urllib.request.urlopen("https://pypi.org/pypi/yt-dlp/json", timeout=30) as r:
            latest = json.load(r)["info"]["version"]
        current = yt_dlp.version.__version__
        if latest == current:
            log.info("yt-dlp %s is the newest (%s)", current, reason)
            return
        log.info("updating yt-dlp %s -> %s (%s)", current, latest, reason)
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "-U", "yt-dlp[default]"],
                       check=True, timeout=600)
        os._exit(0)  # restart: policy "unless-stopped" brings us back on the new version
    except Exception as e:
        log.warning("yt-dlp update check failed: %s", e)
    finally:
        _update_lock.release()


def _auto_updater() -> None:
    """Once a day, upgrade yt-dlp when there is a newer version."""
    while True:
        time.sleep(24 * 3600)
        _update_ytdlp("daily check")


def _self_check_loop() -> None:
    """Every 30 min a real extraction; two failures in a row (not a bot check) -> update yt-dlp now."""
    time.sleep(90)
    last_update = 0.0
    while True:
        ok, _, _, _ = _probe_once()
        p = engine_health.probe
        if (not ok and AUTO_UPDATE and p["failStreak"] >= 2 and p["category"] != "bot"
                and time.time() - last_update > 6 * 3600):
            last_update = time.time()
            _update_ytdlp("self-check failed twice")
        time.sleep(PROBE_MINUTES * 60)


if AUTO_UPDATE:
    threading.Thread(target=_auto_updater, daemon=True).start()
if PROBE_ENABLED:
    threading.Thread(target=_self_check_loop, daemon=True).start()
if PREFETCH_ENABLED:
    threading.Thread(target=prefetcher.loop, daemon=True, name="prefetch").start()
if RULES_ENABLED:
    threading.Thread(target=rule_store.loop, daemon=True, name="rules").start()
