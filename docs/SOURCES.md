# Other sources (besides YouTube)

Owner decisions (2026-12-02): *"all possible sources, but legal and safe"*; kids can search (*"otherwise
we bother the parent each time; the app must be smart and responsible"*); *"a large pool: all is
permitted, only the restricted is not allowed, or a hybrid algorithm"*. Existing kids principle: *"safe
for kids but not forbidding everything; hold back only for a real reason."*

Both builds (BipPlay and the public BipPlay) have every source below: they are legal and safe, so no
export switch is needed.

## How it fits

- **A separate layer**, `core/.../sources/` (package `app.bipplay.sources`), not an engine:
  the YouTube engines and the engine router are untouched. Each source implements `Source`
  (`owns(url)`, `search`, `featured`, `details`) and returns `SourceItem`s with their streams, a
  `Credit` (author, licence, attribution line, **download allowed**, a note) and `KidsInfo` (trust,
  the source's own adult flags, kids pool, youngest level).
- **Parsers are pure** (`Parsers.kt`) and unit-tested on recorded answers
  (`core/src/test/resources/sources/`): no network in tests.
- **Rules that are data** live in `core/src/main/assets/sources/`: `blender_films.json`,
  `archive_collections.json`, `peertube_instances.json`, `podcasts.json`, `commons_kids.json`
  (each with the date it was checked).
- **Playback**: `Resolver.resolve(url)` hands a source's item page to `Sources.details` →
  `Sources.resolved` (a `Resolved` with `origin` = the credit). The player plays the file as it is
  (plain HTTPS, Range requests, our User-Agent); HLS for PeerTube videos without plain files. A
  source's failing file never counts against a YouTube engine's health.
- **Search** (`UnifiedSearch`): the filter "All · YouTube · NASA · Archive · Commons · PeerTube ·
  Podcasts · Ours" ("Ours" only when the family's videos are there) (Blender's films come with "All"). YouTube and the chosen sources are searched at once;
  results are merged (YouTube first, then one source result after every two YouTube ones) and each
  row says where it comes from ("NASA / JPL · NASA"). The TV searches all of them.
- **Player**: under the title, "From <source>", the attribution line and "Licence: …" (tap: the
  item's page). No subscribe button for a source's author (subscriptions are YouTube channels).
- **Downloads**: offered only when `Credit.downloadAllowed`; the source's own file is kept as
  published, plus `<title> - credits.txt` (title, attribution, licence and its link, source, page,
  date) next to it in `Download/BipPlay`.

## The sources

| Source | API | Licence rule | Download | Limits (per device) | Cache |
|---|---|---|---|---|---|
| **NASA Image & Video Library** | `images-api.nasa.gov/search`, `/asset/{id}` (no key) | NASA media: public domain in the US. Credit "NASA" (+ centre); **no logo, no endorsement** | yes (MP4 renditions) | 2 at a time, 250 ms apart | search 10 min, item 30 min |
| **Blender open movies** | none: fixed list (`blender_films.json`) | per film, read on the film's own site (see below) | yes | Wikimedia / blender.org files | in the app |
| **Internet Archive** | `advancedsearch.php`, `metadata/{id}` (no key) | only `licenseurl` = Creative Commons or Public Domain Mark, **or** a collection in `archive_collections.json` with `watchWithoutLicence`; everything else hidden | only with a CC / PD licence | 4 at a time, 1 s apart, 429 / Retry-After honoured | search 10 min, item 30 min |
| **Wikimedia Commons** | MediaWiki API (`generator=search`, `prop=videoinfo` with `extmetadata` and `derivatives`) | licence and artist from `extmetadata` (`LicenseShortName`, `LicenseUrl`, `Artist`); no licence or `NonFree` → hidden | yes | **1 at a time**, descriptive User-Agent with the project URL | search 10 min, item 30 min |
| **PeerTube** | `/api/v1/search/videos`, `/api/v1/videos?sort=-trending`, `/api/v1/videos/{id}` on the **allowlisted instances only** | the creator's licence (shown); published by its creator for anyone to watch | only if the video's `downloadEnabled` is true (VideoDetails field in the official OpenAPI spec) and it has plain files | per instance: 2 at a time, 200 ms apart (PeerTube allows 50 calls / 10 s) | search 10 min, item 30 min |
| **Podcasts (RSS)** | the feed you add (HTTPS; `http://` is tried as `https://`) | published by the show for anyone to hear; enclosures played **unmodified, ads included** | yes (the enclosure itself) | per host: 1 at a time, 1 s apart; **conditional GET** (ETag / Last-Modified) | feed 30 min in memory, last copy on disk |
| Library of Congress | deferred (20 requests / minute, else 1 h block; only "no known restrictions" items) | | | | |

Every request: HTTPS only, `User-Agent: BipPlay/<version> (https://github.com/bip-apps/BipPlay; Android)`
(the export makes it BipPlay), through a per-site `Politeness` gate (the same class the BipPlay engine
uses: requests at once, spacing, pause on 429 / 5xx for the time asked in `Retry-After`, else 1, 2, 4…
minutes). Each source search has a 12 s limit; a failing source is skipped, the others still answer.

### Blender films (checked 2026-12-02)

| Film | Licence (where read) | Attribution | Streams | Kids |
|---|---|---|---|---|
| Big Buck Bunny (2008) | CC BY 3.0 (peach.blender.org/about) | (c) copyright 2008, Blender Foundation \| www.bigbuckbunny.org | Commons WebM 480p / 1080p | little and up |
| Elephants Dream (2006) | CC BY 2.5 (orange.blender.org/download) | (c) copyright 2006, Blender Foundation / Netherlands Media Art Institute \| www.elephantsdream.org | Commons WebM 480p, blender.org 720p MOV | kid and up |
| Sintel (2010) | CC BY 3.0 (durian.blender.org/sharing) | (c) copyright Blender Foundation \| durian.blender.org | Commons WebM 480p / 1080p | older |
| Tears of Steel (2012) | CC BY 3.0, soundtrack CC BY-ND 3.0 (mango.blender.org/sharing, download.blender.org/demo/movies/ToS/copyright.txt) | (CC) Blender Foundation \| mango.blender.org | Commons WebM 480p, blender.org 720p MOV | older |

Left out: Big Buck Bunny's and Sintel's own blender.org files (only zip archives, or a 1.2 GB MKV with AC-3
sound many phones can't decode: the Commons copies are used instead); the newer Blender Studio films
(Spring, Sprite Fright, Charge, Wing It!…): no public direct file link could be confirmed.

### Internet Archive collections (checked 2026-12-02)

- **prelinger** (Prelinger Archives): watch without a licence, **no download** without one. The
  archive's own FAQ (panix.com/~footage/prelarch.html) invites free viewing and download at the Internet
  Archive but says *not all Prelinger films are public domain*; so only films with a CC / PD licence are
  offered for download. Trust 70, kids allowed.
- **classic_cartoons**: trust 70, kids allowed; only items with a CC / PD licence pass.
- **feature_films**: trust 55, not for kids by default; only items with a CC / PD licence pass.
- Anything else with a CC / PD licence: trust 50 (community uploads: the uploader's licence claim).

### PeerTube instances (checked 2026-12-02 on instances.joinpeertube.org)

All: `isNSFW=false`, `defaultNSFWPolicy=do_not_list`, health 100, sign-ups closed or approved by hand.

| Instance | Moderation | Trust | Kids |
|---|---|---|---|
| framatube.org (Framasoft) | 3 admins, 1 moderator, sign-ups closed | 80 | yes |
| tilvids.com (educational) | 1 admin, 4 moderators, all 557 reports processed | 72 | yes |
| tube-sciences-technologies.apps.education.fr (French national education) | 12 admins, teachers only | 85 | yes |
| makertube.net | 2 admins, 3 moderators | 62 | no |
| peertube.beeldengeluid.nl (Netherlands Institute for Sound & Vision) | 2 admins, 1 moderator | 70 | no |

Requests always ask `nsfw=false`, and each answer's `nsfw` / `nsfwFlags` are checked again (any flag:
hidden). Kids: `isLocal=true` only (videos federated from other instances are never shown to kids).
Comments are never shown. Not listed: the apps.education.fr school instances (maternelle, cycle 2/3):
mostly classroom recordings of identifiable children, not meant as a public catalogue.

### Podcasts (checked 2026-12-02)

Suggested (optional, Library → Podcasts): NASA's Curious Universe (NASA, no advertising, explicit = no:
**kids allowed**), TED Talks Daily (TED's official feed; the old TED video feed now carries audio only),
NPR News Now and Planet Money (NPR; personal, non-commercial listening). TED and NPR carry sponsor
messages: **grown-ups only**. Any other feed a user adds counts as possibly carrying ads: not for kids
unless a parent approves it. `itunes:explicit` (show or episode) = adult flag: never for kids.

## Our videos (the family's own, family only)

Owner (2026-12-02): *"the public can see my server videos???"* No: each family sees only its own videos, from its
own servers; strangers with the public app see nothing of anyone else's. Same circle rules as BipPic.

- **Data path**: app → its own home server (family token + profile, `GET /ours`, `GET /ours/v/{id}`) → BipPic's server
  over the home's private Docker network (`BIPPLAY_BIPPIC_URL`, the token shared for circle invites, header
  `X-BipPic-Videos`; BipPic refuses any request carrying a proxy header, so it is never reachable through the tunnel,
  Tailscale serve or a Wi-Fi proxy). The app never learns BipPic's address.
- **What**: only the videos of BipPic's **family TV set** (never "Not on the family TV" items, automatic exclusions,
  archived / locked items or the Private vault). Kids' profiles get BipPic's kids set (today the same curated family
  TV set: BipPic has no kid-only rules); a kid's bedtime and daily limit apply before one plays; the kids score treats
  them as a **trusted family source** (like a parent's approval: shown at every level, unless a parent blocked it or
  a HARD word), and the server checks that an "OURS" item really is one of the kids set before trusting it.
- **Playback**: pictures and video through the home server on signed, expiring links (pictures a week, video 6 h,
  tied to the profile's audience); BipPic checks each video again. Immich's preview and playback encode, with Range.
- **Stream only** (conservative): no Download or Share button, no offline copy, no original file; no licence line,
  the credits say "From your family's photos". Not autoplayed after, never used to look for related videos or a
  next episode elsewhere (the TV suggests the family's other videos).
- **Never outside the family**: friends' keys and outside links can't call `/ours`; shared playlists keep only public
  YouTube pages (the app leaves "Our videos" out, the server refuses them).
- **App**: Library shelf "Our videos" (newest first, phone and TV), search by title, date or place (and whose, when
  several share) with the filter chip **Ours**; both builds. No home server, BipPic not linked or not reachable:
  the shelf and the chip don't appear, no error.

## Kids rules (hybrid search)

`sources/KidsScore.kt` (phone, unit-tested) and `server/bipplay_server/sources_safety.py` (home server; a
test keeps the thresholds equal). **The home server is the authority while it can be reached**
(`POST /kids/check-items` for a kid's source results and for each source item before it plays; it adds
the parents' blocks and approvals and the meaning model); the phone's score is used when it is away.
YouTube searches keep going through the server's `/search` (unchanged), and away from home the phone
now uses the same score for YouTube results (unknown channel = trust 50).

**Score** (0..100) = source trust (NASA / Blender 95, PeerTube instance trust, Internet Archive collection
trust, Commons 60, kids podcast feeds 80, other feeds 40, unknown YouTube channel 50) − 35 for a SOFT word
in the title / channel / tags, − 40 / − 10 for a HARD / SOFT word in the description, + 15 for a kid
signal ("for kids", "learning"…), + 20 when the source says it's for kids, + 10 when close to what the
family approved (the kid's topics, approved channels' names), − 15 live; on the server also − 20 when
the meaning model is unsure.

**Before the score** (in this order): a parent's block → hidden; an excluded source → hidden; the
source's adult flag (PeerTube nsfw / flags, `itunes:explicit`) or an age limit → hidden; **a parent's
approval** (the channel / feed / collection, or this video) → shown (unless a HARD word); a HARD word →
hidden; outside the source's kids pool (Commons without a kids category, a podcast with ads or not
allowlisted, a remote PeerTube video, an instance without kids) → hidden; a film for older kids → hidden.

| Level | Shown | Held ("Ask a parent", only if nothing was shown) | Else |
|---|---|---|---|
| little (3–6) | score ≥ 85 and no SOFT word: approved first, NASA, Blender's little films | ≥ 60 | hidden |
| kid (7–12) | score ≥ 55 and no SOFT word | ≥ 35 | hidden |
| older (13–17) | everything without a clear risk; a SOFT word or a score < 35: shown **with a small note** ("May include: fight") | — | — |

- A doubtful search (SOFT word) runs **one level stricter** (as on the server).
- A harmful search (HARD word): **no error**: "Let's look for something else!" with ideas (the kid's
  topics, then everyday ones) and a few safe videos (Blender, NASA); the parents get the usual alert.
- **"Ask a parent"** appears only when nothing safe was found (the held results, each with Ask a
  parent) or for a single held item the kid opens; never on every search. A parent's "allow this
  video" or "add the channel" extends the kid's pool (the PeerTube channel, podcast feed or Internet
  Archive collection is the "channel").
- A parent can switch a kid's level or make one kid stricter (Family → kid → level), as before.
- **Weekly report**: each kid search keeps (as before) the words and the outcome, now also up to 3
  titles **near the line** (shown with a note, held, or hidden for a weak reason) and whether the
  sources answered; YouTube's and the sources' answers to the same search make one entry. The report
  shows "〰 near the line" with those titles; the evening summary counts them. Nothing else is
  collected (no full history of results).

## Left out, and why

| Service | Why not |
|---|---|
| **Vimeo** | API needs per-app credentials that can't ship in an open-source app; embed / player rules forbid playing streams in another player. |
| **Dailymotion** | stream URLs require a paid partner plan; no free, allowed way to play outside its player. |
| **Odysee / LBRY** | weak moderation, much unlawful and extreme content; no reliable licence data. |
| **Rumble** | terms for 18+ users; automated clients (bots) banned. |
| **BitChute** | unmoderated, extreme content; not safe. |
| **Khan Academy (direct)** | its videos are hosted on YouTube, no public API: watch them through YouTube (maybe Kolibri later). |
| **British Pathé** | commercial archive; streams only in its own player, licensing for reuse is paid. |
| **Paid services** (Nebula, CuriosityStream, …) and **aggregators** | need accounts / subscriptions; not ours to unlock. |
| Podcast Index | needs a secret API key: only through a home server with its owner's key (later). |
| Library of Congress | deferred (strict 20 requests / minute, then a 1 h block). |
| Europeana, Smithsonian | later (per-user API keys; little video). |

The kids rules also refuse these by name (`KidsScore.EXCLUDED_SOURCES`).

## Checking the sources by hand

`tools/sources_smoke.py` (a private tool, not part of the public project) asks each source once, politely, and prints what
came back: `py tools/sources_smoke.py`. Never part of the tests (no network in tests).
