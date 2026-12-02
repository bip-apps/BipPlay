# Legal notice and disclaimer

This page explains, in plain words, what BipPlay is, what it is not, and who is responsible for what.
It does not replace the [LICENSE](LICENSE): if anything here seems to say something different, the
license wins.

BipPlay is made by **the bip-apps contributors**, volunteers who build it for their own families and
share it with everyone.

## 1. Free, for good

- BipPlay is **free software** and **non-commercial**. It costs nothing, and there is no paid
  version, no "pro" tier, no subscription and no in-app purchase.
- **No ads, no tracking, no analytics.** The apps and the server show no advertising of their own and
  send nothing to the bip-apps contributors.
- **No account with us.** There is no BipPlay account, no sign-up and no login run by the project.
- The project **sells nothing** and asks for no payment. If someone asks you to pay for BipPlay, it
  is not us.

## 2. No warranty, no liability

BipPlay is provided **"as is", without any warranty**, to the extent the law allows. This is the
standard rule of free software, set out in full in the **GNU General Public License, version 3,
sections 15, 16 and 17** (see [LICENSE](LICENSE)). In short:

- **Use it at your own risk.** BipPlay may have bugs, may stop working when an online service
  changes, and may not fit your needs. Nobody promises that it works, keeps working, or is fit for
  any purpose.
- **The bip-apps contributors are not liable** for any damage or loss that comes from using it or
  being unable to use it, including lost data, a broken device, costs, or problems with an online
  service, unless the law where you live says otherwise and cannot be overridden.

### You run your own server

The optional home server runs **on your own computer, under your control**. You are responsible
for it: its setup, its security (keep the token secret, keep the system updated), its backups, the
disk space it uses, and the data on it. The project **never receives** your videos, history,
profiles or any other data, and cannot recover them for you.

## 3. What BipPlay is, and what it is not

- BipPlay is a **player for publicly available online videos**, mainly from YouTube. It shows the
  same public videos anyone can watch in a web browser, without signing in to a Google account.
- BipPlay **does not host, upload, store for others or redistribute any video.** Videos come
  directly from the service to your own device or your own home server. The project runs no
  servers that carry videos.
- **Why there are no ads:** BipPlay does not load the service's own web player or its ad code. It
  asks for the public video streams and plays them in its own player (Media3).
- **How it reads the service.** BipPlay's own engine only uses streams that the service gives out as
  plain links; it contains no code to unscramble stream addresses and skips any stream that would
  need it. Its engine rules (a small signed data file, [docs/RULE_PACKS.md](docs/RULE_PACKS.md)) only
  choose among such plain-link requests and contain no code. For other streams, BipPlay relies on two **independent third-party open-source
  libraries**, [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (in the apps) and
  [yt-dlp](https://github.com/yt-dlp/yt-dlp) (on your home server). Like many other video players,
  these run the service's own public player script to work out the stream address a web browser
  would use. BipPlay's own code contains **no DRM handling and no code that removes or bypasses
  copy protection or encryption.** It is not made to play rented, purchased or otherwise
  DRM-protected videos.
- **Copies for later.** BipPlay can keep copies of videos:
  - **Downloads** on the phone, only when you ask for one;
  - **Instant play** on the home server: videos the family is likely to watch next are downloaded
    overnight. It is **off by default**: copies are made only if you turn it on, with
    `BIPPLAY_PREFETCH=true` in the server's `.env` (and you can turn it off again);
  - **Take it with you** on a phone connected to a home server: some of those copies are kept on
    the phone for watching offline. It is **off by default**: copies are made only if you turn it
    on in Settings (up to 4 GB, your choice), and you can turn it off again.

  All copies stay on your own devices. Use these features only where your local law allows private
  copies, and only for personal, household use (see section 5).

### Other sources and attribution

Besides YouTube, BipPlay can search and play a few sources that publish their videos and audio for
everyone, under clear terms ([docs/SOURCES.md](docs/SOURCES.md) has the full list, the rules and why
some well-known services are **not** included):

- **NASA Image and Video Library** (images.nasa.gov): NASA media is generally not protected by
  copyright in the United States. Credit: "NASA" (and the NASA centre). NASA's name and logo are used
  only to say where an item comes from; **no endorsement by NASA is implied**, and the logo is never shown.
- **Blender Foundation open movies** (Big Buck Bunny, Elephants Dream, Sintel, Tears of Steel), each
  under the Creative Commons licence its own site states, with the attribution those sites ask for.
- **Internet Archive** (archive.org): only items marked with a Creative Commons licence or the
  Public Domain Mark, or from a short list of collections that invite anyone to watch them there.
  Items without a clear licence are not shown.
- **Wikimedia Commons** (commons.wikimedia.org): videos under free licences, with their author and
  licence as Commons records them. Items without a licence are not shown.
- **PeerTube**: a short list of instances that do not list sensitive videos and have moderators;
  videos are played as their creators published them; downloads only when the creator allows them.
- **Podcasts**: feeds you add (and a few suggested official ones), played **unchanged, sponsor
  messages included**, from the show's own servers.

For every such item the player shows its **source, author and licence**, and a downloaded copy is
saved with a small text file holding the same credits. Downloads are offered **only** where the
licence or the source allows them. These sources keep their own terms; their names are used only
to say where an item comes from.

## 4. Independence and trademarks

BipPlay is an independent project. It is **not affiliated with, endorsed by or sponsored by**
YouTube, Google, Amazon (Fire TV), Tailscale, Cloudflare, Immich, Raspberry Pi, SponsorBlock,
Return YouTube Dislike, NASA, the Blender Foundation, the Internet Archive, the Wikimedia
Foundation, Framasoft or any PeerTube instance, TED, NPR, or any other company or service it works with.

"YouTube" and "Google" are trademarks of Google LLC; "Fire TV" and "Amazon" are trademarks of
Amazon.com, Inc. or its affiliates; other names are trademarks of their respective owners. They are
used here only to describe what BipPlay works with. BipPlay's own name and icon do not use any of
their logos.

## 5. Your responsibility

You are responsible for how you use BipPlay. In particular, please:

- **Follow the laws of your country** and the **terms of the services you access** through BipPlay.
  Some services' terms do not allow third-party apps, ad-free viewing or downloads; whether and how
  those terms apply to you is your decision and your responsibility.
- **Respect creators and their copyright.** Many creators earn a living from their videos;
  consider supporting the ones you watch in the ways they offer.
- **Offline copies:** only where your local law allows private copying, only for yourself and your
  household, and never from a source you know to be unlawful.
- **Do not redistribute** videos you watched or copied with BipPlay: do not re-upload, sell, share
  publicly or show them to the public.
- **Do not use BipPlay to harm others**: no harassment, and no watching or tracking other people
  (for example through another person's history or profile) without their consent, except a parent
  or guardian supervising their own child as the law allows.
- **Invites and shared links:** when you invite someone or connect a device to your home server, you
  decide who gets access, and you are responsible for what you share with them.

## 6. Kids features

The kids mode, the parent PIN, "Ask a parent", the time limits and the server-side checks are
**tools to help parents, not a guarantee.** No content filter is perfect: unsuitable videos can get
through, and suitable ones can be blocked. **Parents and guardians remain responsible** for
supervising what their children watch.

## 7. Privacy

What the apps and the server connect to, and what is sent, is listed in [PRIVACY.md](PRIVACY.md).
In short: nothing is ever sent to the bip-apps contributors.

## 8. Copyright concerns, takedown and contact

The BipPlay repositories contain **source code only**, no videos. If you are a rights holder or
anyone else with a concern about the project:

- **Public questions or concerns:** open an issue at
  <https://github.com/bip-apps/BipPlay/issues>.
- **Private matters** (security problems, legal or takedown requests you prefer not to make
  public): use GitHub's private report form,
  <https://github.com/bip-apps/BipPlay/security/advisories/new>. See [SECURITY.md](SECURITY.md).

Please say what the concern is and what you would like us to do. The contributors will read it and
respond in good faith. Please do not send personal data you don't need to.

## 9. Use and export

BipPlay is made and shared for **personal, household use**, and the project itself is
non-commercial. (The license still gives everyone its usual freedoms to use, study, change and
share the code under its terms; this page adds no restriction to it.) You are responsible for
complying with any rules on using or exporting software that apply where you live.

Nothing in this project, including this page, is legal advice.
