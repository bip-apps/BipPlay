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
| **Your own home server**, if you set one up | sync, "For you", family and kids features, backup engine, app updates | your subscriptions, history, likes, interests and family settings, over HTTPS with your server's token |

On your home Wi-Fi the apps may also try your server's home address (if your server shares one) to
reach it faster. That's all: no other service is contacted.

Crash reports are saved **on the device only** (Settings shows the last one; you choose whether to
share it). There is no telemetry.

## The home server (optional, runs on your own computer)

| Connects to | When | Why |
|---|---|---|
| **YouTube** (through yt-dlp) | when a device asks for a video, a search or a channel; when the feed is rebuilt; overnight for instant play | to fetch videos and lists, like the apps do |
| `i.ytimg.com` | before a kid plays a video from an unknown channel (kids thumbnail check, on in the provided `docker-compose.yml`) | to download the video's thumbnail and check it on your server |
| `suggestqueries.google.com` | while someone types a search | search suggestions (only the typed text is sent) |
| **PyPI** (`pypi.org` and its file servers) | on every start and once a day, if `BIPPLAY_AUTO_UPDATE=true` (the default) | to check for and install the newest **yt-dlp** (YouTube changes often) |
| **Hugging Face** (`huggingface.co`) | once, the first time the AI models are needed | to download the open models (see THIRD_PARTY_NOTICES.md); they then run on your server, offline; Hugging Face telemetry is turned off (`HF_HUB_DISABLE_TELEMETRY=1`) |
| Docker Hub (`denoland/deno`, `python`) | only when you build the server image | the base images |
| An **ntfy** topic of your own | only if you set `BIPPLAY_NTFY_URL` | instant alerts to parents (e.g. a kid asked for a video) |

The server listens only on `127.0.0.1` (see `server/docker-compose.yml`); your devices reach it
through your own Tailscale network. Every request needs your server's token. Only a hash of pairing
codes and invite codes is stored.

## Children

BipPlay's kids mode is a tool for parents, not a guarantee: no filter is perfect. Kids' activity
(searches, videos, requests to a parent) is kept on your own home server for the family report and
is never sent anywhere else.
