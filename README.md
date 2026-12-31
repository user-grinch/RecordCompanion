# Record Companion

Android call-recording companion app using on-device Wireless Debugging (ADB). No root, no PC, no Shizuku.

Exposes a user-authorized AIDL service and a Kotlin client library (`:client`) so any dialer or phone app can record calls, receive push state/error updates, and pull finished `.ogg` recordings.

## Download
You can download latest version from [here](https://github.com/user-grinch/RecordCompanion/releases/tag/latest)

## Modules

- `:app` — Record Companion Android app (`com.grinch.rivorecorder`)
- `:client` — Lightweight Kotlin client library (`io.github.user-grinch:record-companion-client`) wrapping `REQUEST_ACCESS`, `ServiceConnection`, push callbacks (`IRecorderCallback`), `STATUS_CHANGED`, and AIDL methods
- `:demo` — Minimal Compose tester app showing end-to-end integration with `:client`
- `shellserver/` — Audio-only shell capture daemon (`jemrec-capture.jar`)

## What controls this provides to dialer apps

Once the user approves your dialer via `REQUEST_ACCESS` (pinned by package name + active APK SHA-256 certificate), your app can:

- **Control recordings:** start manual/rule-based recording (`startRecording`), stop (`stopRecording`), or skip an auto-recorded call (`skipCurrentCall`)
- **Receive live push updates:** `onStateChanged` (`IDLE`, `RECORDING`, `FINALIZING`), `onRecordingReady(fileName)`, `onError(code, message)`, and `STATUS_CHANGED` broadcasts
- **Sync dialer settings:** push auto-record mode, exact call tracking, after-call notification flag, and short-call / max-age auto-delete rules (`syncConfig`, `setAutoRecordEnabled`)
- **Pull & manage recordings:** list staged `.ogg` files (`listRecordingNames`), stream them via read-only `ParcelFileDescriptor` (`openRecordingFd`), delete after import (`deleteRecordingByName`), and run retention cleanup (`cleanupOlderThanDays`)
- **Monitor & recover daemon:** read live audio level (`getLiveAudioLevel`), check ADB daemon status (`isAdbConnected`), check setup step & OEM background readiness (`getSetupStepCode`, `isOemBackgroundReady`), restart the daemon (`restartDaemon`), or open the setup screen (`OPEN_RECORDER`)

## Integrating a dialer

Add the client library from Maven Central (no extra repository needed):

```kotlin
dependencies {
    implementation("io.github.user-grinch:record-companion-client:1.2.0")
}
```

Or include this repo as a Git submodule / composite build (`includeBuild`). See [CONNECTING.md](CONNECTING.md) for the full client API, push callback events, multi-dialer rules, and raw AIDL reference.

## Building

Requires Android SDK (`platforms;android-36`, `platforms;android-37.0`, `build-tools;36.0.0`) and JDK 17+ (JDK 21 recommended for reproducible `shellserver` builds).

```bash
./gradlew :client:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:assembleDebug :client:assembleRelease :demo:assembleDebug
```

`preBuild` runs `./shellserver/build.sh` and copies `jemrec-capture.jar` into `app/src/main/assets/`.

## Verifying releases

Each GitHub Release includes `RecordCompanion.apk`, `RecordCompanion.apk.sha256`, and `record-companion-client.aar`:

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

If you want to add AIDL methods, open an issue first and only append to the end of `IRivoRecorderService.aidl` so existing dialers don't break. Run `./gradlew :client:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug` before opening a PR.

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
