# Integrating with Record Companion

Record Companion (`com.grinch.rivorecorder`) exposes a bound AIDL service (`IRivoRecorderService`) that lets any user-authorized dialer, phone, or call-assistant app control call recording, sync recording settings, and pull finished `.ogg` recordings captured over on-device Wireless Debugging (ADB).

> **Package & AIDL compatibility:** The Android `applicationId` (`com.grinch.rivorecorder`), Intent actions (`com.grinch.rivorecorder.action.*`), and AIDL package (`com.grinch.rivorecorder.aidl.IRivoRecorderService`) are intentionally kept stable so existing and new dialer apps share one wire-compatible contract.

---

## Security Model

1. **Per-app user consent (`REQUEST_ACCESS`):** Your app launches `com.grinch.rivorecorder.action.REQUEST_ACCESS` via `startActivityForResult`.
2. **OS-verified caller identity:** Record Companion reads your package name strictly from `Activity.getCallingPackage()` and extracts your APK's active signing certificate (`apkContentsSigners`) SHA-256 digest.
3. **Tapjacking defense:** The consent dialog enables `window.setHideOverlayWindows(true)` (API 31+) and `filterTouchesWhenObscured = true`.
4. **Per-transaction verification:** `RivoRecorderService` enforces package name + active SHA-256 signing certificate on every Binder call inside `Stub.onTransact()`. Historical rotated-out keys are rejected.
5. **Staging isolation:** `openRecordingFd` and `deleteRecordingByName` reject path separators, null bytes, non-audio extensions, and any canonical path outside the private staging directory.
6. **Instant revocation:** Users can revoke any authorized app at any time in **Record Companion → Settings → Authorized apps**.

---

## Step 1: Declare `<queries>` in `AndroidManifest.xml`

Required on Android 11+ (API 30+) for package visibility:

```xml
<queries>
    <package android:name="com.grinch.rivorecorder" />
</queries>
```

---

## Step 2: Add the AIDL Contract

Copy `IRivoRecorderService.aidl` into your app at the exact same path:

```
app/src/main/aidl/com/grinch/rivorecorder/aidl/IRivoRecorderService.aidl
```

Enable AIDL in your module's `build.gradle`:

```groovy
android {
    buildFeatures {
        aidl = true
    }
}
```

---

## Step 3: Check Installation & Request Authorization

```kotlin
fun isRecordCompanionInstalled(context: Context): Boolean =
    runCatching {
        context.packageManager.getPackageInfo("com.grinch.rivorecorder", 0)
        true
    }.getOrDefault(false)
```

Request user approval with `ActivityResultContracts.StartActivityForResult`:

```kotlin
val requestAccess = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    val granted = result.resultCode == Activity.RESULT_OK &&
        result.data?.getBooleanExtra("granted", false) == true
    if (granted) {
        bindRecorderService()
    }
}

val intent = Intent("com.grinch.rivorecorder.action.REQUEST_ACCESS").apply {
    setPackage("com.grinch.rivorecorder")
}
requestAccess.launch(intent)
```

`RESULT_OK` extras:
- `"granted"` (`Boolean`): `true`
- `"package_name"` (`String`): your verified package name
- `"cert_sha256"` (`String`): pinned 64-char lowercase hex SHA-256 digest

If your app and active signing certificate are already authorized, `RequestAccessActivity` returns `RESULT_OK` immediately without showing a dialog.

---

## Step 4: Bind to the Service

```kotlin
private var recorder: IRivoRecorderService? = null

private val connection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
        recorder = IRivoRecorderService.Stub.asInterface(service)
    }

    override fun onServiceDisconnected(name: ComponentName?) {
        recorder = null
    }
}

fun bindRecorderService(context: Context): Boolean {
    val intent = Intent("com.grinch.rivorecorder.action.BIND_RECORDER").apply {
        component = ComponentName(
            "com.grinch.rivorecorder",
            "com.grinch.rivorecorder.service.RivoRecorderService"
        )
    }
    return context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
}
```

> `bindService` succeeds before authorization because `Binder.getCallingUid()` is only valid inside Binder transactions (`onTransact`), not inside `Service.onBind()`. Any AIDL call made before approval throws `SecurityException`.

---

## Step 5: Sync Settings, Record Calls & Pull Files

All AIDL calls run synchronously over Binder — **call them off the main thread** (e.g. `Dispatchers.IO`).

### 1. Push recording settings
Push your dialer's recording preferences whenever the user changes them or on connect:

```kotlin
recorder?.syncConfig(
    autoRecordEnabled = true,
    exactCallTracking = true,
    afterCallNotification = false,
    autoDeleteShortSec = 0,
    autoDeleteDays = 0,
)
```

- For **manual / contact-rule recording**, set `autoRecordEnabled = false` and call `startRecording(phoneNumber, contactName, isIncoming)` when a matching call connects, then `stopRecording()` when it ends.
- For **auto-record with exclusions**, set `autoRecordEnabled = true` and call `skipCurrentCall()` when a call matches an exclusion rule.

### 2. Pull finished recordings from staging
After a call ends, Record Companion muxes the recording into a private staging directory and broadcasts `com.grinch.rivorecorder.STATUS_CHANGED`. Pull staged files into your app's storage:

```kotlin
val names = recorder?.listRecordingNames().orEmpty()
for (name in names) {
    val pfd = recorder?.openRecordingFd(name) ?: continue
    pfd.use { descriptor ->
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            // Copy bytes into your dialer's MediaStore / recordings folder
        }
    }
    // Only delete if your app is the primary dialer owning the recording import
    recorder?.deleteRecordingByName(name)
}
```

### 3. Open setup UI & listen for status broadcasts
- **Open setup / troubleshooting UI:**
  ```kotlin
  val openIntent = Intent("com.grinch.rivorecorder.action.OPEN_RECORDER").apply {
      setPackage("com.grinch.rivorecorder")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  context.startActivity(openIntent)
  ```
- **Listen for status and new-recording broadcasts:**
  Record Companion sends an explicit package-targeted broadcast `com.grinch.rivorecorder.STATUS_CHANGED` to **every** authorized app whenever daemon readiness, OEM checklist status, or a newly staged recording changes. Register a receiver and re-query `isAdbConnected()`, `isOemBackgroundReady()`, and `listRecordingNames()`.

---

## Step 6: Multiple Dialers & Companion Apps

Multiple authorized apps can be installed and bound to Record Companion at the same time:

- **Active session ownership:** When an authorized app starts a recording via `startRecording(...)`, Record Companion records that caller's UID as the session owner. Another authorized app cannot overwrite caller metadata, stop, or skip that active session (`startRecording` returns `-1`, `stopRecording` returns `null`). Auto-recorded daemon sessions (`ownerUid == 0`) can be stopped or skipped by any authorized app.
- **Broadcast delivery:** Every authorized app receives explicit `com.grinch.rivorecorder.STATUS_CHANGED` broadcasts (unauthorized apps never receive them).
- **Opening the dialer:** Tapping **Open Dialer** / **Recording Settings** inside Record Companion launches the device's current default Phone app (`TelecomManager.defaultDialerPackage`) if it is authorized, otherwise the first installed authorized app.
- **Shared staging queue:** Because Android allows only one default Dialer (`ROLE_DIALER`) at a time, the active dialer should own `syncConfig(...)` and `deleteRecordingByName(...)`. Secondary authorized apps (e.g., backup or transcription tools) should read via `openRecordingFd(name)` **without** calling `deleteRecordingByName(name)`, or rely on **Settings → External sync folder (SAF)**.

---

## Step 7: AIDL Method Reference

| Method | Returns | Description |
|---|---|---|
| `isAdbConnected()` | `boolean` | `true` when the shell capture daemon is running and reachable. |
| `isRecording()` | `boolean` | `true` while a call recording is active. |
| `startRecording(phoneNumber, contactName, isIncoming)` | `int` | `0` = started, `-1` = refused (no active call, mode off, or owned by another client), `-2` = daemon not running. |
| `stopRecording()` | `String?` | Stops recording and returns the staged filename (or `null`). |
| `getRecordingDurationMs()` | `long` | Elapsed duration of the active recording in milliseconds. |
| `getActiveBackend()` | `String` | Currently `"SHELL_ADB"`. |
| `isAutoRecordEnabled()` | `boolean` | Whether automatic call recording is enabled. |
| `setAutoRecordEnabled(enabled)` | `void` | Enables or disables automatic call recording. |
| `syncConfig(autoRecord, exactTracking, afterCallNotif, deleteShortSec, deleteDays)` | `void` | Syncs recording preferences and retention policy. |
| `skipCurrentCall()` | `void` | Skips recording the currently active call and clears the notification. |
| `getSetupStepCode()` | `int` | Current setup step ordinal. |
| `isOemBackgroundReady()` | `boolean` | Whether critical OEM battery/background checks pass. |
| `getOemReadinessSummary()` | `String` | Human-readable summary of OEM background readiness. |
| `restartDaemon()` | `boolean` | Restarts the shell capture daemon and returns `true` on success. |
| `listRecordingNames()` | `String[]` | Lists staged recording filenames. |
| `openRecordingFd(fileName)` | `ParcelFileDescriptor?` | Opens a read-only file descriptor to stream/copy a recording. Always close the PFD. |
| `deleteRecordingByName(fileName)` | `boolean` | Deletes a staged recording by filename. |
| `cleanupOlderThanDays(maxAgeDays)` | `int` | Deletes recordings older than `maxAgeDays`, returning deleted count. |
| `getLiveAudioLevel()` | `int` | Live audio meter level (`0..1000`) during an active recording. |

> The trailing v2 methods (`getVoipApps`, `setVoipApps`, `isAnsweringMachineEnabled`, `syncAnsweringMachineConfig`, `getGreetingSizeBytes`, `startGreetingRecording`, `stopGreetingRecording`, `saveRecordedGreeting`, `deleteGreeting`, `sendAnsweringGoAhead`, `sendAnsweringHandover`) remain at the end of the AIDL file as safe no-ops to preserve Binder transaction codes. Never reorder existing methods.

---

## Error Handling

- **`SecurityException`:** Your app is not authorized or its signing key changed. Prompt the user via `REQUEST_ACCESS`.
- **`DeadObjectException` / `onBindingDied`:** Record Companion was killed or updated; re-bind the service.
- **Return code `-2` from `startRecording`:** The ADB daemon is not running. Launch `com.grinch.rivorecorder.action.OPEN_RECORDER` so the user can complete Wireless Debugging setup.
