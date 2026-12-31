# Record Companion

Android call-recording companion app powered by on-device Wireless Debugging (ADB). No root, no PC, no Shizuku.

Any dialer or phone app can bind to it after the user approves access, control call recordings, get live state callbacks, and pull finished `.ogg` files.

## Download

Get the latest APK, demo app, and client `.aar` from [GitHub Releases](https://github.com/user-grinch/RecordCompanion/releases/tag/latest).

## What dialer apps can do

Once approved by the user via `REQUEST_ACCESS` (pinned by package name and active APK SHA-256 certificate), a connected dialer can:

- Start, stop, or skip call recordings (`startRecording`, `stopRecording`, `skipCurrentCall`)
- Receive push callbacks for state changes (`IDLE`, `RECORDING`, `FINALIZING`), finished files (`onRecordingReady`), errors (`onError`), and `STATUS_CHANGED` broadcasts
- Sync recording settings and auto-delete rules (`syncConfig`, `setAutoRecordEnabled`)
- List, stream (`openRecordingFd`), delete, and clean up staged `.ogg` recordings
- Read live audio levels, check ADB/OEM background readiness, restart the daemon, or open the setup screen

## Modules

- `:app` - Record Companion (`com.grinch.rivorecorder`)
- `:client` - Kotlin client library (`io.github.user-grinch:record-companion-client`)
- `:demo` - Small Compose tester app using `:client`
- `shellserver/` - Audio-only shell capture daemon (`jemrec-capture.jar`)

## Integrating a dialer

```kotlin
dependencies {
    implementation("io.github.user-grinch:record-companion-client:1.2.0")
}
```

See [CONNECTING.md](CONNECTING.md) for setup, submodule usage, push callbacks, multi-dialer behavior, and raw AIDL docs.

## Building

Requires Android SDK (`platforms;android-36`, `platforms;android-37.0`, `build-tools;36.0.0`) and JDK 17+ (JDK 21 for reproducible `shellserver` builds).

```bash
./gradlew :client:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:assembleDebug :client:assembleRelease :demo:assembleDebug
```

## Verifying releases

```bash
sha256sum -c RecordCompanion.apk.sha256
```

Signing certificate SHA-256:
```text
A8:FE:B9:0F:2A:33:41:C0:43:15:BF:E2:E0:BC:B6:39:B4:22:00:61:85:CA:41:CC:68:DF:CD:21:F2:0F:BA:18
```

## Contributing

Please contribute fixes and OEM workarounds back here instead of maintaining separate forks so all connected dialers benefit.

For AIDL changes, open an issue first and only append new methods to the end of `IRivoRecorderService.aidl` so existing dialers keep working.

## License & Credits

[Apache License 2.0](LICENSE). Full notices are in [NOTICE.md](NOTICE.md).

- [jemcik/JemRec](https://github.com/jemcik/JemRec) (Apache-2.0)
- [Khaledhassan12/JOSEPH](https://github.com/Khaledhassan12/JOSEPH) (Apache-2.0)
- [payamsystem/Payam-Call-Assistant](https://github.com/payamsystem/Payam-Call-Assistant) (Apache-2.0)
- [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) v4.1 (Apache-2.0)
- [MuntashirAkon/libadb-android](https://github.com/MuntashirAkon/libadb-android) (GPL-3.0-or-later OR Apache-2.0; used under Apache-2.0)
- [MuntashirAkon/spake2-java](https://github.com/MuntashirAkon/spake2-java) (`spake2-android`, LGPL-3.0)
- [Bouncy Castle](https://www.bouncycastle.org/licence.html) (MIT)
- [Conscrypt](https://github.com/google/conscrypt) (Apache-2.0)
- [AndroidX](https://developer.android.com/jetpack) & [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) (Apache-2.0)
