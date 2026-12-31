# Third-Party Notices & Credits

**Record Companion** is licensed under the **Apache License, Version 2.0**.
See [LICENSE](LICENSE) for the full license text.

Record Companion is a standalone, open-source Android call-recording companion
service that operates over on-device Wireless Debugging (ADB) without root or
Shizuku, exposing a user-authorized AIDL interface for compatible dialer and
assistant apps.

---

## Upstream Projects & Credits

### 1. JemRec (Primary Upstream Base)
- **Author:** Yevhen Yemchynskyi (`jemcik`)
- **Repository:** <https://github.com/jemcik/JemRec>
- **License:** Apache License 2.0
- **Used for:** Wireless ADB pairing and transport (`adb/`), loopback daemon
  protocol and launcher (`daemon/`), Opus/Ogg stream handling (`audio/`),
  setup and watchdog flow (`setup/`, `system/`), and the shell capture daemon
  (`shellserver/src/com/jemcik/jemrec/shell/`).
- Copyright `(c) 2026 jemcik` headers are preserved on all JemRec-derived files.

### 2. JOSEPH (Community Fork Fixes)
- **Author:** Khaled Hassan (`Khaledhassan12`)
- **Repository:** <https://github.com/Khaledhassan12/JOSEPH>
- **License:** Apache License 2.0
- **Credits:** Background foreground-service recovery pattern (`Wakes.notice()` /
  `cmd activity start-foreground-service`) for strict OEM ROMs where apps cannot
  self-start a foreground service from the background.

### 3. Payam Call Assistant (Community Fork Reference & Fixes)
- **Maintainer:** Payam System (`payamsystem`)
- **Repository:** <https://github.com/payamsystem/Payam-Call-Assistant>
- **License:** Apache License 2.0
- **Credits:** Community JemRec fork reference and verification across Android 12–16
  deployments.

### 4. scrcpy (Shell Capture Engine)
- **Copyright:** 2018 Genymobile; 2018–2026 Romain Vimont
- **Repository:** <https://github.com/Genymobile/scrcpy>
- **License:** Apache License 2.0 ([shellserver/LICENSE-scrcpy](shellserver/LICENSE-scrcpy))
- **Used for:** Trimmed audio-only fork of `scrcpy-server` v4.1 (23 files under
  `shellserver/src/com/genymobile/scrcpy/`). Modifications are documented in
  [shellserver/PATCHES.md](shellserver/PATCHES.md) and marked `PATCHED:` in place.

---

## Bundled Runtime Libraries

### libadb-android
- **Copyright:** 2021 Muntashir Al-Islam
- **Repository:** <https://github.com/MuntashirAkon/libadb-android>
- **License:** Dual-licensed GPL-3.0-or-later **OR** Apache-2.0; used here under
  **Apache-2.0**. Contains files also licensed under BSD-3-Clause
  (`AdbConnection`, `AdbProtocol`, `AdbStream`, `AdbAuthenticationFailedException`)
  and MIT (`PRNGFixes`).
- **Note:** As upstream documents, `libadb-android` has not undergone a formal
  security audit.

### spake2-android (transitive dependency of libadb-android)
- **Copyright:** 2021 Muntashir Al-Islam
- **Repository:** <https://github.com/MuntashirAkon/spake2-java>
- **License:** LGPL-3.0 / LGPL-3.0-or-later (includes BoringSSL SPAKE2 under ISC,
  fiat-crypto Curve25519 under MIT, and glibc SHA-512 under LGPL-2.1-or-later).

### Bouncy Castle
- **Copyright:** 2000–2026 The Legion of the Bouncy Castle Inc.
- **Website:** <https://www.bouncycastle.org/licence.html>
- **License:** MIT License

### Conscrypt
- **Copyright:** The Android Open Source Project
- **Repository:** <https://github.com/google/conscrypt>
- **License:** Apache License 2.0
