# Changelog

BipPlay (phone app, TV app and home server) shares one version, in [`VERSION`](VERSION).
It follows [Semantic Versioning](https://semver.org): **MAJOR.MINOR.PATCH**. Each build also has a
build number: the number of commits in git. Format: [Keep a Changelog](https://keepachangelog.com).

## [Unreleased]

## [0.30.0] - Unreleased candidate

- Send an update check from the phone TV remote to an online, compatible TV on your home server. The TV requires local approval and validates update size, SHA-256, package, build and signing identity before Android installation.

## [0.29.0] - 2026-12-26

- Large, image-first home tiles and responsive profile selection; coordinated kids' themes, distinct selected and remote-focus states, subtle motion respecting system animation settings.
- Bip Moments: an adult-profile pilot for 5-, 15-, 30- or 60-minute viewing windows, with explainable local recommendations and alternatives.
- Previously verified profile PINs can unlock on the same device during an outage; no offline administrative permission. Cached parental protection is maintained.
- Standalone use, cautious next-episode recommendations, budgeted prefetch and safe cleanup; TV timeline scrubbing with the remote.
- Cancel stale search and recommendation requests, retain previous results on pagination failure, deduplicate results and improve playback recovery.

- Harmonize media card shapes/spacing, metadata readability and TV type scale; distinct selected menu state and high-contrast gold remote focus, retaining the BipPlay cyan identity.

- TV: return focus to the last opened shelf video when still available in the same profile and section; otherwise keep the selected menu as a fallback. No changes to content rules or playback.

- Make the first-use Feed offer Search and Following alongside optional interest selection.
- Cancel stale search and pagination requests on query/filter/profile changes; display retry on pagination failure without replacing previous results.

### Added
- **Signed engine rules** for BipPlay's own engine (data only, checked once a day from your home server, or from
  GitHub without one; can be turned off in Settings → Video engines). Forged, older or expired rules are refused;
  the built-in rules always work. Format: [docs/RULE_PACKS.md](docs/RULE_PACKS.md).
- **Several ways in** for the own engine, each with its own health; a way that keeps failing rests.
- **Ask before videos marked for viewer discretion** (Settings → Playback, on by default; kids never see them).
- **Other legal sources**: NASA, Blender open movies, the Internet Archive (CC / public domain only), Wikimedia
  Commons, moderated PeerTube instances and podcasts, with a source filter in search, credits and licence in the
  player, and downloads only where allowed (saved with their credits). See [docs/SOURCES.md](docs/SOURCES.md).
- **Hybrid kids search**: kids can search everywhere; each result gets a safety score (word rules, the source's
  own flags, trust, the family's approvals) per age level; harmful searches get ideas instead of an error, and
  "Ask a parent" only when nothing safe is found.

## [0.26.0] - 2026-12-04

First public release of BipPlay, as free software under the GPL-3.0-or-later. The history of this
repository starts here.

## [0.22.1] - 2026-12-02

### Changed
- **Automatic copies are now off until you turn them on.** "Instant play" (the home server keeping copies of videos
  you're likely to watch) and "Take it with you" (the phone keeping copies for offline use) start switched off. Turn
  them on in one tap (phone: Settings; server: `BIPPLAY_PREFETCH=true`). They keep copies for your household only,
  where your country's law allows private copies. Settings you already chose are kept. Streaming and manual downloads
  are unchanged.
- Legal notice (LEGAL.md), security policy (SECURITY.md) and privacy notes added.

## [0.22.0] - 2026-12-02

First public release of BipPlay, as free software under the GPL-3.0-or-later. The history of this
repository starts here.
