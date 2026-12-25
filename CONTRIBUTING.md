# Contributing to WaveLocal

Thank you for your interest in contributing to **WaveLocal**! Whether you are fixing a binary tag edge case, improving DSP accuracy, refining the Material 3 interface, or strengthening Navidrome/WebDAV compatibility, we welcome clean, well-tested pull requests.

## Tech Stack & Prerequisites

- **Language & Toolchain**: Kotlin `2.1.20`, Java `17` (`jvmToolchain(17)`), Android Gradle Plugin `8.13.0`
- **UI**: Jetpack Compose (BOM `2025.05.00`) + Material 3
- **Android SDK**: `compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`
- **Playback**: Android `MediaPlayer`, `android.media.audiofx.Equalizer`, `MediaSession`, `Notification.MediaStyle`

Make sure **OpenJDK 17+** and Android SDK 36 are installed and `ANDROID_HOME` points to your SDK directory.

## Local Development Workflow

```bash
# 1. Run pure-JVM :core-audio tests and :app debug unit tests
make test

# 2. Assemble the debug APK (app/build/outputs/apk/debug/app-debug.apk)
make build

# 3. Run both test suites and assemble the APK before opening a PR
make check

# 4. Clean build outputs if needed
make clean
```

You can also target a single module during rapid iteration:

```bash
./gradlew :core-audio:test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

## Architecture & Design Rules

WaveLocal intentionally maintains strict boundaries to stay lightweight, auditable, and ad-free:

1. **Keep `:core-audio` Pure Kotlin/JVM with Zero Third-Party Runtime Dependencies**
   - Do **not** import `android.*`, `androidx.*`, OkHttp, Gson, or native C/FFmpeg binaries into `:core-audio`.
   - Binary parsers (`AudioTagParser`), DSP engines (`EqualizerEngine`, `ReplayGainCalculator`), queue/focus state machines (`PlaybackQueue`, `AudioFocusStateMachine`), codecs (`M3u8Codec`, `WavePersistenceCodec`), and network protocol engines (`SubsonicClient`, `WebDavClient`) must remain 100% unit-testable on standard JVM.
2. **Offline-First & Zero Telemetry / Zero Ads**
   - Never add analytics, crash-reporting trackers, ad SDKs, or unsolicited background network requests.
   - Network traffic (`INTERNET`) must only be triggered by explicit user configuration or playback against their own Navidrome/OpenSubsonic or WebDAV servers.
3. **Never Persist or Log Plaintext Secrets**
   - Keep `WavePersistenceCodec` strictly password-free; store server passwords exclusively through `WaveCredentialVault` (`AndroidKeystoreAesGcmCipher`).
   - Redact passwords, salts, and auth tokens in `toString()`, error banners, and logs.
4. **Honest Error Reporting & State Hygiene**
   - Never silently swallow playback, parsing, or server errors; surface actionable status messages in `WaveLocalUiState.bannerMessage` or `serverStatuses`.
   - Keep starter state honest (no hardcoded dummy file paths that fail on real devices).

## Testing Expectations

- **`:core-audio` changes**: Add or update JUnit 4 tests under `core-audio/src/test/kotlin/io/wavelocal/core/` covering both happy paths and malformed/edge inputs (e.g., truncated FLAC/ID3v2 frames, anti-clipping boundary values, failed Subsonic responses, non-2xx WebDAV replies).
- **`:app` changes**: Add or update `WaveLocalViewModelTest` or targeted unit tests under `app/src/test/java/io/wavelocal/app/`, using `InMemoryWaveStateStore`, `SoftwareAesGcmCipher`, and fake `PlayerBridge` / `WebDavTransport` implementations so tests stay fast and deterministic.
- Always run `make check` before submitting a PR.

## Commit Style

Follow [Conventional Commits](https://www.conventionalcommits.org/):

- `feat(core-audio): add Vorbis comment multi-value genre parsing`
- `fix(player): release hardware Equalizer before re-preparing MediaPlayer`
- `docs(readme): update architecture overview and permission notes`
- `test(webdav): cover chunked PROPFIND responses and 401 failures`

## Pull Request Checklist

- [ ] `make test` passes (`:core-audio:test` and `:app:testDebugUnitTest`)
- [ ] `make build` assembles `app-debug.apk` cleanly
- [ ] `:core-audio` remains pure Kotlin/JVM with zero third-party runtime dependencies
- [ ] No plaintext credentials, telemetry, ad SDKs, or unnecessary Android permissions introduced
- [ ] Documentation (`README.md`, `README.zh-CN.md`, `docs/SPEC.md`) updated if behavior, modules, or permissions changed
