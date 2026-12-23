# WaveLocal

An open-source (MIT), ad-free native Android music player built with **Kotlin**, **Jetpack Compose**, and **Material 3** — designed as a lightweight, audiophile-first alternative to Symfonium and Poweramp for local lossless audio (`FLAC`, `WAV`, `ALAC`, `MP3`, `M4A`, `OGG`, `OPUS`) alongside self-hosted **Navidrome / OpenSubsonic** and **WebDAV** libraries.

[中文文档 (README.zh-CN.md)](README.zh-CN.md) | [Technical Specification (docs/SPEC.md)](docs/SPEC.md)

## Features

- **Real Binary Audio Metadata Reader (`:core-audio`)**:
  - Parses raw **FLAC** `STREAMINFO` (sample rate, bit depth, channel count, total samples, duration) and `VORBIS_COMMENT` metadata blocks directly from binary streams without native C/FFmpeg dependencies.
  - Parses **ID3v2.3** and **ID3v2.4** headers and frames (`TIT2`, `TPE1`, `TPE2`, `TALB`, `TRCK`, `TPOS`, `TDRC`/`TYER`, `TCON`, and `TXXX` ReplayGain tags) across ISO-8859-1, UTF-16 BOM, UTF-16BE, and UTF-8 encodings.
- **OpenSubsonic / Navidrome & WebDAV Clients**:
  - Token-based Subsonic authentication (`t = md5(password + salt)`), never sending or logging raw passwords.
  - Signed URL generation and zero-dependency JSON parsing for `ping`, `getAlbumList2`, `getAlbum`, `search3`, `getCoverArt`, and `stream`.
  - WebDAV `PROPFIND` XML audio entry discovery and Basic authentication helper.
- **10-Band Parametric EQ & ReplayGain Studio**:
  - Standard 10-band equalizer (`31 Hz` – `16 kHz`), 6 built-in presets (`Flat`, `Studio`, `Bass Boost`, `Vocal`, `Acoustic`, `Late Night`), custom preset persistence, auto-preamp headroom compensation, and logarithmic-frequency mapping to Android hardware `Equalizer` bands.
  - Track / Album / Auto ReplayGain calculator with dB-to-linear clamping and anti-clipping peak limiter (`appliedLinear <= ceiling / peak`).
- **Lossless Queue Engine & M3U8 Playlists**:
  - Deterministic Fisher-Yates shuffle that preserves the active track at index `0`, repeat `OFF` / `ALL` / `ONE`, queue reordering, and countdown / end-of-track sleep timer.
  - Extended `#EXTM3U` / `#PLAYLIST` / `#EXTINF` parser and lossless round-trip exporter.
- **Jetpack Compose + Material 3 UI (`:app`)**:
  - Library browser (Albums, Artists, Tracks, search, Lossless filter, Hi-Res bit-depth/sample-rate badges).
  - Now Playing view with scrub bar, quality & ReplayGain badges, sleep timer, and interactive Queue sheet.
  - 10-Band EQ Studio, Playlists (M3U8 import/export), Media Servers manager, persistent Mini Player, and foreground media notification helper.

## Project Structure

```text
openWavelocal/
├── core-audio/                  # Pure Kotlin/JVM audio metadata, DSP, queue, M3U8 & server engine
│   └── src/
│       ├── main/kotlin/io/wavelocal/core/
│       │   ├── AudioModels.kt
│       │   ├── AudioTagParser.kt
│       │   ├── EqualizerEngine.kt
│       │   ├── M3u8Codec.kt
│       │   ├── PlaybackQueue.kt
│       │   ├── ReplayGainCalculator.kt
│       │   ├── SubsonicClient.kt
│       │   └── WebDavClient.kt
│       └── test/kotlin/io/wavelocal/core/
├── app/                         # Native Android Jetpack Compose + Material 3 application
│   └── src/main/java/io/wavelocal/app/
│       ├── MainActivity.kt
│       ├── data/WaveLocalCatalog.kt
│       ├── player/WaveMediaNotificationHelper.kt
│       ├── player/WavePlayerController.kt
│       ├── ui/screens/          # Library, NowPlaying, Equalizer, Playlists, Servers
│       ├── ui/theme/Theme.kt
│       └── viewmodel/WaveLocalViewModel.kt
├── docs/SPEC.md
├── Makefile
└── LICENSE
```

## Build & Test

Requires **OpenJDK 17** and Android SDK (`compileSdk = 36`, `minSdk = 26`).

```bash
# Run all :core-audio JVM unit tests and :app debug unit tests
make test

# Assemble debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# Run tests and assemble debug APK
make check

# Clean build outputs
make clean
```

## License

MIT — see [LICENSE](LICENSE).
