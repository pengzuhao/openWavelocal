# WaveLocal Technical Specification

## 1. Overview

WaveLocal is a native Android audio player built with a two-module Gradle Kotlin DSL architecture (`compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`, Java 17):

- `:core-audio`: Pure Kotlin/JVM library with zero third-party runtime dependencies. Contains binary audio tag parsing, OpenSubsonic/Navidrome and WebDAV protocol engines, playback queue and sleep timer state management, M3U8 playlist codec, 10-band equalizer DSP curve engine, and ReplayGain anti-clipping math.
- `:app`: Native Android Jetpack Compose + Material 3 application providing `WavePlayerController` (Android `MediaPlayer` + `android.media.audiofx.Equalizer` bridge), `WaveMediaNotificationHelper`, `WaveLocalCatalog` (`MediaStore` + `AudioTagParser` enrichment), `WaveLocalViewModel`, and five primary screens.

## 2. Module Specifications

### 2.1 Binary Audio Tag Reader (`AudioTagParser.kt`)

Supports raw byte arrays, `InputStream`, and `java.io.File` inputs without native libraries:

1. **FLAC Container Parsing**:
   - Validates 4-byte ASCII signature `fLaC`.
   - Walks metadata block headers (`bit 7 = isLast`, `bits 6..0 = blockType`, 24-bit big-endian length).
   - **Block Type 0 (`STREAMINFO`, 34 bytes)**: unpacks bytes `10..17` into 20-bit sample rate (Hz), 3-bit `channels - 1`, 5-bit `bitsPerSample - 1`, and 36-bit `totalSamples`, computing `durationMs = (totalSamples * 1000) / sampleRate`.
   - **Block Type 4 (`VORBIS_COMMENT`)**: parses little-endian vendor string length, comment count, and UTF-8 `KEY=VALUE` pairs (case-insensitive keys for `TITLE`, `ARTIST`, `ALBUMARTIST`, `ALBUM`, `TRACKNUMBER`, `DISCNUMBER`, `DATE`/`YEAR`, `GENRE`, and `REPLAYGAIN_*`).
2. **ID3v2.3 & ID3v2.4 Parsing**:
   - Validates `ID3` magic, version (`3` or `4`), flags (unsynchronisation, extended header), and 28-bit synchsafe tag length.
   - Skips optional v2.3 (big-endian size) and v2.4 (synchsafe size) extended headers.
   - Parses frames using 32-bit big-endian frame sizes for v2.3 and 28-bit synchsafe sizes for v2.4.
   - Decodes text encodings `0x00` (ISO-8859-1), `0x01` (UTF-16 with BOM), `0x02` (UTF-16BE), and `0x03` (UTF-8).
   - Extracts `TIT2`, `TPE1`, `TPE2`, `TALB`, `TRCK`, `TPOS`, `TDRC`/`TYER`, `TCON`, and `TXXX` user-defined frames (including `REPLAYGAIN_TRACK_GAIN`, `REPLAYGAIN_TRACK_PEAK`, `REPLAYGAIN_ALBUM_GAIN`, `REPLAYGAIN_ALBUM_PEAK`).
3. **ID3v2-Prepended FLAC**:
   - When an ID3v2 header precedes a `fLaC` marker, both sections are parsed and merged with FLAC `STREAMINFO` and Vorbis comments taking precedence.

### 2.2 OpenSubsonic / Navidrome & WebDAV (`SubsonicClient.kt`, `WebDavClient.kt`)

- **Authentication**: Computes `token = md5Hex(password + salt)` per Subsonic API 1.16.1 / OpenSubsonic specifications. Raw passwords are never included in query strings (`p=` is never used) and `toString()` on `SubsonicCredentials` and `ServerConfig` redacts passwords as `***`.
- **Signed Endpoints**: `ping`, `getAlbumList2`, `getAlbum`, `search3`, `getCoverArt`, and `stream`.
- **JSON Parsing**: Built-in RFC 8259 recursive-descent parser (`SimpleJson`) converts `subsonic-response` envelopes into `SubsonicPingResult`, `Album`, `Artist`, `Track` (including OpenSubsonic `samplingRate`, `bitDepth`, `channelCount`, and `replayGain` objects), raising `SubsonicException` on `status == "failed"`.
- **WebDAV**: Generates RFC 7617 Basic authorization headers, resolves relative hrefs against the server base URL, and parses `PROPFIND` multi-status XML into supported audio entries.

### 2.3 Playback Queue & M3U8 (`PlaybackQueue.kt`, `M3u8Codec.kt`)

- **Queue State**: Maintains `originalTracks` and an indirection list `playOrder` plus `currentOrderIndex`.
- **Deterministic Shuffle**: Fisher-Yates shuffle seeded via `kotlin.random.Random(seed)` always pins the currently playing track to `playOrder[0]` and resets `currentOrderIndex = 0`. Disabling shuffle restores sequential order while updating `currentOrderIndex` to the active track's original index.
- **Repeat & Sleep Timer**: Supports `RepeatMode.OFF`, `RepeatMode.ALL`, and `RepeatMode.ONE` (repeating on natural completion while advancing on user Next), plus countdown (`remainingMs`) and `endOfCurrentTrack` pause triggers.
- **M3U8 Codec**: Parses `#EXTM3U`, `#PLAYLIST:<name>`, `#EXTINF:<seconds>,<artist> - <title>`, CRLF/LF line endings, UTF-8 BOM, comments, and relative/absolute paths or URLs; exports clean UTF-8 `#EXTM3U` text with lossless round-trip fidelity.

### 2.4 10-Band EQ & ReplayGain (`EqualizerEngine.kt`, `ReplayGainCalculator.kt`)

- **Center Frequencies**: `31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000` Hz, clamped to `[-12.0, +12.0]` dB.
- **Built-in Presets**: `Flat`, `Studio`, `Bass Boost`, `Vocal`, `Acoustic`, `Late Night`, plus custom preset creation and deletion.
- **Headroom & Hardware Mapping**: Optional auto-preamp headroom subtracts the maximum positive band boost to prevent internal clipping. `mapToDeviceBands` interpolates gain values logarithmically across frequency onto any Android hardware `Equalizer` band layout in millibels.
- **ReplayGain**: Computes `linear = 10^(gainDb / 20)` for `OFF`, `TRACK`, `ALBUM`, and `AUTO` (album when sequential, track when shuffled), clamps dB within `[minGainDb, maxGainDb]`, and enforces `linear <= ceilingLinear / peak` when anti-clipping protection is enabled.

### 2.5 Android Playback Bridge & UI (`:app`)

- `WavePlayerController` wraps `android.media.MediaPlayer` and attaches `android.media.audiofx.Equalizer(0, audioSessionId)` to apply mapped 10-band curves and ReplayGain linear volume scaling.
- `WaveMediaNotificationHelper` creates notification channel `wavelocal_playback_channel` (API 26+) and builds media playback notifications displaying codec/lossless quality and transport actions.
- Material 3 screens cover Library (Albums/Artists/Tracks + Lossless filter), Now Playing (scrub bar, bit-depth/sample-rate pill, ReplayGain readout, sleep timer, Queue bottom sheet), 10-Band EQ Studio, Playlists (M3U8 import/export), and Media Servers (Navidrome/WebDAV configuration, ping test, sync).

## 3. Verification Matrix

| Suite | Scope | Command |
| :--- | :--- | :--- |
| `:core-audio:test` | Binary FLAC & ID3v2.3/2.4 fixtures, Subsonic MD5 & JSON, WebDAV XML, PlaybackQueue shuffle/repeat/timer, M3U8 round-trip, 10-band EQ & ReplayGain anti-clipping | `make test` |
| `:app:testDebugUnitTest` | `WaveLocalViewModel` playback, EQ, ReplayGain, M3U8, and server config state transitions | `make test` |
| `:app:assembleDebug` | Full Android resource merge, Kotlin + Compose compilation, DEX, and Debug APK packaging | `make build` |
