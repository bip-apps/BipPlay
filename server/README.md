# BipPlay home server

**New here? Follow [SETUP.md](SETUP.md), step by step.** This page is the reference.

FastAPI + yt-dlp, running in Docker on your own Linux machine. It is a backup engine for the
app, syncs subscriptions / history / likes between devices, and prepares the "For you" feed.

## Security

- Docker publishes **only `127.0.0.1:8787`** (see `docker-compose.yml`). Never expose that port
  to the LAN or the internet.
- **Home Wi-Fi (optional, advanced):** `BIPPLAY_LAN_ADDRESS` tells devices the server's home address, for
  an HTTPS reverse proxy of your own on the LAN (same certificate as Tailscale, token still required).
  The proxy itself is not part of this project.
- Reach it from the phone through **Tailscale** over HTTPS: `tailscale serve --bg 8787`
- Every request needs `Authorization: Bearer <BIPPLAY_TOKEN>`. Put a random token of at least
  24 characters in `server/.env` (git-ignored), e.g. `BIPPLAY_TOKEN=$(openssl rand -hex 32)`.

## Start / update

```bash
cd BipPlay/server
git pull
docker compose up -d --build
docker compose logs -f --tail=50     # look for "feed rebuilt: N items"
```

Updating a server the family uses: keep the running image so going back takes seconds, and build before
switching (the running server keeps working while the new image builds):

```bash
docker tag server-bipplay server-bipplay:before-$(date +%Y%m%d)   # instant way back
docker compose build                                            # the new image; nothing switched yet
docker compose up -d && sleep 30 && docker compose logs --since 1m | grep -c Traceback   # 0 expected
# Going back: docker tag server-bipplay:before-YYYYMMDD server-bipplay && docker compose up -d --no-build
```

Tests: `pip install -r requirements.txt httpx pytest && python -m pytest -q tests`

## Endpoints (all need the token)

| Endpoint | Purpose |
|---|---|
| `GET /health`, `GET /health/deep` | liveness / real extraction test |
| `GET /extract?url=` | stream URLs for one video (backup engine) |
| `GET /search?q=`, `GET /list?url=` | search, channel/playlist videos |
| `GET /clients` | current YouTube app versions for the BipPlay engine |
| `POST /sync` | merge subscriptions, history, likes and my playlists; returns the merged state |
| `POST /profile` | the phone's interests (sent automatically after each sync) |
| `GET /feed[?refresh=true]` | the prepared "For you" feed; `refresh` asks for a rebuild |
| `POST /remote/poll`, `GET /remote/devices[?kind=all]`, `POST /remote/command` | handoff between phones and TVs (Watch on…, Up next, rename) and remote |
| `GET /remote/last`, `POST /remote/wake-wait` | "Continue here?"; TVs to open BipPlay on |
| `POST /engine-report`, `GET /engine-health` | engine health autopilot (see below) |
| `GET /metrics` | Prometheus metrics, **only** with `BIPPLAY_METRICS_TOKEN` (not the app token) |
| `GET /prefetch`, `POST /prefetch/run` | instant play cache: what's downloaded; fill it now (parent PIN if set) |
| `GET /media/{id}/{file}` | a downloaded file; needs the signed, 12-hour link `/extract` gives (no token) |
| `GET /report`, `GET /report/summary` | family report (parent PIN); weekly totals + stars per kid (not for kid profiles) |
| `POST /kids/ask`, `GET /kids/asks`, `POST /kids/asks/{id}` | Ask a parent: a kid's request; requests (kid: their own, parent: waiting); a parent's answer `video` / `channel` / `no` (parent PIN) |
| `GET /app/update?which=phone`, `GET /app/update/download?which=phone` | newest phone app for "Update available" |
| `GET /circles`, `/circles/friends…`, `/circles/links…`, `/circles/shares`, `POST /circles/stop-all` | circles (public app only, `BIPPLAY_CIRCLES`): see below |

## Instant play (overnight downloads)

Every night (`BIPPLAY_PREFETCH_HOURS`, default `2-6`, in the container's `TZ`) the server downloads,
one at a time with pauses, what each profile will likely watch next: next episodes and unfinished
episodes, videos left half-watched this week, then the top of "For you" (kids: their channels and
BipPlay picks only). It keeps one H.264 video file (up to `BIPPLAY_PREFETCH_HEIGHT`, default 1080p) and one AAC
audio file per video, the two streams the apps already combine, so no ffmpeg is needed.

`/extract` then answers with links to these files and the video starts at once. A device whose
quality limit is below the home copy (e.g. 480p) gets normal streams instead. A second, 720p copy is kept too
(`BIPPLAY_PREFETCH_LOW_HEIGHT`, `0` = off): phones away from home or on a slow link get that one.
`/profiles` shares the home Wi-Fi address (`BIPPLAY_LAN_ADDRESS`), which phones use while at home.
Space is capped at
`BIPPLAY_PREFETCH_GB` (default 8) (at most 12 new copies per night by default; configurable with `BIPPLAY_PREFETCH_MAX_PER_NIGHT`), and the disk always keeps `BIPPLAY_PREFETCH_MIN_FREE_GB` (20) free.
Finished videos go first, then videos nobody is likely to watch, then the least recently used.
A night stops early if YouTube asks for a bot check. Files live in the data volume under `prefetch/`.

On or off: `BIPPLAY_PREFETCH=true` / `false` in `.env`; when it is not set, it is off (opt-in).
Turning it on: Keeps copies for your household only, where your country's law allows private copies.

## Engine health autopilot

Phones and TVs report how each engine did (NewPipe, BipPlay, home server): every stream lookup
(ok / failed, time, error *category*) and every played video (stalls, time to first frame).
No video URLs or error texts are kept. The server also runs a real yt-dlp extraction every
`BIPPLAY_PROBE_MINUTES` (default 8); after two failures in a row that aren't a bot check it
updates yt-dlp right away (instead of waiting for the daily check).

`GET /engine-health` returns, for the whole household, a recency-weighted score and status per
engine (`ok`, `degraded`, `down`, `unknown`) and the order to try them in. The apps blend it with
their own history, so an engine that broke on the TV is tried last on the phone before it fails
there too (it is never switched off, only tried last).

## Metrics (Prometheus)

Put a random `BIPPLAY_METRICS_TOKEN` (32+ characters) in `.env` and scrape `/metrics` with it
(it can read `/metrics` and nothing else; without it `/metrics` answers 404).

## "For you" feed

The phone sends its interests; subscriptions, watch history and likes arrive through `/sync`.
A background thread rebuilds `/data/feed.json` every `BIPPLAY_FEED_INTERVAL_MIN` minutes
(default 90), soon after the interests or likes change, and when the app's pull-to-refresh
asks for it. Each rebuild runs every interest search in every chosen language, lists the latest
uploads of up to 60 subscribed channels, and explores the channels of liked videos and
similar searches. It then scores everything like the app does
(`bipplay_server/recommend.py`). If the server is unreachable, the app uses its own on-phone
algorithm.

| Variable | Default | Meaning |
|---|---|---|
| `BIPPLAY_TOKEN` | (required) | bearer token, ≥ 24 characters |
| `BIPPLAY_FEED_INTERVAL_MIN` | `90` | minutes between automatic feed rebuilds |
| `BIPPLAY_RATE_LIMIT` | `60` | requests per minute for extract/search/list |
| `BIPPLAY_AUTO_UPDATE` | `true` | daily yt-dlp upgrade + restart |
| `BIPPLAY_RULES` | `true` | once a day, fetch the signed engine rules pack for the apps' own engine (`GET /rules`; data only, signature checked here and on each phone) |
| `BIPPLAY_RULES_URL` | the public repository's `rules` branch | where that pack is fetched from (https only) |

### Kids: BipPlay picks

A kid profile watches the channels a parent added and, once the parent sets the kid's **age**
(Settings → Family), the **BipPlay picks** for that age and the profile's languages:
kid-safe channels listed in `bipplay_server/kids_catalog.json` (each checked on YouTube, with an
age range and topics). A parent can untick any pick or turn picks off. The kid's feed is built
from these channels only (never from searches). Channels about the topics the kid likes
("What they like") come first, and channels the kid watches and likes rise over time. Picking
topics is optional: the feed also learns up to 3 topics from the channels the kid watches to the
end or likes. Search,
playback, lists and related videos all use the same list, and age-restricted videos are refused.

The apps carry the same file (`core/src/main/assets/kids_catalog.json`; a test keeps the two
identical). When the server can't be reached, a kid's phone or TV builds "For you" from the same
channels with its own engines and checks every video the same way. Bedtime and the daily limit
still apply, counted on the device from the server's last count.

### Kids: other videos (search) and Ask a parent

Safe for kids without forbidding everything (owner, 2026-11-25). A video from a channel nobody
added is judged on **real risk**, never on whether it *looks* made for kids (`safety.py`,
`kidsafe.py`):

- **Never shown** (strong reasons, they also count against the channel for 30 days): an age
  limit, a clearly-not-for-kids word in the title (adult, drugs, gore, horror games…), the
  meaning model very sure, a thumbnail very clearly unsafe, a parent's "Not OK".
- **Ask a parent** (weak reasons): an often-harmless word ("killer", "ghost", "fight" — known
  phrases like "killer whale", "pillow fight", "nerf gun" don't count), the meaning model unsure,
  a doubtful thumbnail, a live stream, a channel that failed recently.
- **Strictness per kid**: *little* (3-6) also wants a sign it's made for kids, *kid* (7-12, the
  default) shows everything without a doubt, *older* (13+) waits only when two doubts add up.
  Set in the profile, or from the age.
- **Searches**: only clearly-not-for-kids searches are refused (and tell a parent). Others run as
  typed and steered towards kids ("… for kids"), side by side; a search with a doubtful word
  ("war footage") gets the next stricter level.
- A parent answers from the family report: **Allow** (this video), **Allow the channel** (added
  to the kid's list) or **No**; the meaning model learns from each answer.

Test bench with real searches (Pink Panther, orcas, Minecraft… vs ghosts, guns, horror; nothing of
the family's is read or changed):

```sh
docker exec bipplay-server python -m bipplay_server.kids_bench [little|kid|older] [--details]
```

## Family invites (advanced, optional)

Family → **Invite someone** sends a link to a public web page of your own (`BIPPLAY_INVITE_PAGE_URL`), which asks
this server about the invite with its own token (`BIPPLAY_INVITE_PAGE_TOKEN`, never the app token) and offers the
app. The new phone redeems the invite (`POST /invites/redeem`) the first time it reaches this server. Invites: one
phone, 7 days, only a hash stored. Without these settings, connect new phones with the QR code below.

**Photos and videos in one invite (BipPic on the same machine).** BipPic's server serves the invite pages
(`BIPPLAY_INVITE_PAGE_URL` = BipPic's https:// address; `BIPPLAY_INVITE_PAGE_TOKEN` = BipPic's
`BIPPIC_BIPPLAY_INVITE_TOKEN`, 32+ characters). Both containers must share a private Docker network, and BipPic's
`BIPPIC_BIPPLAY_URL` points at this container (e.g. `http://bipplay-server:8787`). Then BipPic's "Photos and
videos" invites make the BipPlay half here (`POST /invites/internal`: that token, and refused when the request
came through any proxy), and Family → Invite someone → **Also invite to photos** makes one QR code, BipPic's
invite page, for both apps. `BIPPLAY_PUBLIC_URL` (optional): this server's https:// address as phones reach it.

## Circles: Family, Friends, Others (public app only)

**Off unless `BIPPLAY_CIRCLES=1`** (the family's own server keeps it off: it must never be on the internet). Off, there
are no `/circles`, `/friend` or `/s/` routes, no friend role and no `circles.db`: everything works as before. On, three
circles with built-in rules the server applies (`bipplay_server/circles.py`, the one policy module; a share may be
stricter than its circle, never looser):

- **Family**: as today (profiles, history sync, send to the TV, kids' rules).
- **Friends**: a parent makes a friend invite (Family → Friends → Invite a friend, `POST /circles/friends/invites`,
  parent PIN once one is set): a QR code `bipplay://invite?c=fr-…&s=<server>&k=friend&n=<name>&f=<your first name>`
  (one phone, 7 days, only a hash kept). The friend's phone joins (`POST /circles/friends/join`) and gets its own key
  (`friend-…`, only its SHA-256 kept), never the family token: every family route refuses it. A friend sees only the
  playlists an adult marked "Shared with friends" (all friends or chosen ones; `PUT /circles/friends/shares`), read-only:
  title, the sharer's first name, and the videos (title, public video page, duration). No profile, history, TV, kids'
  details or other names. The server's downloaded copies only with "Offline copies for friends" (off by default).
  Optional likes. Friend gateway: `GET /friend/me`, `GET /friend/playlists[/{id}]`, `POST /friend/playlists/{id}/like`,
  `GET /friend/playlists/{id}/videos/{n}/copy`. Removing a friend (`DELETE /circles/friends/{id}`) revokes their phones
  at once.
- **Others**: a link to ONE playlist (`POST /circles/links`: 1, 7 or 30 days, optional view limit). The public page
  `/s/<token>` shows a landing page first ("See the list": chat previews don't count as views), then the titles with
  links to the public video pages. Nothing about the family; no script (strict CSP), `no-referrer`, `noindex`,
  `no-store`. The token is 32 random bytes, only its SHA-256 is kept. Stop one (`DELETE /circles/links/{id}`) or
  everything shared outside the family (`POST /circles/stop-all`); `GET /circles/shares` lists views for the owner.
  **Only with a domain:** links need the server on the internet with its own name (`BIPPLAY_PUBLIC_URL`, else the
  address the phone uses). An IP address ("Home Wi-Fi only") or `*.ts.net` (Tailscale) is refused with a one-line
  reason, and the app greys the option out.
- **Kids** can't share with Friends or Others ("Ask a parent").

## Connecting a phone or TV (QR code, no long token)

- **A device is already connected:** on it, Settings → Home server → *Connect another device*. It shows a
  QR code and an 8-letter code (one-time, 10 minutes). On the new phone, point the camera at the QR code
  (or BipPlay → Settings → *Scan QR code*) and confirm. On a TV, type the server address and the 8-letter
  code in the Token box.
- **First device:** print a QR code in the server's terminal:

  ```sh
  docker exec -it bipplay-server python -m bipplay_server.pairing https://<server>.<tailnet>.ts.net
  ```

The code is traded for the token once (`POST /pair`, no token needed, 10 tries a minute; many wrong
codes lock pairing for 10 minutes). Only a hash of the code is stored.
