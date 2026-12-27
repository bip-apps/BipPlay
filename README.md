# BipPlay

**BipPlay** is a free, open-source video app for Android phones and Android TV / Fire TV, made for
families. It plays YouTube videos without ads or tracking, with a safer kids mode, and an optional
home server of your own that syncs everything between your devices.

> BipPlay is an independent project. It is **not affiliated with, endorsed by or sponsored by YouTube
> or Google**. "YouTube" is a trademark of Google LLC and is used here only to say which videos the
> app can play.

> **Free, open source, no warranty.** BipPlay is free forever: no ads, no tracking, no payments, no
> account with us. It is provided "as is", without warranty; you run it, and your own server, at your
> own risk and are responsible for how you use it.
> [Legal notice](LEGAL.md) · [Privacy](PRIVACY.md) · [Security](SECURITY.md) · [License (GPL-3.0-or-later)](LICENSE)

## Download the apps

| Distribution | Phone and TV |
|---|---|
| New public preview (fresh install only) | [BipPlay 0.29.0](https://github.com/bip-apps/BipPlay/releases/tag/v0.29.0-migration.1) |
| Previous stable | [BipPlay 0.22.1](https://github.com/bip-apps/BipPlay/releases/tag/v0.22.1) |

Both phone and TV APKs and SHA-256 checksums are available from the preview release page.
**Already have BipPlay? Keep your current installation.** The preview was signed with a new public-release key and cannot update older installations in place. Uninstalling can erase local-only data. Do not uninstall just to try the preview. Physical phone/TV acceptance remains pending. The default branch continues to describe the stable source; the preview source is [here](https://github.com/bip-apps/BipPlay/tree/release/public-0.29.0).

Official installation guide: [Bip apps](https://bip-apps.github.io/) · [TV installation](https://bip-apps.github.io/tv/).

## Features

**Phone and TV apps**

- Search, channels, playlists, subscriptions, history, likes, a "For you" feed, and background play
  with notification controls (Media3)
- Two playback engines on the device (NewPipeExtractor and BipPlay's own engine), plus the home
  server as a backup engine; the apps pick whichever works best right now
- Downloads (video or audio) and offline copies to take with you
- SponsorBlock segment skipping (on by default, can be turned off) and optional
  Return YouTube Dislike counts (off by default)
- **Bip**, a small robot companion who greets the kids, suggests topics and says goodbye at bedtime
- The TV app (Android 9+, Fire TV) shares the same core as the phone app (Android 10+)

**With the optional home server** (Python, FastAPI + yt-dlp, runs in Docker on your own Linux machine)

- Subscriptions, history and likes synced between all your phones and TVs
- A "For you" feed prepared at home (a small multilingual AI model runs on your server, not in a cloud)
- Family profiles, a parent PIN, and a **kids mode**: hand-picked kids channels by age, every other
  video judged at home on real risk, "Ask a parent", daily time limits and bedtime, a weekly family report
- "Watch on…" (send a video from the phone to the TV), the phone as a remote, "Continue here?"
- Instant play: what you'll likely watch next is downloaded overnight (off by default; you turn it on)
- Connect a new phone or TV with a QR code or an 8-letter code (no long passwords)

## Screenshots

_Coming soon._

## Building the apps

Requirements: JDK 21 and the Android SDK (platform 37). Android Studio's bundled JDK works.

```sh
git clone https://github.com/bip-apps/BipPlay.git
cd BipPlay
./gradlew :app:assembleDebug :tv:assembleDebug      # Windows: gradlew.bat
```

APKs: `app/build/outputs/apk/debug/` (phone, `app.bipplay.debug`) and `tv/build/outputs/apk/debug/`
(TV, `app.bipplay.tv.debug`). Release builds (`assembleRelease`) are signed with the debug key unless you
provide your own key, either in a git-ignored `keystore.properties` file or as environment variables:
`BIPPLAY_KEYSTORE`, `BIPPLAY_KEYSTORE_PASSWORD`, `BIPPLAY_KEY_ALIAS`, `BIPPLAY_KEY_PASSWORD`.

The version is in [`VERSION`](VERSION) (one version for the phone app, the TV app and the server; see
[CHANGELOG.md](CHANGELOG.md)). The build number is the number of git commits.

Modules: `core` (engines, player, sync, kids rules, shared screens), `app` (phone), `tv` (TV),
`healthcheck` (JVM tests of NewPipeExtractor against live YouTube: `./gradlew :healthcheck:test`).

## The home server

Optional. Everything in the apps works without it, except sync, family profiles and the server-side
kids checks. Start with **[server/SETUP.md](server/SETUP.md)** (step by step, about 45 minutes);
[server/README.md](server/README.md) is the reference. The server is meant to stay private: Docker
publishes it only on `127.0.0.1`, and your devices reach it through your own Tailscale network over
HTTPS, with a token.

Server tests: `cd server && pip install -r requirements.txt httpx pytest && python -m pytest -q tests`

## Privacy

No accounts, no ads, no analytics, no trackers. See [PRIVACY.md](PRIVACY.md) for exactly what the
apps and the server connect to.

## License

BipPlay is free software: you can redistribute it and/or modify it under the terms of the
**GNU General Public License, version 3 or (at your option) any later version**
(GPL-3.0-or-later). See [LICENSE](LICENSE). BipPlay uses NewPipeExtractor (GPL-3.0), which is one of
the reasons the whole project is GPL.

Third-party libraries, AI models and assets keep their own licenses, listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Bip (the robot's 3D model and animations) is by the
BipPlay author, under CC BY 4.0.

What the project promises and doesn't (no warranty, trademarks, your responsibility, kids features,
copyright concerns): [LEGAL.md](LEGAL.md). Security problems: [SECURITY.md](SECURITY.md) (please report
them privately). Questions and bugs: [GitHub Issues](https://github.com/bip-apps/BipPlay/issues).

## History

This repository's history starts here: BipPlay is published from a private family project, and its
earlier history (with household details) is not part of the public repository.
