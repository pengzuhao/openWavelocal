# WaveLocal

An open-source, ad-free native Android music player for local lossless audio and self-hosted Navidrome / OpenSubsonic & WebDAV libraries, built with a zero-dependency Kotlin DSP core and Jetpack Compose.

English | [简体中文](README.zh-CN.md)

![Android](https://img.shields.io/badge/Android-API%2026--36-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin + Compose](https://img.shields.io/badge/Kotlin%202.1-Jetpack%20Compose%20%2B%20M3-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)

---

## Why WaveLocal?

Most modern Android music players either push cloud subscriptions, bundle opaque closed-source binaries and analytics SDKs, or struggle to unify local Hi-Res FLAC folders with self-hosted Navidrome and WebDAV servers. WaveLocal is a clean, auditable, audiophile-first alternative:

- **Zero Native Bloat for Tagging & Protocols**: Pure Kotlin/JVM `:core-audio` parses binary FLAC `STREAMINFO`/`VORBIS_COMMENT`/`PICTURE`, ID3v2.3/2.4 tags, M3U8 playlists, RFC 8259 JSON, and WebDAV `PROPFIND` XML with zero third-party runtime dependencies.
- **True 10-Band EQ & Anti-Clipping ReplayGain**: Logarithmic-frequency mapping bridges a 10-band (`31 Hz`–`16 kHz`) curve onto any Android hardware `Equalizer`, paired with auto-preamp headroom and peak-limited ReplayGain (`Track` / `Album` / `Auto`).
- **Unified Local + Self-Hosted Playback**: Scan device `MediaStore` audio alongside **Navidrome / OpenSubsonic** (salted MD5 token auth) and **WebDAV** (`Socket`/`SSLSocket` RFC 4918 `PROPFIND` directory sync) in one offline-capable library.
- **Hardware-Backed Credential Isolation**: Server passwords are never written to plaintext JSON; `WaveCredentialVault` encrypts them with **Android Keystore AES-256-GCM** while `allowBackup="false"` keeps secrets out of cloud backups.
- **Proper Android Media Lifecycle**: Dedicated `mediaPlayback` foreground service (`WavePlaybackService`), `MediaSession` lockscreen & Bluetooth AVRCP controls, `AudioFocus` ducking/resume state machine, and `ACTION_AUDIO_BECOMING_NOISY` headphone-unplug pause.

---

## System Architecture

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/wavelocal-architecture.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/wavelocal-architecture.light.png">
  <img alt="WaveLocal System Architecture" src="docs/architecture/wavelocal-architecture.light.png" width="100%">
</picture>

> Explore interactively: [Interactive HTML](docs/architecture/wavelocal-architecture.html) · [Light SVG](docs/architecture/wavelocal-architecture.light.svg) · [Dark SVG](docs/architecture/wavelocal-architecture.dark.svg)

**At a Glance**

- **Two-Module Split (`:core-audio` vs `:app`)**: All audio tag parsing, DSP math, queue logic, M3U8 codec, and Subsonic/WebDAV clients live in pure Kotlin/JVM (`:core-audio`) and run in milliseconds on standard JVM tests without Android mocks.
- **Foreground Playback Bridge**: `WaveLocalViewModel` drives `WavePlaybackService` via `WavePlaybackHost` / `PlayerBridge`, coupling `android.media.MediaPlayer` and `android.media.audiofx.Equalizer` with `MediaSession` and `Notification.MediaStyle`.
- **Encrypted State Boundary**: `WaveLocalPersistence` serializes library, playlists, EQ, and queue to private `SharedPreferences` JSON with passwords scrubbed, delegating all server credentials to `WaveCredentialVault` (`AndroidKeyStore` AES-256-GCM).

---

## Core Workflow

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/architecture/wavelocal-workflow.dark.png">
  <source media="(prefers-color-scheme: light)" srcset="docs/architecture/wavelocal-workflow.light.png">
  <img alt="WaveLocal Core Workflow" src="docs/architecture/wavelocal-workflow.light.png" width="100%">
</picture>

> Explore interactively: [Interactive HTML](docs/architecture/wavelocal-workflow.html) · [Light SVG](docs/architecture/wavelocal-workflow.light.svg) · [Dark SVG](docs/architecture/wavelocal-workflow.dark.svg)

1. **Ingest & Authenticate**: Pick a local file from `MediaStore` or sync a remote library. Remote servers decrypt credentials from `WaveCredentialVault` in memory to build salted Subsonic MD5 URLs or WebDAV Basic Auth headers.
2. **Binary Tag Enrichment**: `AudioTagParser` reads FLAC `STREAMINFO`/`VORBIS_COMMENT` or ID3v2.3/2.4 frames directly from input streams to populate bit depth, sample rate, Hi-Res badges, embedded cover art, and ReplayGain tags.
3. **Queue & DSP Preparation**: `PlaybackQueue` orders the active session (deterministic Fisher-Yates shuffle pinning the active track at index `0`, repeat modes, sleep timer), then `EqualizerEngine` and `ReplayGainCalculator` compute hardware band levels and anti-clipping linear gain.
4. **Foreground Playback & Hardware Output**: `WavePlaybackService` promotes to `foregroundServiceType="mediaPlayback"`, prepares `MediaPlayer`, attaches the hardware `Equalizer` to the audio session, and publishes metadata/art to `MediaSession` (lockscreen + Bluetooth AVRCP).
5. **AudioFocus & Error Guards**: `AudioFocusStateMachine` smoothly ducks volume to `25%` on transient duckable prompts, pauses/resumes across calls, pauses immediately on headphone disconnect (`ACTION_AUDIO_BECOMING_NOISY`), and surfaces explicit error banners if a file or stream is unreachable.

---

## Key Capabilities

### Audio Formats & Binary Tag Engine (`:core-audio`)

| Format | Type | Metadata & Technical Extraction |
| :--- | :--- | :--- |
| `FLAC` | Lossless / Hi-Res | Binary `STREAMINFO` (sample rate, bit depth, channels, exact duration), `VORBIS_COMMENT`, `PICTURE` art, ID3v2-prepended FLAC merge |
| `WAV` / `ALAC` | Lossless | Extension & container recognition, MediaStore + server technical metadata, Hi-Res badge (`>= 24-bit` or `> 48 kHz`) |
| `MP3` | Lossy | Binary **ID3v2.3** & **ID3v2.4** (`TIT2`, `TPE1`, `TPE2`, `TALB`, `TRCK`, `TPOS`, `TDRC`/`TYER`, `TCON`, `TXXX` ReplayGain, `APIC` art) in ISO-8859-1, UTF-16 BOM, UTF-16BE, UTF-8 |
| `M4A` / `OGG` / `OPUS` | Lossy | Local `MediaStore` + OpenSubsonic / WebDAV discovery and playback |

### Self-Hosted Media Protocols

| Protocol | Authentication | Supported Operations |
| :--- | :--- | :--- |
| **Navidrome / OpenSubsonic** (`1.16.1`) | Salted MD5 token (`t = md5(password + salt)`), never sends `p=` plaintext | `ping`, `getAlbumList2`, `getAlbum`, `search3`, `getCoverArt`, `stream`; parses OpenSubsonic `samplingRate`, `bitDepth`, `channelCount`, and `replayGain` via built-in RFC 8259 `SimpleJson` |
| **WebDAV** (RFC 4918) | RFC 7617 `Authorization: Basic` header via custom `Socket`/`SSLSocket` transport (SNI + hostname verification) | `OPTIONS` connectivity check, recursive `PROPFIND` directory sync (up to depth 2 / 24 directories), automatic folder artwork detection (`cover.jpg`, `folder.jpg`, `front.jpg`, `album.jpg`), authenticated streaming |

### 10-Band EQ, ReplayGain & Queue Studio

- **10-Band Equalizer (`EqualizerEngine`)**: Center frequencies `31, 62, 125, 250, 500, 1K, 2K, 4K, 8K, 16K Hz` clamped to `[-12.0, +12.0] dB`; 6 built-in presets (`Flat`, `Studio`, `Bass Boost`, `Vocal`, `Acoustic`, `Late Night`), custom preset persistence, auto-preamp headroom compensation, and log-frequency interpolation onto arbitrary Android hardware EQ bands in millibels.
- **ReplayGain (`ReplayGainCalculator`)**: `Off`, `Track`, `Album`, and `Auto` (album order when sequential, track gain when shuffled) with configurable preamps, `[-18, +12] dB` clamping, and anti-clipping peak limiter (`appliedLinear <= ceilingLinear / peak`).
- **Queue, Sleep Timer & M3U8 (`PlaybackQueue`, `M3u8Codec`)**: Seeded Fisher-Yates shuffle, repeat `OFF`/`ALL`/`ONE`, queue reorder/enqueue-next, countdown & end-of-track sleep timer, and lossless `#EXTM3U` / `#PLAYLIST` / `#EXTINF` round-trip import/export.
- **Jetpack Compose + Material 3 UI (`:app`)**: Five top-level tabs (**Library**, **Playing**, **EQ Studio**, **Playlists**, **Servers**), search & Lossless-only filter, bounded 64-entry `CoverArtLoader` LRU cache, persistent Mini Player, and interactive Queue bottom sheet.

---

## Quick Start

### Prerequisites

- **OpenJDK 17+**
- **Android SDK** with `compileSdk = 36` (`minSdk = 26`, `targetSdk = 36`)
- `ANDROID_HOME` set (the `Makefile` defaults to `$(HOME)/Library/Android/sdk` if unset)

### Build & Test Commands

```bash
# Run all :core-audio JVM unit tests and :app debug unit tests
make test

# Assemble the Debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# Run the full test suite and assemble the Debug APK
make check

# Clean all Gradle build outputs
make clean
```

Equivalent direct Gradle commands:

```bash
./gradlew :core-audio:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

### Android Permissions

WaveLocal requests only the minimal permissions required for local audio playback and user-configured media servers — no analytics, no ad SDKs, no location, no contacts, and no root/Shizuku privileges:

| Permission | Purpose |
| :--- | :--- |
| `READ_MEDIA_AUDIO` (API 33+) / `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`) | Scan local device audio files via `MediaStore` and read binary FLAC/ID3v2 tags |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Keep lossless playback active in the background via `WavePlaybackService` |
| `POST_NOTIFICATIONS` (API 33+) | Display persistent `Notification.MediaStyle` transport controls |
| `INTERNET` | Connect strictly to user-configured Navidrome/OpenSubsonic or WebDAV servers |

---

## Project Structure

```text
openWavelocal/
├── core-audio/                          # Pure Kotlin/JVM library (zero 3rd-party runtime deps)
│   └── src/
│       ├── main/kotlin/io/wavelocal/core/
│       │   ├── AudioFocusPolicy.kt      # AudioFocus state machine (ducking, pause, resume)
│       │   ├── AudioModels.kt           # Track, Album, Artist, Playlist, ServerConfig models
│       │   ├── AudioTagParser.kt        # Binary FLAC STREAMINFO/Vorbis & ID3v2.3/2.4 reader
│       │   ├── EqualizerEngine.kt       # 10-band EQ, presets, headroom & log-band mapper
│       │   ├── M3u8Codec.kt             # Extended M3U8 parser & lossless exporter
│       │   ├── PlaybackQueue.kt         # Deterministic shuffle, repeat & sleep timer
│       │   ├── ReplayGainCalculator.kt  # Track/Album/Auto ReplayGain + anti-clipping math
│       │   ├── SubsonicClient.kt        # Salted MD5 token client + RFC 8259 SimpleJson
│       │   ├── WavePersistenceCodec.kt  # Password-redacting JSON snapshot codec
│       │   └── WebDavClient.kt          # Socket/SSLSocket RFC 4918 PROPFIND & XML parser
│       └── test/kotlin/io/wavelocal/core/
├── app/                                 # Native Android Jetpack Compose + Material 3 app
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   └── java/io/wavelocal/app/
│       │       ├── MainActivity.kt
│       │       ├── data/                # WaveLocalCatalog, WaveLocalPersistence, WaveCredentialVault, CoverArtLoader
│       │       ├── player/              # WavePlaybackService, WavePlayerController, WaveMediaNotificationHelper, WaveMediaActionReceiver
│       │       ├── ui/                  # components/CoverArtBox, screens/ (5 screens), theme/Theme
│       │       └── viewmodel/           # WaveLocalViewModel
│       └── test/java/io/wavelocal/app/
├── docs/
│   ├── SPEC.md                          # Detailed technical specification & verification matrix
│   └── architecture/                    # Interactive Archify HTML + Light/Dark PNG & SVG diagrams
├── .github/                             # Issue & pull request templates
├── CONTRIBUTING.md                      # Contribution guide & engineering standards
├── SECURITY.md                          # Threat model, credential boundaries & disclosure policy
├── Makefile                             # Standard test / build / check / clean targets
└── LICENSE                              # MIT License
```

---

## Documentation, Contributing & Security

- **[Technical Specification (`docs/SPEC.md`)](docs/SPEC.md)** — Binary parser layout, DSP math, protocol details, and verification matrix.
- **[Contributing Guide (`CONTRIBUTING.md`)](CONTRIBUTING.md)** — Architecture rules, pure-JVM `:core-audio` separation, test commands, and PR checklist.
- **[Security Policy (`SECURITY.md`)](SECURITY.md)** — Local-first threat model, Android Keystore encryption, TLS/WebDAV caveats, and private vulnerability reporting.
- **[License (`LICENSE`)](LICENSE)** — Released under the MIT License.
