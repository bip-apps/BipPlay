# Changelog

BipPlay (phone app, TV app and home server) shares one version, in [`VERSION`](VERSION).
It follows [Semantic Versioning](https://semver.org): **MAJOR.MINOR.PATCH**. Each build also has a
build number: the number of commits in git. Format: [Keep a Changelog](https://keepachangelog.com).

## [Unreleased]

## [0.23.0] - preview (2026-12-01)

Preview: try it, report problems; the stable version stays 0.22.0.

- **My playlists.** Make your own lists: Save to playlist from any video (or long-press a row), rename, reorder, Play
  all, Shuffle. One set per profile (kids too), works without a server, syncs through your home server. On the TV,
  each list is a shelf in Library.
- **Circles: Family, Friends, Others.** "Who can see this?" on your playlists, Liked videos and YouTube playlists. The
  server applies each circle's rules; kids can't share outside the family ("Ask a parent").
- **Friends:** invite with a QR code (parent PIN if set); they see only the lists you share, with your first name only,
  and watch with their own BipPlay. No profiles, history, kids or TV. Remove a friend: access ends at once.
- **Others:** an expiring link (1/7/30 days, optional view limit) to one list: a plain page with the videos' titles
  and links, nothing about your family. Needs your own domain.
- A gentle warning when a shared list's title looks like it contains a family member's name.
- **Settings > Shared outside the family:** views, Stop, Stop all.

## [0.22.0] - 2026-12-01

First public release of BipPlay, as free software under the GPL-3.0-or-later. The history of this
repository starts here.
