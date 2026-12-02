# Changelog

BipPlay (phone app, TV app and home server) shares one version, in [`VERSION`](VERSION).
It follows [Semantic Versioning](https://semver.org): **MAJOR.MINOR.PATCH**. Each build also has a
build number: the number of commits in git. Format: [Keep a Changelog](https://keepachangelog.com).

## [Unreleased]

## [0.23.0] - preview 2 (2026-12-02)

Preview: try it, report problems; the stable version stays 0.22.1.

New since preview 1:
- **More free, legal sources** next to YouTube: **NASA** videos, **Blender** open movies, **Internet Archive** (only
  free-licensed items), **Wikimedia Commons**, **PeerTube** (a short list of well-moderated instances) and
  **podcasts** (any feed you add, plus a few suggestions). Search has a source filter; the player shows each video's
  source, author and licence; downloads only where the source allows, with a credits file. See docs/SOURCES.md.
- **Kids search that is smart, not annoying.** Kids can search. Every result gets a safety score; little ones see only
  very safe results, kids a balanced mix, older kids everything without a clear risk. A harmful search gets "Let's
  look for something else!" with ideas. "Ask a parent" only when nothing safe is found. Near-the-line items appear in
  the weekly report.
- **Engine router:** BipPlay learns which engine works best and switches in a second when one breaks. Settings > Video
  engines shows each engine's health in plain words.
- **Polite to every site:** limited request rates, waits when a site asks, caching.
- **Signed engine rules:** small signed data files keep BipPlay's own engine working when YouTube changes; checked
  once a day (turn off in Settings > Video engines). See docs/RULE_PACKS.md.
- **Viewer-discretion question:** for videos YouTube marks for viewer discretion, adults are asked first (Settings >
  Playback); kids never get them.

From preview 1: My playlists; circles (Family / Friends / Others) for sharing lists.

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

## [0.22.0] - 2026-12-02

First public release of BipPlay, as free software under the GPL-3.0-or-later. The history of this
repository starts here.
