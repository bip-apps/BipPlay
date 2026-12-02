# Privacy

In plain words: **BipPlay has no accounts, no ads, no analytics and no trackers.** Nothing is sent to
the BipPlay developers, ever. Your subscriptions, history, likes and family settings stay on your
devices and, if you run one, on your own home server.

Below is the complete list of what the apps and the server connect to, and why.

## The phone and TV apps

| Connects to | When | What is sent |
|---|---|---|
| **YouTube** (`www.youtube.com`, `youtubei.googleapis.com`, the video servers `*.googlevideo.com`, images from `i.ytimg.com` / `yt3.ggpht.com`) | when you search, open a channel or play a video | what any YouTube viewer sends to get a page or a video (through NewPipeExtractor or BipPlay's own engine); no Google account is used |
| **SponsorBlock** (`sponsor.ajay.app`) | when a video starts, if "SponsorBlock" is on (on by default; Settings) | the first 4 characters of a hash of the video's ID, so the service can't tell which video you watch |
| **Return YouTube Dislike** (`returnyoutubedislikeapi.com`) | only if you turn on "Show dislikes" (off by default) | the video's ID |
| **Your own home server**, if you set one up | sync, "For you", family and kids features, backup engine, app updates, engine rules (once a day) | your subscriptions, history, likes, interests and family settings, over HTTPS with your server's token |
| **The home server named in an invite or pairing code** | only when you scan, open or type one ("Join a circle", "Connect another device"); the app always asks "Join the circle at …?" first | the invite or pairing code, to receive that server's token for your profile |
| **A family photo server's invite page** (BipPic) | only when you scan a "photos and videos" invite QR code | the invite code in that QR code, to get the matching BipPlay invite |
| **GitHub** (`raw.githubusercontent.com`) | at most once a day, only when no home server is set up, to check for new engine rules (Settings → Video engines → "Check for engine rules online", on by default; turn it off there) | nothing but the download request itself: like any download, GitHub sees your IP address. The rules are a small signed data file ([docs/RULE_PACKS.md](docs/RULE_PACKS.md)) |

**The other sources** ([docs/SOURCES.md](docs/SOURCES.md)). When you search with the filter on "All" or on one of
them, or play one of their items, the app contacts that source directly, like a web browser would. Each sees your
IP address and the request (your search words, the item you open), and the app's name and version in the
User-Agent; nothing else (no account, no cookie, no device id):

| Connects to | When |
|---|---|
| **NASA** (`images-api.nasa.gov`, `images-assets.nasa.gov`) | searching, playing a NASA item |
| **Internet Archive** (`archive.org` and its file servers) | searching, playing an Internet Archive item |
| **Wikimedia** (`commons.wikimedia.org`, `upload.wikimedia.org`, `thumb.wikimedia.org`) | searching, playing a Commons video or a Blender film (copies hosted on Commons) |
| **Blender** (`download.blender.org`) | playing or downloading the blender.org copy of a Blender film |
| **The listed PeerTube instances** ([`peertube_instances.json`](core/src/main/assets/sources/peertube_instances.json)) | searching (each listed instance gets your search words), playing a PeerTube video |
| **Podcast hosts**: the address of each feed you add, and wherever its episodes are stored | checking a feed (at most every 30 minutes while you use podcasts, with conditional requests), playing an episode. Episodes are played as published: many shows count plays through measurement services (for example Podtrac or Chartable) built into their episode links, which then also see your IP address |

A kid's results from these sources are checked by your home server when it can be reached (the titles and channel
names of the results go to your own server only).

Engine rules: with a home server, the apps ask only that server (never GitHub). A build made with the online check
switched off at build time (`Defaults.RULES_FROM_GITHUB = false`) never contacts GitHub at all.

On your home Wi-Fi the apps may also try your server's home address (if your server shares one) to
reach it faster. That's all: no other service is contacted. (The home server never contacts the
other sources: the apps do, directly.)

Downloads and offline copies ("Take it with you") are stored on the device only, in the app's own
folders or in the Downloads folder you can see.

Crash reports are saved **on the device only** (Settings shows the last one; you choose whether to
share it). There is no telemetry.

## The home server (optional, runs on your own computer)

| Connects to | When | Why |
|---|---|---|
| **YouTube** (through yt-dlp) | when a device asks for a video, a search or a channel; when the feed is rebuilt; overnight for instant play, if you turned it on | to fetch videos and lists, like the apps do |
| `i.ytimg.com` | before a kid plays a video from an unknown channel (kids thumbnail check, on in the provided `docker-compose.yml`) | to download the video's thumbnail and check it on your server |
| `suggestqueries.google.com` | while someone types a search | search suggestions (only the typed text is sent) |
| **PyPI** (`pypi.org` and its file servers) | on every start and once a day, if `BIPPLAY_AUTO_UPDATE=true` (the default) | to check for and install the newest **yt-dlp** (YouTube changes often) |
| **GitHub** (`raw.githubusercontent.com`) | once a day, unless `BIPPLAY_RULES=false` | to fetch the signed engine rules for the apps' own engine ([docs/RULE_PACKS.md](docs/RULE_PACKS.md)); GitHub sees your server's IP address |
| **Hugging Face** (`huggingface.co`) | once, the first time the AI models are needed | to download the open models (see THIRD_PARTY_NOTICES.md); they then run on your server, offline; Hugging Face telemetry is turned off (`HF_HUB_DISABLE_TELEMETRY=1`) |
| Docker Hub (`denoland/deno`, `python`) | only when you build the server image | the base images |
| An **ntfy** topic of your own | only if you set `BIPPLAY_NTFY_URL` | instant alerts to parents (e.g. a kid asked for a video) |

The server listens only on `127.0.0.1` (see `server/docker-compose.yml`); your devices reach it
through your own Tailscale network. Every request needs your server's token. Only a hash of pairing
codes and invite codes is stored.

If you link it with a BipPic server on the same computer (for one "photos and videos" invite), the
BipPic server asks this server about invites over a private Docker network, with its own separate
token. Nothing goes outside your computer for this.

## Children

BipPlay's kids mode is a tool for parents, not a guarantee: no filter is perfect. Kids' activity
(searches, videos, requests to a parent) is kept on your own home server for the family report and
is never sent anywhere else.

## Changes

Features in preview may add data flows; they are described in their release notes and added here
when they are released. Questions: [GitHub Issues](https://github.com/bip-apps/BipPlay/issues).
The legal side (no warranty, your responsibility): [LEGAL.md](LEGAL.md).
