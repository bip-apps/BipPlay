# Video engines

BipPlay finds a video's stream links with up to three independent engines. An **engine router**
above them decides which one is asked first, and which one takes over when it fails. The goal is
reliability, speed, safety and a small legal footprint, not more unscrambling.

The other legal sources (NASA, Blender, Internet Archive, Wikimedia Commons, PeerTube, podcasts) are
not engines: they have their own layer, limits and kids rules, described in [SOURCES.md](SOURCES.md).

## The legal boundary

> **Our code never descrambles.** Deciphering, where needed, happens only inside the independent
> NewPipeExtractor and yt-dlp libraries, which are maintained by their own projects and used here
> unchanged, as engines.

Concretely, BipPlay's own code (the app, the TV app, the BipPlay engine, the player, the home
server's own modules):

- never runs or emulates YouTube's player JavaScript, never computes a signature (`signatureCipher`)
  or the throttling `n` parameter, and never generates or sends proof-of-origin (PO) tokens;
- never handles DRM: formats marked with DRM (`drmFamilies` / `drmTrackType`) are skipped, no
  licence server is ever contacted (Media3's DRM hook is only passed through, unused);
- never signs in, never sends or stores cookies or account data, never reads anyone's private data
  (watch history, subscriptions and likes are kept by BipPlay itself, on the phone and the family's
  own home server);
- identifies nothing personal to YouTube (see "What YouTube sees" below).

If a video needs any of the above, the BipPlay engine simply has no link for it and the router asks
NewPipe or yt-dlp.

## The engines

| Engine | Where it runs | What it is |
|---|---|---|
| **NewPipe engine** | phone / TV | [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0), the library behind the NewPipe app, used as published. Whatever deciphering YouTube requires happens inside it. |
| **BipPlay engine** | phone / TV | Our own small client (`core/.../engine/`). It must not import NewPipe code. Details below. |
| **Home server (yt-dlp)** | the family's home server | [yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense), used as published, without cookies or accounts. Whatever deciphering YouTube requires happens inside it. |

### What the BipPlay engine does, exactly

- **Videos**: one request to YouTube's public InnerTube `player` endpoint per "way in", tried in the
  order of the engine rules (below). Built in: as the *YouTube for Apple Vision Pro* app (`VISIONOS`),
  which YouTube answers with plain, direct HTTPS links; if that gives nothing, the same request as the
  *YouTube for Android VR* app (`ANDROID_VR`, Quest 3), and only its HLS manifest is used. Formats that
  come back without a plain link (`signatureCipher`: they would need deciphering) or with DRM are
  skipped, whatever the rules say. (yt-dlp's client list, `GET /clients`, also has `ios`; it is not a way
  in here: it is not confirmed to give plain links without proof-of-origin tokens, which this engine never makes.)
- **Search**: one request to the InnerTube `search` endpoint as the desktop web client (`WEB`),
  first page only.
- **Channel feeds**: YouTube's public RSS feed (`/feeds/videos.xml?channel_id=…`).
- **App versions**: the client names and versions above are built in (or come from the engine rules);
  when the home server is set up, fresher versions of the same apps are read once a day from yt-dlp's
  list of clients (`GET /clients`).
- **Anonymous visitor id**: YouTube's `visitor_id` endpoint gives an anonymous id (not tied to any
  person or account); kept in memory for 6 hours, never stored or shared.
- **Viewer discretion** (owner decision 2026-12-02): when YouTube answers `CONTENT_CHECK_REQUIRED`
  ("viewer discretion"), a grown-up sees "YouTube marks this video for viewer discretion. Play it?"
  [Play] [Cancel]; only after Play does the engine send YouTube's confirmation (`contentCheckOk`,
  `racyCheckOk`), for that video only (remembered in memory for 12 hours). While the question is open
  the router stops (no other engine plays the video behind the viewer's back). Settings → Playback →
  "Ask before videos marked for viewer discretion" (on by default; off = confirm without asking, as
  before). The NewPipe engine and yt-dlp don't report this notice (their libraries confirm on their
  own), so the question comes when the BipPlay engine is the one that finds the video.
- **Kids**: a kid profile plays through the home server, where the kid's rules apply. Only if that
  server can't be reached does this engine answer for a kid, then with YouTube's Restricted Mode on
  and without passing YouTube's "viewer discretion" notices (such videos are refused), and the
  phone's own kids rules (allowed channels, age limits) are checked on top.

### What YouTube sees

The app identity above (name, version, user agent of that app), the phone's language and country
(`hl`, `gl`) so results are in the right language, a random per-playback nonce (`cpn`) and the
anonymous visitor id. No account, no cookie, no device id, no advertising id, no name.

## Engine rules ("rule packs")

A small signed JSON file that keeps the BipPlay engine working without an app update. **Data only**: it
can only choose among things this code already does (no code, scripts, URLs to run or regexes).
Code: `core/.../engine/RulePack.kt` (format, checks, `SafeBounds`), `Ed25519.kt` (verification),
`EngineRules.kt` (Android glue), `WaysIn.kt` (order and failover); server `bipplay_server/rules.py`.
Public format description: `tools/public/docs/RULE_PACKS.md`.

- **Content**: format version, sequence number (only ever grows), issued / expiry times, the ordered
  ways in (client name, version, client id, user agent, optional public API key, a few context fields,
  `accept`: `direct` formats with a plain `url` and / or the `hls` manifest, `enabled`: kill switch)
  and politeness numbers. The app clamps those to bounds compiled into it (`SafeBounds`): never closer
  than 250 ms apart, never more than 2 at a time, at most 3 ways per video, rest 1 to 360 minutes.
- **Signature**: Ed25519 over the payload's exact bytes. The private key is only in the owner's signing
  folder, outside every repository; the public key is built
  into the apps (`RulePacks.SIGNER_HEX`) and the server (`rules.py`).
- **Refused**: bad signature, unknown format, not newer than the pack in use (no rollback), expired,
  issued in the future, unknown fields, too large. The last good pack is kept; with none (or once it
  expires) the built-in rules are used, and they always work.
- **Where from**: with a home server, only from it (`GET /rules`; the server fetched it once a day from
  `BIPPLAY_RULES_URL`, checked it, and the phone checks again). Without one, the public build fetches
  `RulePacks.GITHUB_URL` (the public repository's `rules` branch) at most once a day, unless turned off
  in Settings → Video engines. The family's build (`Defaults.RULES_FROM_GITHUB = false`, flipped by the
  public export) never contacts GitHub.
- **Ways-in health**: each way is a sub-route of the BipPlay engine in the router (`EngineStats.ways`,
  same circuit breaker: `wayTripAfter` failures in a row, then it rests `wayRestMinutes`, longer if it
  fails again). Ways are tried one after the other, at most `maxWaysPerVideo` per video; a resting or
  switched-off way is skipped. A `429` / `5xx` pause, or a viewer-discretion question, stops at once.
- **Settings → Video engines** shows each way's health and "Engine rules: up to date (from 2 Dec 2026)".
- **Making one** (owner): edit `tools/rules/pack.json` and `tools/rules/ways.json`, run
  `py tools/make_rule_pack.py` (→ `dist/rules/pack.json`, sequence = UTC minutes), then publish that file
  as `pack.json` on the public repository's `rules` branch and / or put it in the home server's data
  folder as `rules/pack.json`.

## Politeness rules

The BipPlay engine:

- sends **at most 2 requests at a time**, spaced **at least 250 ms apart**;
- **pauses** when YouTube answers **429** (too many requests): for the time YouTube asks
  (`Retry-After`), otherwise 1, 2, 4… minutes (up to 30); after a **5xx** error: 5, 10, 20… seconds
  (up to 5 minutes). While paused it fails fast, so the router uses another engine;
- **caches**: search results 10 minutes, channel feeds 5 minutes, the visitor id 6 hours, client
  versions a day. Stream links are cached by the router for 2 hours (they last about 6).

The router (all engines):

- caches resolved videos (2 hours) and joins identical lookups already in flight;
- runs **one engine at a time**, starting a second one early only once per video, when the first is
  slow (a short race of the top two), and **never more than 2 lookups at once** for a video;
- skips an engine that keeps failing (**circuit breaker**) instead of hammering it;
- fetches the subscription feed **4 channels at a time**;
- media bytes are fetched in bounded chunks (8 MB), as YouTube's own apps do.

## The engine router

`core/.../data/EngineRouter.kt` (plain Kotlin, unit-tested in `EngineRouterTest`) and its Android
glue in `core/.../data/Resolver.kt` (`Resolver`, `EngineStats`).

- **Health per engine**, learned on this device only: success rate and typical answer time. Old
  results fade (half-life 12 hours). A video that is private, removed or refused for a kid, or the
  phone being offline, doesn't count against an engine. Stored locally (`engine_router`
  preferences: numbers and a short error text without links). The router itself sends nothing
  anywhere; lookup outcomes (engine, ok, time, error category, no video links) go only to the
  family's own home server, which shares how engines do across the family's devices ("All devices:
  18/20 OK today").
- **Order**: the user's choice first (Settings → Video engines → Try first), then the home server
  if it already has a copy of the video, then by health (blended with the family's other devices),
  then speed, then NewPipe, BipPlay, Home server. An engine resting after failures, or known broken
  on the family's other devices, goes last (never dropped).
- **Downloads** ask the home server first while it's reachable and healthy. If the link to home is
  slow, YouTube's adaptive streams go first and the server last.
- **Time limits**: NewPipe 20 s, BipPlay 15 s, Home server 45 s (yt-dlp may start cold). Past it,
  the engine counts as failed and the next one starts.
- **Race**: if the first engine hasn't answered after about twice its usual time (1.5 to 4 s), the
  second starts alongside it; the first good answer wins and the other is cancelled.
- **Circuit breaker**: 3 failures in a row → the engine rests 2 minutes (4, 8… up to 30 if it
  fails again), then gets one trial request; a success closes the circuit.
- **Status line**: "Playing via the backup engine" (or "via the home server") under the video
  title, only when the usual engine failed and another stepped in.
- **Settings → Video engines**: each engine's health in plain words ("Working well · usually answers
  in 1.2 s", "Resting after several failures · tries again in 3 min"…), on/off, Try first
  (Automatic or one engine), the current order, and **Reset** (forget what this device learned).
- **Search, channels, playlists, feeds** keep their natural engine order (e.g. NewPipe first for
  search, it can page), one engine at a time, with resting engines asked last.
- **Kids**: unchanged rules: the home server first (only engine) while it's reachable, the phone's
  engines with the phone's kids rules only when it's away. The "Try first" choice doesn't apply to
  kids.
