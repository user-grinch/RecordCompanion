# Connecting Your Dialer to Record Companion

Record Companion (`com.grinch.rivorecorder`) provides a Kotlin client library (`io.github.user-grinch:record-companion-client`) that wraps authorization, service binding, push callbacks, and recording file transfer.

See [DemoActivity.kt](demo/src/main/java/com/grinch/rivorecorder/demo/DemoActivity.kt) for a full working example.

## Setup

Add the dependency from Maven Central:

```kotlin
dependencies {
    implementation("io.github.user-grinch:record-companion-client:1.2.0")
}
```

Or use this repo as a Git submodule with `includeBuild`:

```kotlin
// settings.gradle.kts
includeBuild("external/RecordCompanion") {
    dependencySubstitution {
        substitute(module("io.github.user-grinch:record-companion-client"))
            .using(project(":client"))
    }
}
```

The library automatically merges `<queries><package android:name="com.grinch.rivorecorder" /></queries>` and R8 keep rules into your app.

## Usage

### 1. Request access and bind

```kotlin
val client = RecordCompanionClient(context)

val accessLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { res ->
    val result = RecordCompanionClient.parseAccessResult(res.resultCode, res.data)
    if (result.granted) {
        client.bind()
    }
}

if (client.isInstalled()) {
    accessLauncher.launch(client.createRequestAccessIntent())
}
```

If your app and active signing certificate are already approved, `REQUEST_ACCESS` returns `RESULT_OK` immediately without showing a dialog.

### 2. Observe push state and events

```kotlin
lifecycleScope.launch {
    client.recordingState.collect { snapshot ->
        // snapshot.state: IDLE, RECORDING, PAUSED, FINALIZING
        // snapshot.durationMs, snapshot.activeFileName
    }
}

lifecycleScope.launch {
    client.events.collect { event ->
        when (event) {
            is CompanionEvent.RecordingReady -> pullRecording(client, event.fileName)
            is CompanionEvent.Error -> handleError(event.error, event.message)
            CompanionEvent.StatusChanged -> refreshStatus(client)
        }
    }
}
```

### 3. Sync settings and control recordings

All client methods suspend on `Dispatchers.IO`:

```kotlin
client.syncConfig(
    RecorderConfig(
        autoRecordEnabled = true,
        exactCallTracking = true,
        afterCallNotification = false,
        autoDeleteShortSec = 0,
        autoDeleteDays = 0,
    )
)

val code = client.startRecording(phoneNumber, contactName, isIncoming)
client.pauseRecording()
client.resumeRecording()
val stagedFile = client.stopRecording()
client.skipCurrentCall()
```

If `client.isAdbConnected()` is `false` or `startRecording(...)` returns `-2`, open the companion UI so the user can finish Wireless Debugging setup:

```kotlin
context.startActivity(client.createOpenRecorderIntent())
```

### 4. Pull staged recordings

```kotlin
suspend fun pullRecording(client: RecordCompanionClient, name: String) {
    client.openRecordingFd(name)?.use { pfd ->
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            // Copy bytes into your app's storage / MediaStore
        }
    }
    client.deleteRecordingByName(name)
}
```

Call `client.close()` when your dialer is done with the client.

## Security & Multi-Dialer Behavior

- **Consent & cert pinning:** `RequestAccessActivity` reads the caller package strictly from `Activity.getCallingPackage()`, blocks overlays/tapjacking, and pins the caller's active APK SHA-256 certificate (`apkContentsSigners`). Every Binder call verifies both package name and certificate.
- **Revocation:** Users can revoke any authorized app at any time in **Record Companion -> Settings -> Authorized apps**.
- **Session ownership & isolation:** Recordings started via `startRecording(...)` belong to the calling app. Another authorized app cannot overwrite metadata, pause, resume, stop, skip, inspect state/duration/level, or receive callbacks/staged files for a session owned by a different app.
- **Per-app config isolation:** `syncConfig(...)` and `setAutoRecordEnabled(...)` are stored per authorized app package so one client cannot overwrite another client's preferences. Only the active default dialer (`ROLE_DIALER`) or active session owner updates the global daemon defaults.

## Client API Reference

| Method | Returns | Description |
|---|---|---|
| `isInstalled()` / `installedVersionCode()` | `Boolean` / `Long` | Checks if Record Companion is installed and its version code. |
| `createRequestAccessIntent()` | `Intent` | Opens the one-time user consent dialog. |
| `createOpenRecorderIntent()` | `Intent` | Opens Record Companion setup/settings UI. |
| `bind()` / `unbind()` / `close()` | `Boolean` / `Unit` | Manages the service connection, push callback, and broadcast receiver. |
| `isAdbConnected()` | `Boolean` | `true` when the shell capture daemon is running. |
| `isRecording()` / `getRecordingDurationMs()` | `Boolean` / `Long` | Active recording status and elapsed duration. |
| `startRecording(phone, name, isIncoming)` | `Int` | `0` = started/resumed, `-1` = refused/busy, `-2` = daemon offline. |
| `pauseRecording()` / `resumeRecording()` / `isPaused()` | `Boolean` | Pauses/resumes an active recording mid-call without closing the file. |
| `stopRecording()` | `String?` | Stops recording and returns the staged filename. |
| `skipCurrentCall()` | `Boolean` | Skips recording the active call. |
| `syncConfig(config)` / `setAutoRecordEnabled(b)` | `Boolean` | Syncs recording preferences and retention rules. |
| `getSetupStepCode()` / `isOemBackgroundReady()` | `Int` / `Boolean` | Companion setup step and OEM background readiness. |
| `getOemReadinessSummary()` / `restartDaemon()` | `String` / `Boolean` | OEM readiness summary and daemon restart. |
| `listRecordingNames()` | `List<String>` | Lists staged `.ogg` filenames. |
| `openRecordingFd(name)` | `ParcelFileDescriptor?` | Read-only FD for a staged recording. Always close it. |
| `deleteRecordingByName(name)` | `Boolean` | Deletes a staged recording after import. |
| `cleanupOlderThanDays(days)` | `Int` | Deletes recordings older than `days`. |
| `getLiveAudioLevel()` | `Int` | Live audio meter level (`0..1000`) while recording. |
