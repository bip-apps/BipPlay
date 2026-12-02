# Changelog

BipPlay (phone app, TV app and home server) shares one version, in [`VERSION`](VERSION).
It follows [Semantic Versioning](https://semver.org): **MAJOR.MINOR.PATCH**. Each build also has a
build number: the number of commits in git. Format: [Keep a Changelog](https://keepachangelog.com).

## [Unreleased]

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
