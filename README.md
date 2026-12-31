# Record Companion

Android call-recording companion app using on-device Wireless Debugging (ADB). No root, no PC, no Shizuku.

Exposes a user-authorized AIDL service so any compatible dialer or phone app can record calls and pull finished `.ogg` recordings.

## Download
You can download latest version from [here](https://github.com/user-grinch/RecordCompanion/releases/tag/latest)

## How it works

1. Pair once via on-device Wireless Debugging (`libadb-android` + Conscrypt).
2. The shell capture daemon (`shellserver/`, audio-only fork of `scrcpy` v4.1) records call audio and hands it to the app over an authenticated loopback socket.
3. Client apps request access through `com.grinch.rivorecorder.action.REQUEST_ACCESS`. Each approved app is pinned by package name and active APK SHA-256 signing certificate and can be revoked in **Settings -> Authorized apps**.

## Integrating a dialer

See [CONNECTING.md](CONNECTING.md) for the AIDL contract, authorization flow, status broadcasts, and multi-dialer behavior.

## Building

Requires Android SDK (`platforms;android-36`, `platforms;android-37.0`, `build-tools;36.0.0`) and JDK 17+ (JDK 21 recommended for reproducible `shellserver` builds).

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

`preBuild` runs `./shellserver/build.sh` and copies `jemrec-capture.jar` into `app/src/main/assets/`.

## Verifying releases

Each GitHub Release includes `RecordCompanion.apk` and `RecordCompanion.apk.sha256`:

```bash
sha256sum -c RecordCompanion.apk.sha256
```

Official release APK signing certificate (SHA-256):
```text
A8:FE:B9:0F:2A:33:41:C0:43:15:BF:E2:E0:BC:B6:39:B4:22:00:61:85:CA:41:CC:68:DF:CD:21:F2:0F:BA:18
```

## Contributing

Record Companion is meant to be shared across dialers — please contribute fixes and improvements back here instead of keeping separate forks so all connected dialers and users benefit.

PRs and issues are welcome, especially for:
- OEM background/autostart fixes and Android version compatibility
- Security or IPC improvements
- Translations (`app/src/main/res/values-*/strings.xml`)

If you want to add AIDL methods, open an issue first and only append to the end of `IRivoRecorderService.aidl` so existing dialers don't break. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` before opening a PR.

## License & Credits

Licensed under the [Apache License 2.0](LICENSE). Full third-party notices are in [NOTICE.md](NOTICE.md).

Credits:
- [jemcik/JemRec](https://github.com/jemcik/JemRec) (Apache-2.0)
- [Khaledhassan12/JOSEPH](https://github.com/Khaledhassan12/JOSEPH) (Apache-2.0)
- [payamsystem/Payam-Call-Assistant](https://github.com/payamsystem/Payam-Call-Assistant) (Apache-2.0)
- [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) v4.1 (Apache-2.0)
- [MuntashirAkon/libadb-android](https://github.com/MuntashirAkon/libadb-android) (GPL-3.0-or-later OR Apache-2.0; used under Apache-2.0, with BSD-3-Clause & MIT files)
- [MuntashirAkon/spake2-java](https://github.com/MuntashirAkon/spake2-java) (`spake2-android`, LGPL-3.0)
- [Bouncy Castle](https://www.bouncycastle.org/licence.html) (MIT)
- [Conscrypt](https://github.com/google/conscrypt) (Apache-2.0)
- [AndroidX](https://developer.android.com/jetpack) & [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) (Apache-2.0)
