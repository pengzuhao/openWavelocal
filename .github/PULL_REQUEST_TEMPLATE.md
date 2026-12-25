## Summary

<!-- Explain what changed and why. Link related issues if applicable (e.g., Closes #12). -->

## Scope

- [ ] `:core-audio` (pure Kotlin/JVM tag parser, DSP, queue, M3U8, Subsonic/WebDAV, persistence codec)
- [ ] `:app` (Jetpack Compose UI, `WaveLocalViewModel`, `WavePlaybackService`, `MediaStore`, `WaveCredentialVault`)
- [ ] Documentation / Community templates

## Verification

<!-- List the exact commands and manual checks you ran. -->

- [ ] `make test` (`:core-audio:test` and `:app:testDebugUnitTest`) passed
- [ ] `make build` (`:app:assembleDebug`) succeeded
- [ ] Added or updated unit tests covering both normal and failure/edge paths

## Engineering & Security Checklist

- [ ] `:core-audio` remains pure Kotlin/JVM with zero third-party runtime dependencies
- [ ] No ads, telemetry, analytics, or unsolicited network calls added
- [ ] No plaintext server passwords serialized to JSON, preferences, logs, or error banners
- [ ] No unnecessary Android permissions or exported services/receivers added
- [ ] Updated `README.md`, `README.zh-CN.md`, or `docs/SPEC.md` if behavior or structure changed
