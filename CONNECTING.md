# Integrating with Record Companion

Record Companion (`com.grinch.rivorecorder`) lets any user-authorized dialer or phone app control call recording, sync settings, receive push state/error updates, and pull finished `.ogg` recordings.

See `:demo` ([DemoActivity.kt](demo/src/main/java/com/grinch/rivorecorder/demo/DemoActivity.kt)) for a complete working example.

---

## Option 1: Client Library (Recommended)

### Gradle (Maven Central)

```kotlin
dependencies {
    implementation("io.github.user-grinch:record-companion-client:1.2.0")
}
```

### Or Git Submodule (`includeBuild`)

```kotlin
// settings.gradle.kts
includeBuild("external/RecordCompanion") {
    dependencySubstitution {
        substitute(module("io.github.user-grinch:record-companion-client"))
            .using(project(":client"))
    }
}
```

The `:client` library automatically merges `<queries><package android:name="com.grinch.rivorecorder" /></queries>`, bundles `IRivoRecorderService.aidl` + `IRecorderCallback.aidl`, and adds consumer R8 keep rules.

### Usage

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

// 1. Request one-time user consent (pinned by package + active APK SHA-256)
if (client.isInstalled()) {
    accessLauncher.launch(client.createRequestAccessIntent())
}

// 2. Observe push state and events (no polling needed)
lifecycleScope.launch {
    client.recordingState.collect { snapshot ->
        // snapshot.state: IDLE, RECORDING, FINALIZING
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

// 3. Control recording & sync config (all suspend on Dispatchers.IO)
client.syncConfig(RecorderConfig(autoRecordEnabled = true, exactCallTracking = true))
val code = client.startRecording(phoneNumber, contactName, isIncoming)
val stagedFile = client.stopRecording()
client.skipCurrentCall()

// 4. Pull staged recording
suspend fun pullRecording(client: RecordCompanionClient, name: String) {
    client.openRecordingFd(name)?.use { pfd ->
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            // Copy bytes into your dialer's storage / MediaStore
        }
    }
    client.deleteRecordingByName(name)
}

// 5. Release when done
client.close()
```

If `client.isAdbConnected()` is `false` or `startRecording(...)` returns `-2`, open the companion UI so the user can finish Wireless Debugging setup:

```kotlin
context.startActivity(client.createOpenRecorderIntent())
```

---

## Option 2: Direct AIDL (without `:client`)

If you prefer not to add a dependency:
1. Add `<queries><package android:name="com.grinch.rivorecorder" /></queries>` to `AndroidManifest.xml`.
2. Copy `IRivoRecorderService.aidl` and `IRecorderCallback.aidl` from `client/src/main/aidl/com/grinch/rivorecorder/aidl/` into the same package path and enable `buildFeatures { aidl = true }`.
3. Launch `com.grinch.rivorecorder.action.REQUEST_ACCESS` (`setPackage("com.grinch.rivorecorder")`) with `startActivityForResult`.
4. Bind to `com.grinch.rivorecorder` / `com.grinch.rivorecorder.service.RivoRecorderService` (`action = com.grinch.rivorecorder.action.BIND_RECORDER`) and call `registerCallback(...)`.

---

## Security & Multi-Dialer Behavior

- **Per-app consent & cert pinning:** `RequestAccessActivity` verifies the caller via `Activity.getCallingPackage()`, protects the dialog against tapjacking (`setHideOverlayWindows` + `filterTouchesWhenObscured`), and pins the caller's active APK SHA-256 certificate (`apkContentsSigners`). Every Binder transaction checks both package name and certificate.
- **Revocation:** Users can revoke any authorized app in **Record Companion -> Settings -> Authorized apps**.
- **Session ownership:** Manual recordings started via `startRecording(...)` are owned by the calling UID. Another authorized dialer cannot overwrite metadata, stop, or skip an active session owned by a different app.
- **Broadcasts & staging:** `com.grinch.rivorecorder.STATUS_CHANGED` is sent explicitly (`setPackage`) to every authorized app. Only the active default dialer (`ROLE_DIALER`) should call `syncConfig(...)` and `deleteRecordingByName(...)`; secondary authorized apps (e.g. backup tools) should read via `openRecordingFd` without deleting, or rely on **Settings -> External sync folder (SAF)**.
- **Backward compatibility:** Contract v3 (`registerCallback`, `unregisterCallback`) is appended at the end of `IRivoRecorderService.aidl` so older clients and companions continue working without changes.

---

## AIDL Method Reference

| Method | Returns | Description |
|---|---|---|
| `isAdbConnected()` | `boolean` | `true` when the shell capture daemon is running. |
| `isRecording()` | `boolean` | `true` while a recording is active. |
| `startRecording(phone, name, isIncoming)` | `int` | `0` = started, `-1` = refused / busy, `-2` = daemon offline. |
| `stopRecording()` | `String?` | Stops recording and returns the staged filename. |
| `getRecordingDurationMs()` | `long` | Elapsed recording duration in ms. |
| `getActiveBackend()` | `String` | `"SHELL_ADB"`. |
| `isAutoRecordEnabled()` / `setAutoRecordEnabled(b)` | `boolean` / `void` | Gets or sets auto-record mode. |
| `syncConfig(...)` | `void` | Syncs auto-record, exact tracking, notification, and retention settings. |
| `skipCurrentCall()` | `void` | Skips recording the active call. |
| `getSetupStepCode()` | `int` | Current setup step ordinal. |
| `isOemBackgroundReady()` / `getOemReadinessSummary()` | `boolean` / `String` | OEM battery/background readiness status. |
| `restartDaemon()` | `boolean` | Restarts the shell capture daemon. |
| `listRecordingNames()` | `String[]` | Lists staged `.ogg` filenames. |
| `openRecordingFd(fileName)` | `ParcelFileDescriptor?` | Read-only FD for a staged recording. Always close it. |
| `deleteRecordingByName(fileName)` | `boolean` | Deletes a staged recording. |
| `cleanupOlderThanDays(days)` | `int` | Deletes recordings older than `days`. |
| `getLiveAudioLevel()` | `int` | Live meter level (`0..1000`) while recording. |
| `registerCallback(cb)` / `unregisterCallback(cb)` | `void` | Subscribes to push `onStateChanged`, `onRecordingReady`, and `onError` callbacks. |
