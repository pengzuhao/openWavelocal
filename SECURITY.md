# Security Policy

## Security Philosophy

WaveLocal is designed as a **local-first, zero-ads, zero-telemetry** native Android audio player. It never phones home, never bundles tracking or advertising SDKs, and only initiates network connections to self-hosted media servers explicitly configured by the user.

## Threat Model & Security Boundaries

### 1. Credential Protection at Rest (`WaveCredentialVault`)
- **Hardware-Backed Encryption**: Server passwords for Navidrome/OpenSubsonic and WebDAV are encrypted via `AndroidKeystoreAesGcmCipher` using `AndroidKeyStore` **AES-256-GCM** (`AES/GCM/NoPadding`, 12-byte random IV, 128-bit authentication tag, `v1:gcm:` wire format).
- **Strict Separation from JSON State**: `WavePersistenceCodec.encode()` explicitly omits passwords when writing library, playlist, queue, and EQ snapshots to `SharedPreferences` (`wavelocal_persisted_state_v1`). Ciphertexts live in a separate `MODE_PRIVATE` preference file (`wavelocal_encrypted_creds_v1`) and are pruned automatically when a server is deleted.
- **Backup & Transfer Exclusion**: `AndroidManifest.xml` sets `android:allowBackup="false"`, and both `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` exclude `sharedpref` and `file` domains from Android cloud backup and device-to-device transfer.

### 2. Network Transport & Authentication
- **OpenSubsonic / Navidrome**: Authenticates using salted MD5 tokens (`t = md5(password + salt)`) per Subsonic API 1.16.1; raw `p=` password query parameters are never generated.
- **WebDAV (`SocketWebDavTransport`)**: Uses `SSLSocketFactory` for `https://` endpoints with TLS SNI (`SNIHostName`) and standard `HttpsURLConnection.getDefaultHostnameVerifier()` verification. Response bodies are capped at **4 MiB** to guard against memory exhaustion from oversized or malformed responses.
- **Secret Redaction**: `ServerConfig.toString()` and `SubsonicCredentials.toString()` mask passwords as `***`. `WaveLocalViewModel.sanitizeErrorMessage()` strips query parameters (`p`, `t`, `s`, `password`, `token`) and embedded URL credentials (`user:pass@host`) before displaying connection or sync errors.

### 3. Android Component & Permission Surface
- **Minimal Permissions**: Only `READ_MEDIA_AUDIO` (or `READ_EXTERNAL_STORAGE` on API 26–32), `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS`, and `INTERNET`. WaveLocal does **not** request `VpnService`, `NotificationListenerService`, `AccessibilityService`, Shizuku/root, camera, microphone, or location permissions.
- **Non-Exported Runtime Components**: Both `WavePlaybackService` and `WaveMediaActionReceiver` declare `android:exported="false"`, and the `ACTION_AUDIO_BECOMING_NOISY` receiver is registered with `ContextCompat.RECEIVER_NOT_EXPORTED`.
- **Untrusted Media Parsing**: `AudioTagParser` and `CoverArtLoader` parse untrusted FLAC, ID3v2, and artwork streams defensively with bounded reads (4 MiB artwork cap, 512 px sampled bitmap decode, 64-entry `LruCache`) and `runCatching` isolation.

## Known Caveats & User Guidance

- **Plaintext `http://` LAN Servers**: WaveLocal permits `http://` server URLs so users can connect to home-network Navidrome or WebDAV instances without setting up local PKI. **Always prefer `https://`** over public or untrusted networks; WebDAV Basic Auth headers and Subsonic stream URLs sent over plain `http://` are vulnerable to passive network eavesdropping (MITM).
- **Subsonic Protocol Token Algorithm**: Salted MD5 (`t = md5(password + salt)`) is mandated by the OpenSubsonic / Subsonic 1.16.1 specification for server compatibility and is not a substitute for TLS transport security.
- **Rooted / Compromised Devices**: On devices with root access or an unlocked bootloader with compromised OS integrity, an attacker with elevated privileges may inspect process memory while decrypted server credentials are active for streaming.

## Supported Versions

Security fixes are applied to the latest commit on the default branch and the latest tagged release.

| Version | Supported |
| :--- | :--- |
| Latest (`main` / `0.1.x`) | Yes |
| Older unmaintained commits | No |

## Reporting a Vulnerability

If you discover a security vulnerability in WaveLocal (such as credential leakage, TLS verification bypass, parser memory exhaustion/DoS, or exported component abuse):

1. **Do not** open a public GitHub issue with exploit details.
2. Report it privately via **GitHub Security Advisories** ("Security" tab -> "Report a vulnerability" on this repository).
3. Include:
   - Affected file(s), component (`:core-audio` or `:app`), and commit/version.
   - Clear reproduction steps or a minimal proof-of-concept fixture (e.g., malformed FLAC/ID3v2/WebDAV payload).
   - Impact assessment and any suggested remediation.

We aim to acknowledge security reports within **72 hours** and coordinate a fix and disclosure timeline with the reporter once confirmed.
