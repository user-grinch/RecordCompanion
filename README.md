# Record Companion

Android call-recording companion app powered by on-device Wireless Debugging (ADB). No root, no PC, no Shizuku.

Any dialer or phone app can integrate with it via the `:client` library to control call recordings, receive live state updates, and pull finished `.ogg` recordings.

## Download

- [Latest APK, Demo App, and Client AAR](https://github.com/user-grinch/RecordCompanion/releases/tag/latest)

## Features for Dialer Apps

After the user approves your app through `REQUEST_ACCESS` (pinned by package name and active APK SHA-256 certificate), your dialer can:

- Start, stop, or skip call recordings
- Receive push callbacks for state changes (`IDLE`, `RECORDING`, `FINALIZING`), finished files (`onRecordingReady`), errors, and `STATUS_CHANGED` broadcasts
- Sync recording settings and auto-delete rules
- List, stream (`openRecordingFd`), delete, and clean up staged `.ogg` recordings
- Read live audio levels, check ADB and OEM background readiness, restart the daemon, or open the setup screen

## Integration

Add the client library from Maven Central:

```kotlin
dependencies {
    implementation("io.github.user-grinch:record-companion-client:1.2.0")
}
```

Full setup, usage, and multi-dialer behavior are in [CONNECTING.md](CONNECTING.md). See `:demo` for a minimal working example.

## Project Structure

- `:app` - Record Companion (`com.grinch.rivorecorder`)
- `:client` - Kotlin client library (`io.github.user-grinch:record-companion-client`)
- `:demo` - Minimal Compose tester app using `:client`
- `shellserver/` - Audio-only shell capture daemon (`jemrec-capture.jar`)

## Building

Requires Android SDK (`platforms;android-36`, `platforms;android-37.0`, `build-tools;36.0.0`) and JDK 17+ (JDK 21 for reproducible `shellserver` builds).

```bash
./gradlew :client:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:assembleDebug :client:assembleRelease :demo:assembleDebug
```

## Verifying Releases

```bash
sha256sum -c RecordCompanion.apk.sha256
```

Official APK signing certificate (SHA-256):
```text
A8:FE:B9:0F:2A:33:41:C0:43:15:BF:E2:E0:BC:B6:39:B4:22:00:61:85:CA:41:CC:68:DF:CD:21:F2:0F:BA:18
```

## Contributing

Please contribute fixes and OEM workarounds here instead of maintaining separate forks so all connected dialers benefit.

For AIDL changes, open an issue first and only append new methods to the end of `IRivoRecorderService.aidl` to keep backward compatibility.

## License & Credits

Licensed under [Apache License 2.0](LICENSE). Full third-party notices are in [NOTICE.md](NOTICE.md).

- [jemcik/JemRec](https://github.com/jemcik/JemRec) (Apache-2.0)
- [Khaledhassan12/JOSEPH](https://github.com/Khaledhassan12/JOSEPH) (Apache-2.0)
- [payamsystem/Payam-Call-Assistant](https://github.com/payamsystem/Payam-Call-Assistant) (Apache-2.0)
- [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy) v4.1 (Apache-2.0)
- [MuntashirAkon/libadb-android](https://github.com/MuntashirAkon/libadb-android) (GPL-3.0-or-later OR Apache-2.0; used under Apache-2.0)
- [MuntashirAkon/spake2-java](https://github.com/MuntashirAkon/spake2-java) (`spake2-android`, LGPL-3.0)
- [Bouncy Castle](https://www.bouncycastle.org/licence.html) (MIT)
- [Conscrypt](https://github.com/google/conscrypt) (Apache-2.0)
- [AndroidX](https://developer.android.com/jetpack) & [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) (Apache-2.0)
