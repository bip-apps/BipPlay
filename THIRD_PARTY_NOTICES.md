# Third-party notices

BipPlay is licensed under the **GNU General Public License v3.0 or later** (see [LICENSE](LICENSE)).
It is built on the work of many other projects, listed here with their licenses. Each keeps its own
license; all of them can be combined with GPL-3.0 software.

The lists below come from the projects' actual dependency lists: `gradle/libs.versions.toml` and the
`build.gradle.kts` files of `core`, `app`, `tv` and `healthcheck` (including the libraries they pull
in), and `server/requirements.txt` (including the packages they install).

## Android apps (phone and TV)

### Direct dependencies

| Library | Used for | License |
|---|---|---|
| [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (TeamNewPipe) | reading YouTube pages and streams | GPL-3.0-or-later |
| AndroidX: Core, Activity, Lifecycle, Navigation, Compose (UI, Material 3, Material Icons) | app framework and UI | Apache-2.0 |
| AndroidX Media3 (ExoPlayer, DASH, HLS, Session, UI) | the video player | Apache-2.0 |
| [OkHttp](https://square.github.io/okhttp/) and Okio (Square) | network | Apache-2.0 |
| [Coil 3](https://coil-kt.github.io/coil/) (`coil-compose`, `coil-network-okhttp`) | images | Apache-2.0 |
| Kotlin standard library, kotlinx-coroutines (JetBrains) | language and coroutines | Apache-2.0 |
| [ZXing](https://github.com/zxing/zxing) `core` | QR codes | Apache-2.0 |
| [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) (JourneyApps), phone app only | QR code scanner | Apache-2.0 |
| `desugar_jdk_libs_nio` (Google) | newer Java APIs on older Android | GPL-2.0 with the Classpath Exception |

### Pulled in by these libraries

From the release runtime classpath of `:app` and `:tv` (`./gradlew :app:dependencies --configuration releaseRuntimeClasspath`):

| Library | Comes with | License |
|---|---|---|
| [nanojson](https://github.com/TeamNewPipe/nanojson) (TeamNewPipe fork) | NewPipeExtractor | MIT or Apache-2.0 (dual-licensed, per the upstream project) |
| [jsoup](https://jsoup.org) | NewPipeExtractor | MIT |
| [Rhino](https://github.com/mozilla/rhino) and `rhino-engine` (Mozilla) | NewPipeExtractor | MPL-2.0 |
| protobuf-javalite (Google) | NewPipeExtractor | BSD-3-Clause |
| jsr305 annotations (FindBugs) | NewPipeExtractor | Apache-2.0 per its POM (JSR-305 annotations, BSD-3-Clause) |
| Guava, failureaccess, listenablefuture (Google) | AndroidX / Media3 | Apache-2.0 |
| Accompanist drawablepainter (Google) | Coil | Apache-2.0 |
| All other `androidx.*` libraries (about 125: Compose, Lifecycle, SavedState, Media, Collection, Annotation, …) | AndroidX / Compose / Media3 | Apache-2.0 |
| Compose Multiplatform and `org.jetbrains.androidx.*` (JetBrains) | Coil | Apache-2.0 |
| kotlinx-serialization, JetBrains annotations | Kotlin libraries | Apache-2.0 |
| JSpecify annotations | AndroidX | Apache-2.0 |

### Used only to build or test (not inside the apps)

Android Gradle Plugin and the Kotlin Gradle plugin (Apache-2.0), Gradle wrapper (Apache-2.0),
JUnit 5 for `healthcheck` (EPL-2.0).

## Home server (Python)

### Direct dependencies (`server/requirements.txt`)

| Package | Used for | License |
|---|---|---|
| [FastAPI](https://fastapi.tiangolo.com) | the web API | MIT |
| [Uvicorn](https://www.uvicorn.org) | the web server | BSD-3-Clause |
| [yt-dlp](https://github.com/yt-dlp/yt-dlp) (`yt-dlp[default]`) | reading YouTube pages and streams | Unlicense |
| [FastEmbed](https://github.com/qdrant/fastembed) (Qdrant) | running the AI models locally | Apache-2.0 |
| [NumPy](https://numpy.org) | math | BSD-3-Clause (with bundled parts under 0BSD, MIT, Zlib, CC0-1.0) |
| [qrcode](https://github.com/lincolnloop/python-qrcode) | QR codes for pairing | BSD (3-clause) |
| [tzdata](https://github.com/python/tzdata) | time zones | Apache-2.0 |

### Installed with them

| Package | License |
|---|---|
| starlette, pydantic, pydantic-core, annotated-types, annotated-doc, typing-inspection, anyio, h11, idna, click | MIT / BSD-3-Clause (starlette, click, idna: BSD-3-Clause; the others: MIT) |
| typing_extensions | PSF-2.0 |
| onnxruntime (Microsoft) | MIT |
| tokenizers, huggingface_hub, hf-xet (Hugging Face) | Apache-2.0 |
| Pillow | MIT-CMU (HPND) |
| py_rust_stemmers (Qdrant), mmh3, loguru, filelock | MIT |
| tqdm | MPL-2.0 AND MIT |
| fsspec, protobuf | BSD-3-Clause |
| flatbuffers, requests | Apache-2.0 |
| packaging | Apache-2.0 OR BSD-2-Clause |
| PyYAML, urllib3, charset-normalizer, brotli | MIT |
| certifi | MPL-2.0 |
| websockets | BSD-3-Clause |
| pycryptodomex | BSD-2-Clause and Public Domain |
| mutagen | GPL-2.0-or-later |
| yt-dlp-ejs | Unlicense AND MIT AND ISC |

### In the Docker image

| Component | License |
|---|---|
| Python (`python:3.12-slim` image) | PSF-2.0 (plus the Debian packages of the base image, under their own licenses) |
| [Deno](https://deno.com) (copied from `denoland/deno:bin`; yt-dlp uses it for YouTube's player scripts) | MIT |

### AI models (downloaded by the server on first use, not included in this repository)

| Model | Used for | License |
|---|---|---|
| [`sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2`](https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2) (ONNX build via FastEmbed) | "For you" and the kids meaning check | Apache-2.0 |
| CLIP ViT-B/32 (OpenAI), ONNX builds [`Qdrant/clip-ViT-B-32-vision`](https://huggingface.co/Qdrant/clip-ViT-B-32-vision) and [`Qdrant/clip-ViT-B-32-text`](https://huggingface.co/Qdrant/clip-ViT-B-32-text) | the kids thumbnail check (optional) | MIT |

## Online services (not software included in BipPlay)

The apps can use these free community services; their data has its own terms:

- **SponsorBlock** (`sponsor.ajay.app`): segment data under CC BY-NC-SA 4.0, see https://sponsor.ajay.app.
  BipPlay only reads it, on the device, to skip segments.
- **Return YouTube Dislike** (`returnyoutubedislikeapi.com`), off by default.

See [PRIVACY.md](PRIVACY.md) for what is sent to them.

## Video and audio sources (content, not software)

BipPlay plays items from these sources as they publish them; nothing of theirs is included in
this repository except the small lists in `core/src/main/assets/sources/` (names, addresses,
licence names). Each item's own credit and licence are shown in the player and saved with downloads.
Details and rules: [docs/SOURCES.md](docs/SOURCES.md).

- **NASA Image and Video Library**, https://images.nasa.gov: NASA media, generally not subject to
  copyright in the United States (NASA media usage guidelines). Credit "NASA". No endorsement implied.
- **Blender Foundation open movies**, https://studio.blender.org/films/:
  - *Big Buck Bunny* (2008): (c) copyright 2008, Blender Foundation | www.bigbuckbunny.org, CC BY 3.0
  - *Elephants Dream* (2006): (c) copyright 2006, Blender Foundation / Netherlands Media Art Institute | www.elephantsdream.org, CC BY 2.5
  - *Sintel* (2010): (c) copyright Blender Foundation | durian.blender.org, CC BY 3.0
  - *Tears of Steel* (2012): (CC) Blender Foundation | mango.blender.org, CC BY 3.0 (soundtrack CC BY-ND 3.0)

  Played from Wikimedia Commons' copies and blender.org. Logos are not part of the licences and are not used.
- **Internet Archive**, https://archive.org: items under Creative Commons licences or the Public
  Domain Mark (each item's own licence), and Prelinger Archives films shown on the Internet Archive.
- **Wikimedia Commons**, https://commons.wikimedia.org: each video under its own free licence,
  credited to its author as Commons records it.
- **PeerTube** instances listed in `core/src/main/assets/sources/peertube_instances.json`: each video
  under the licence its creator chose (shown in the player).
- **Podcasts**: each show's own content, played as published (including NASA's Curious Universe, TED
  Talks Daily and NPR's shows if you add them; NPR's podcasts are for personal, non-commercial use).

## Bip, the robot

Bip's 3D model and animations (`core/src/main/assets/bip/*.webp`) were made by the BipPlay author
and are licensed under
**Creative Commons Attribution 4.0 International (CC BY 4.0)**, https://creativecommons.org/licenses/by/4.0/.
Credit: "Bip by the BipPlay author".

## Bip's voice

Recorded with Piper (MIT, https://github.com/rhasspy/piper) and Bip's own robot tone.

| Language | Piper voice | Recordings | License of the recordings |
|---|---|---|---|
| English | en_US-joe-medium | https://github.com/OHF-Voice/voice-datasets | CC0 1.0 (public domain) |
| French | fr_FR-siwis-medium | SIWIS French Speech Synthesis Database, https://datashare.is.ed.ac.uk/handle/10283/2353 | CC BY 4.0 (credit: SIWIS database, University of Edinburgh / Idiap) |
| Arabic | none | — | Bip's Arabic lines are shown as text only (no openly licensed Arabic voice yet) |

The clips in `core/src/main/assets/bip/voice/` are derived from these voices and shared under the same terms
(English: CC0; French: CC BY 4.0, with the credit above).

## App icon

The BipPlay icon ("Pure Orbit") is drawn by `branding/make_icons.py`, part of this project (GPL-3.0-or-later).
It does not use any YouTube or Google logo.

## Trademarks

YouTube and Google are trademarks of Google LLC; Fire TV and Amazon are trademarks of Amazon.com, Inc.
or its affiliates. BipPlay is not affiliated with, endorsed by or sponsored by YouTube, Google, Amazon
or any other company or service named here. Other names belong to their owners and are used only to
describe what BipPlay works with. See [LEGAL.md](LEGAL.md).
