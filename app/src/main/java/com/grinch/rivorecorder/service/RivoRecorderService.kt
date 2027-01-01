/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteCallbackList
import android.os.SystemClock
import android.telecom.TelecomManager
import android.util.Log
import com.grinch.rivorecorder.MainActivity
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.aidl.IRecorderCallback
import com.grinch.rivorecorder.aidl.IRivoRecorderService
import com.grinch.rivorecorder.calls.ClientRecorderConfig
import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.client.RecordCompanionContract
import com.grinch.rivorecorder.daemon.DaemonClient
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.setup.Setup
import com.grinch.rivorecorder.system.OemReadinessHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RivoRecorderService : Service() {

    companion object {
        private const val TAG = "RivoRecorderService"
        private const val CHANNEL_ID = "rivo_call_recording"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_BIND_RECORDER = "com.grinch.rivorecorder.action.BIND_RECORDER"
        const val ACTION_CALL_STARTED = "com.grinch.rivorecorder.CALL_STARTED"
        const val ACTION_CALL_ENDED = "com.grinch.rivorecorder.CALL_ENDED"
        const val ACTION_CABLE = "com.grinch.rivorecorder.CABLE"
        const val ACTION_BACKGROUND_KILLED = "com.grinch.rivorecorder.BACKGROUND_KILLED"
        const val ACTION_MESSAGE_STARTED = "com.grinch.rivorecorder.MESSAGE_STARTED"
        const val ACTION_MESSAGE_TAKEN = "com.grinch.rivorecorder.MESSAGE_TAKEN"
        const val ACTION_RECONNECT_DAEMON = "com.grinch.rivorecorder.action.RECONNECT_DAEMON"
        private const val WATCHDOG_CHANNEL_ID = "rivo_recorder_watchdog"
        private const val WATCHDOG_NOTIFICATION_ID = 1002
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeForegroundTasks = AtomicInteger(0)
    private val reconcileInFlight = AtomicBoolean(false)
    private val sessionLock = Any()
    private val callbacks = RemoteCallbackList<IRecorderCallback>()

    private data class CallSessionSnapshot(
        val incoming: Boolean,
        val phoneNumber: String?,
        val contactName: String?,
        val recfile: String?,
        val skipped: Boolean,
        val ownerUid: Int,
        val ownerKey: String?,
        val minShortSecOverride: Int?,
    )

    @Volatile
    private var isRecordingActive = false

    @Volatile
    private var isRecordingPaused = false

    @Volatile
    private var recordingStartTime = 0L

    @Volatile
    private var accumulatedDurationMs = 0L

    @Volatile
    private var activeCallIncoming = false

    @Volatile
    private var activeCallPhoneNumber: String? = null

    @Volatile
    private var activeCallContactName: String? = null

    @Volatile
    private var currentRecfile: String? = null

    @Volatile
    private var skipRequestedForActiveCall = false

    @Volatile
    private var activeSessionOwnerUid = 0

    @Volatile
    private var activeSessionOwnerKey: String? = null

    @Volatile
    private var activeSessionShortSecOverride: Int? = null

    @Volatile
    private var latestStartId = 0

    @Volatile
    private var activeNotificationText: String? = null

    @Volatile
    private var recordingChannelCreated = false

    @Volatile
    private var watchdogChannelCreated = false

    private val binder = object : IRivoRecorderService.Stub() {
        override fun onTransact(
            code: Int,
            data: android.os.Parcel,
            reply: android.os.Parcel?,
            flags: Int
        ): Boolean {
            if (code != INTERFACE_TRANSACTION && code != PING_TRANSACTION) {
                CallerVerifier.enforceAuthorizedCaller(this@RivoRecorderService)
            }
            return super.onTransact(code, data, reply, flags)
        }

        override fun isAdbConnected(): Boolean {
            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(2_000L) {
                        DaemonLauncher.isRunningConfirmed(this@RivoRecorderService)
                    } ?: false
                }
            } catch (_: Exception) {
                false
            }
        }

        override fun isRecording(): Boolean {
            val callerUid = Binder.getCallingUid()
            return synchronized(sessionLock) {
                isRecordingActive && canInspectActiveSessionLocked(callerUid)
            }
        }

        override fun startRecording(phoneNumber: String?, contactName: String?, isIncoming: Boolean): Int {
            val callerUid = Binder.getCallingUid()
            val callerKey = resolveCallerKey(callerUid)
            Log.i(TAG, "AIDL startRecording: uid=$callerUid, pkg=$callerKey, incoming=$isIncoming, hasNumber=${!phoneNumber.isNullOrBlank()}")
            val resumeExisting = synchronized(sessionLock) {
                if (isRecordingActive && activeSessionOwnerUid != 0 && activeSessionOwnerUid != callerUid) {
                    Log.w(TAG, "AIDL startRecording refused: active session owned by uid=$activeSessionOwnerUid (caller=$callerUid)")
                    notifyError(
                        RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER,
                        "Active recording is owned by another app",
                        targetUid = callerUid,
                    )
                    return -1
                }
                if (isRecordingActive && isRecordingPaused && (activeSessionOwnerUid == 0 || activeSessionOwnerUid == callerUid)) {
                    true
                } else {
                    val clientCfg = RecorderSettings.getClientConfig(this@RivoRecorderService, callerKey)
                    skipRequestedForActiveCall = false
                    activeSessionOwnerUid = callerUid
                    activeSessionOwnerKey = callerKey
                    activeSessionShortSecOverride = clientCfg?.autoDeleteShortSec
                    activeCallIncoming = isIncoming
                    activeCallPhoneNumber = phoneNumber?.ifBlank { null }
                    activeCallContactName = contactName?.ifBlank { null }
                    false
                }
            }

            if (resumeExisting) {
                return if (resumeRecordingInternal(callerUid)) 0 else -1
            }

            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(8_000L) {
                        if (!DaemonLauncher.isRunningConfirmed(this@RivoRecorderService)) {
                            Log.w(TAG, "AIDL startRecording failed: daemon not running")
                            synchronized(sessionLock) {
                                isRecordingActive = false
                                isRecordingPaused = false
                                accumulatedDurationMs = 0L
                                activeSessionOwnerUid = 0
                                activeSessionOwnerKey = null
                                activeSessionShortSecOverride = null
                            }
                            notifyError(
                                RecordCompanionContract.ERROR_DAEMON_OFFLINE,
                                "Shell capture daemon is not running",
                                targetUid = callerUid,
                            )
                            return@withTimeoutOrNull -2
                        }

                        val clientCfg = RecorderSettings.getClientConfig(this@RivoRecorderService, callerKey)
                        DaemonClient.syncMode(this@RivoRecorderService)
                        DaemonClient.syncTracking(
                            this@RivoRecorderService,
                            clientCfg?.exactCallTracking
                                ?: RecorderSettings.isExactCallTracking(this@RivoRecorderService)
                        )

                        val recfile = DaemonClient.startOnDemand(this@RivoRecorderService)
                        if (recfile != null) {
                            val title = synchronized(sessionLock) {
                                currentRecfile = recfile
                                if (!isRecordingActive) {
                                    recordingStartTime = SystemClock.elapsedRealtime()
                                    accumulatedDurationMs = 0L
                                }
                                isRecordingActive = true
                                isRecordingPaused = false
                                val label = activeCallContactName ?: activeCallPhoneNumber ?: ""
                                recordingText(label)
                            }
                            showRecordingNotification(title)
                            notifyStateChanged(RecordCompanionContract.STATE_RECORDING, 0L, recfile, targetUid = callerUid)
                            0
                        } else {
                            Log.w(TAG, "AIDL startRecording refused by daemon (no active call or mode off)")
                            synchronized(sessionLock) {
                                if (!isRecordingActive) {
                                    recordingStartTime = 0L
                                    accumulatedDurationMs = 0L
                                    activeSessionOwnerUid = 0
                                    activeSessionOwnerKey = null
                                    activeSessionShortSecOverride = null
                                }
                            }
                            notifyError(
                                RecordCompanionContract.ERROR_START_REFUSED,
                                "No active call or recording mode is off",
                                targetUid = callerUid,
                            )
                            -1
                        }
                    } ?: -1
                }
            } catch (e: Exception) {
                Log.e(TAG, "AIDL startRecording error", e)
                -1
            }
        }

        override fun stopRecording(): String? {
            val callerUid = Binder.getCallingUid()
            Log.i(TAG, "AIDL stopRecording: uid=$callerUid")
            val snapshot = synchronized(sessionLock) {
                if (isRecordingActive && activeSessionOwnerUid != 0 && activeSessionOwnerUid != callerUid) {
                    Log.w(TAG, "AIDL stopRecording refused: active session owned by uid=$activeSessionOwnerUid (caller=$callerUid)")
                    notifyError(
                        RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER,
                        "Active recording is owned by another app",
                        targetUid = callerUid,
                    )
                    return null
                }
                val snap = CallSessionSnapshot(
                    incoming = activeCallIncoming,
                    phoneNumber = activeCallPhoneNumber,
                    contactName = activeCallContactName,
                    recfile = currentRecfile,
                    skipped = skipRequestedForActiveCall,
                    ownerUid = activeSessionOwnerUid,
                    ownerKey = activeSessionOwnerKey,
                    minShortSecOverride = activeSessionShortSecOverride,
                )
                isRecordingActive = false
                isRecordingPaused = false
                recordingStartTime = 0L
                accumulatedDurationMs = 0L
                currentRecfile = null
                activeCallPhoneNumber = null
                activeCallContactName = null
                skipRequestedForActiveCall = false
                activeSessionOwnerUid = 0
                activeSessionOwnerKey = null
                activeSessionShortSecOverride = null
                snap
            }
            dismissNotification()
            notifyStateChanged(RecordCompanionContract.STATE_FINALIZING, 0L, snapshot.recfile, targetUid = snapshot.ownerUid)

            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(12_000L) {
                        val stoppedRecfile = DaemonClient.stopRecording(this@RivoRecorderService)
                            ?: snapshot.recfile
                        var stagedFileName: String? = null
                        if (!stoppedRecfile.isNullOrBlank()) {
                            val outcome = RecordingCollector.collect(
                                context = this@RivoRecorderService,
                                recfile = stoppedRecfile,
                                incoming = snapshot.incoming,
                                knownPhone = snapshot.phoneNumber,
                                knownContact = snapshot.contactName,
                                runRetentionCleanup = false,
                                minShortSecOverride = snapshot.minShortSecOverride,
                                ownerKey = snapshot.ownerKey,
                            )
                            if (outcome != null) {
                                stagedFileName = outcome.fileName
                                notifyRecordingReady(outcome.fileName, targetUid = snapshot.ownerUid)
                            }
                        }
                        stagedFileName
                    }
                }.also {
                    notifyStateChanged(RecordCompanionContract.STATE_IDLE, 0L, null, targetUid = snapshot.ownerUid)
                    scope.launch {
                        runCatching {
                            if (snapshot.ownerKey != null) {
                                RecorderSettings.runRetentionCleanupForClient(this@RivoRecorderService, snapshot.ownerKey)
                            } else {
                                RecorderSettings.runRetentionCleanup(this@RivoRecorderService)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "AIDL stopRecording error", e)
                notifyStateChanged(RecordCompanionContract.STATE_IDLE, 0L, null, targetUid = snapshot.ownerUid)
                null
            }
        }

        override fun getRecordingDurationMs(): Long {
            val callerUid = Binder.getCallingUid()
            return synchronized(sessionLock) {
                if (canInspectActiveSessionLocked(callerUid)) currentDurationMsLocked() else 0L
            }
        }

        override fun getActiveBackend(): String = "SHELL_ADB"

        override fun isAutoRecordEnabled(): Boolean {
            val callerUid = Binder.getCallingUid()
            val callerKey = resolveCallerKey(callerUid)
            return RecorderSettings.getClientConfig(this@RivoRecorderService, callerKey)?.autoRecordEnabled
                ?: RecorderSettings.isAutoRecordEnabled(this@RivoRecorderService)
        }

        override fun setAutoRecordEnabled(enabled: Boolean) {
            val callerUid = Binder.getCallingUid()
            val callerKey = resolveCallerKey(callerUid)
            val existing = RecorderSettings.getClientConfig(this@RivoRecorderService, callerKey)
            val updated = (existing ?: ClientRecorderConfig(
                autoRecordEnabled = RecorderSettings.isAutoRecordEnabled(this@RivoRecorderService),
                exactCallTracking = RecorderSettings.isExactCallTracking(this@RivoRecorderService),
                afterCallNotification = RecorderSettings.isAfterCallNotification(this@RivoRecorderService),
                autoDeleteShortSec = RecorderSettings.getAutoDeleteShortSec(this@RivoRecorderService),
                autoDeleteDays = RecorderSettings.getAutoDeleteDays(this@RivoRecorderService),
            )).copy(autoRecordEnabled = enabled)
            RecorderSettings.setClientConfig(this@RivoRecorderService, callerKey, updated)
            if (shouldClientControlGlobalDaemon(callerKey, callerUid)) {
                RecorderSettings.setAutoRecordEnabled(this@RivoRecorderService, enabled)
                DaemonClient.setAutoRecordEnabled(this@RivoRecorderService, enabled)
                scope.launch {
                    runCatching { DaemonClient.syncMode(this@RivoRecorderService) }
                }
            }
        }

        override fun syncConfig(
            autoRecordEnabled: Boolean,
            exactCallTracking: Boolean,
            afterCallNotification: Boolean,
            autoDeleteShortSec: Int,
            autoDeleteDays: Int
        ) {
            val callerUid = Binder.getCallingUid()
            val callerKey = resolveCallerKey(callerUid)
            val cfg = ClientRecorderConfig(
                autoRecordEnabled = autoRecordEnabled,
                exactCallTracking = exactCallTracking,
                afterCallNotification = afterCallNotification,
                autoDeleteShortSec = autoDeleteShortSec,
                autoDeleteDays = autoDeleteDays,
            )
            RecorderSettings.setClientConfig(this@RivoRecorderService, callerKey, cfg)
            if (shouldClientControlGlobalDaemon(callerKey, callerUid)) {
                RecorderSettings.setAutoRecordEnabled(this@RivoRecorderService, autoRecordEnabled)
                DaemonClient.setAutoRecordEnabled(this@RivoRecorderService, autoRecordEnabled)
                RecorderSettings.setExactCallTracking(this@RivoRecorderService, exactCallTracking)
                RecorderSettings.setAfterCallNotification(this@RivoRecorderService, afterCallNotification)
                RecorderSettings.setAutoDeleteShortSec(this@RivoRecorderService, autoDeleteShortSec)
                RecorderSettings.setAutoDeleteDays(this@RivoRecorderService, autoDeleteDays)

                scope.launch {
                    runCatching { DaemonClient.syncMode(this@RivoRecorderService) }
                    runCatching { DaemonClient.syncTracking(this@RivoRecorderService, exactCallTracking) }
                }
            } else {
                Log.i(TAG, "Isolated syncConfig for non-default caller=$callerKey (uid=$callerUid)")
            }
        }

        override fun skipCurrentCall() {
            val callerUid = Binder.getCallingUid()
            Log.i(TAG, "AIDL skipCurrentCall: uid=$callerUid")
            val prevOwnerUid = synchronized(sessionLock) {
                if (activeSessionOwnerUid != 0 && activeSessionOwnerUid != callerUid) {
                    Log.w(TAG, "AIDL skipCurrentCall refused: active session owned by uid=$activeSessionOwnerUid (caller=$callerUid)")
                    notifyError(
                        RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER,
                        "Active recording is owned by another app",
                        targetUid = callerUid,
                    )
                    return
                }
                val owner = activeSessionOwnerUid
                skipRequestedForActiveCall = true
                isRecordingActive = false
                isRecordingPaused = false
                recordingStartTime = 0L
                accumulatedDurationMs = 0L
                currentRecfile = null
                activeNotificationText = null
                activeSessionOwnerUid = 0
                activeSessionOwnerKey = null
                activeSessionShortSecOverride = null
                owner
            }
            dismissNotification()
            notifyStateChanged(RecordCompanionContract.STATE_IDLE, 0L, null, targetUid = prevOwnerUid)
            scope.launch {
                runCatching { DaemonClient.skipCurrentCall(this@RivoRecorderService) }
            }
        }

        override fun getSetupStepCode(): Int {
            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(3_000L) {
                        Setup.currentStep(this@RivoRecorderService).ordinal
                    } ?: 0
                }
            } catch (_: Exception) {
                0
            }
        }

        override fun isOemBackgroundReady(): Boolean {
            return OemReadinessHelper.isBackgroundReady(applicationContext)
        }

        override fun getOemReadinessSummary(): String {
            return OemReadinessHelper.summary(applicationContext)
        }

        override fun restartDaemon(): Boolean {
            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(12_000L) {
                        DaemonLauncher.stop(this@RivoRecorderService)
                        val ok = Setup.finish(this@RivoRecorderService).isSuccess
                        OemReadinessHelper.notifyCompanionStatusChanged(applicationContext)
                        ok
                    } ?: false
                }
            } catch (e: Exception) {
                Log.e(TAG, "AIDL restartDaemon error", e)
                false
            }
        }

        override fun listRecordingNames(): Array<String> {
            val callerUid = Binder.getCallingUid()
            val callerKey = resolveCallerKey(callerUid)
            if (reconcileInFlight.compareAndSet(false, true)) {
                scope.launch {
                    try {
                        runCatching { RecordingCollector.reconcilePending(this@RivoRecorderService) }
                    } finally {
                        reconcileInFlight.set(false)
                    }
                }
            }
            return try {
                val names = if (callerUid == Process.myUid()) {
                    RecorderSettings.listRecordingNames(this@RivoRecorderService)
                } else {
                    RecorderSettings.listRecordingNamesForClient(this@RivoRecorderService, callerKey)
                }
                names.toTypedArray()
            } catch (e: Exception) {
                Log.e(TAG, "AIDL listRecordingNames error", e)
                emptyArray()
            }
        }

        override fun openRecordingFd(fileName: String?): ParcelFileDescriptor? {
            if (fileName.isNullOrBlank()) return null
            val callerUid = Binder.getCallingUid()
            return if (callerUid == Process.myUid()) {
                RecorderSettings.openRecordingPfd(this@RivoRecorderService, fileName)
            } else {
                RecorderSettings.openRecordingPfdForClient(
                    this@RivoRecorderService,
                    fileName,
                    resolveCallerKey(callerUid),
                )
            }
        }

        override fun deleteRecordingByName(fileName: String?): Boolean {
            if (fileName.isNullOrBlank()) return false
            val callerUid = Binder.getCallingUid()
            return if (callerUid == Process.myUid()) {
                RecorderSettings.deleteRecordingByName(this@RivoRecorderService, fileName)
            } else {
                RecorderSettings.deleteRecordingByNameForClient(
                    this@RivoRecorderService,
                    fileName,
                    resolveCallerKey(callerUid),
                )
            }
        }

        override fun cleanupOlderThanDays(maxAgeDays: Int): Int {
            val callerUid = Binder.getCallingUid()
            return if (callerUid == Process.myUid()) {
                RecorderSettings.runRetentionCleanup(
                    this@RivoRecorderService,
                    maxAgeDaysOverride = maxAgeDays
                )
            } else {
                RecorderSettings.runRetentionCleanupForClient(
                    this@RivoRecorderService,
                    callerKey = resolveCallerKey(callerUid),
                    maxAgeDaysOverride = maxAgeDays,
                )
            }
        }

        override fun getLiveAudioLevel(): Int {
            val callerUid = Binder.getCallingUid()
            val canRead = synchronized(sessionLock) {
                isRecordingActive && !isRecordingPaused && canInspectActiveSessionLocked(callerUid)
            }
            if (!canRead) return 0
            return try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(1_500L) {
                        DaemonClient.getLiveAudioLevel(this@RivoRecorderService)
                    } ?: 0
                }
            } catch (_: Exception) {
                0
            }
        }

        // VoIP recording and local answering machine / custom greeting have been removed.
        // AIDL methods remain as safe no-ops to preserve binder transaction compatibility.
        override fun getVoipApps(): Array<String> = emptyArray()

        override fun setVoipApps(packages: Array<String>?) = Unit

        override fun isAnsweringMachineEnabled(): Boolean = false

        override fun syncAnsweringMachineConfig(enabled: Boolean, maxMessageSeconds: Int, route: String?) = Unit

        override fun getGreetingSizeBytes(): Long = 0L

        override fun startGreetingRecording(): Boolean = false

        override fun stopGreetingRecording(): Long = 0L

        override fun saveRecordedGreeting(): Boolean = false

        override fun deleteGreeting(): Boolean = false

        override fun sendAnsweringGoAhead(delayMs: Int, ringElapsedMs: Long): Boolean = false

        override fun sendAnsweringHandover(action: String?): Boolean = false

        override fun registerCallback(callback: IRecorderCallback?) {
            if (callback == null) return
            val callerUid = Binder.getCallingUid()
            callbacks.register(callback, callerUid)
            val (stateCode, durationMs, file) = synchronized(sessionLock) {
                val visible = isRecordingActive && canInspectActiveSessionLocked(callerUid)
                val code = when {
                    !visible -> RecordCompanionContract.STATE_IDLE
                    isRecordingPaused -> RecordCompanionContract.STATE_PAUSED
                    else -> RecordCompanionContract.STATE_RECORDING
                }
                Triple(
                    code,
                    if (visible) currentDurationMsLocked() else 0L,
                    if (visible) currentRecfile else null,
                )
            }
            runCatching { callback.onStateChanged(stateCode, durationMs, file) }
        }

        override fun unregisterCallback(callback: IRecorderCallback?) {
            if (callback == null) return
            callbacks.unregister(callback)
        }

        override fun pauseRecording(): Boolean = pauseRecordingInternal(Binder.getCallingUid())

        override fun resumeRecording(): Boolean = resumeRecordingInternal(Binder.getCallingUid())

        override fun isPaused(): Boolean {
            val callerUid = Binder.getCallingUid()
            return synchronized(sessionLock) {
                isRecordingActive && isRecordingPaused && canInspectActiveSessionLocked(callerUid)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val (initialText, ongoingNow) = synchronized(sessionLock) {
            latestStartId = startId
            val text = if (isRecordingActive) {
                activeNotificationText ?: getString(R.string.service_notification_recording)
            } else {
                getString(R.string.rec_notif_active)
            }
            text to isRecordingActive
        }
        promoteToForeground(buildNotification(initialText, ongoing = ongoingNow))

        val action = intent?.action
        if (action == null) {
            stopForegroundAndSelf(startId)
            return START_NOT_STICKY
        }

        val token = intent.getStringExtra("token")
        if (!CallerVerifier.constantTimeEquals(token, DaemonClient.token(this))) {
            Log.w(TAG, "Rejected intent with missing or mismatched token: $action")
            stopForegroundAndSelf(startId)
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_RECONNECT_DAEMON -> {
                activeForegroundTasks.incrementAndGet()
                scope.launch {
                    try {
                        DaemonLauncher.stop(this@RivoRecorderService)
                        val res = Setup.finish(this@RivoRecorderService)
                        if (res.isSuccess) {
                            getSystemService(NotificationManager::class.java).cancel(WATCHDOG_NOTIFICATION_ID)
                            OemReadinessHelper.notifyCompanionStatusChanged(this@RivoRecorderService)
                        }
                    } finally {
                        activeForegroundTasks.decrementAndGet()
                        stopForegroundAndSelf(startId)
                    }
                }
            }

            ACTION_CALL_STARTED -> {
                val incoming = intent.getBooleanExtra("incoming", false)
                val recfile = intent.getStringExtra("recfile")?.takeIf { it.isNotBlank() }
                Log.i(TAG, "$action: incoming=$incoming, recfile=$recfile")
                val shouldSkip: Boolean
                val recordingTitle: String?
                synchronized(sessionLock) {
                    activeCallIncoming = incoming
                    currentRecfile = recfile
                    if (skipRequestedForActiveCall) {
                        shouldSkip = true
                        isRecordingActive = false
                        recordingStartTime = 0L
                        currentRecfile = null
                        activeNotificationText = null
                        recordingTitle = null
                    } else if (recfile != null) {
                        shouldSkip = false
                        isRecordingActive = true
                        if (recordingStartTime == 0L) {
                            recordingStartTime = SystemClock.elapsedRealtime()
                        }
                        val label = activeCallContactName ?: activeCallPhoneNumber ?: ""
                        val title = recordingText(label)
                        activeNotificationText = title
                        recordingTitle = title
                    } else {
                        shouldSkip = false
                        recordingTitle = null
                    }
                }

                if (shouldSkip) {
                    Log.i(TAG, "Honoring skipRequestedForActiveCall from Rivo")
                    activeForegroundTasks.incrementAndGet()
                    scope.launch {
                        try {
                            runCatching { DaemonClient.skipCurrentCall(this@RivoRecorderService) }
                        } finally {
                            activeForegroundTasks.decrementAndGet()
                            stopForegroundAndSelf(startId)
                        }
                    }
                    return START_NOT_STICKY
                }

                if (recordingTitle != null) {
                    promoteToForeground(buildNotification(recordingTitle, ongoing = true))
                    notifyStateChanged(RecordCompanionContract.STATE_RECORDING, 0L, recfile)
                } else {
                    stopForegroundAndSelf(startId)
                }
            }

            ACTION_MESSAGE_STARTED -> {
                val incoming = intent.getBooleanExtra("incoming", true)
                val recfile = intent.getStringExtra("recfile")?.takeIf { it.isNotBlank() }
                val prevRecfile = synchronized(sessionLock) {
                    val prev = currentRecfile
                    activeCallIncoming = incoming
                    if (recfile != null) {
                        currentRecfile = recfile
                    }
                    isRecordingActive = true
                    if (recordingStartTime == 0L) {
                        recordingStartTime = SystemClock.elapsedRealtime()
                    }
                    activeNotificationText = getString(R.string.rec_notif_taking_message)
                    prev
                }
                Log.i(TAG, "$action: incoming=$incoming, recfile=$recfile, currentRecfile=$prevRecfile")
                promoteToForeground(buildNotification(getString(R.string.rec_notif_taking_message), ongoing = true))
            }

            ACTION_MESSAGE_TAKEN -> {
                val recfile = intent.getStringExtra("recfile")?.takeIf { it.isNotBlank() }
                val (activeNow, prevRecfile) = synchronized(sessionLock) {
                    val prev = currentRecfile
                    if (recfile != null) {
                        currentRecfile = recfile
                    }
                    if (isRecordingActive) {
                        activeNotificationText = getString(R.string.rec_notif_message_recorded)
                    }
                    isRecordingActive to prev
                }
                Log.i(TAG, "$action: recfile=$recfile, currentRecfile=$prevRecfile")
                if (activeNow) {
                    promoteToForeground(buildNotification(getString(R.string.rec_notif_message_recorded), ongoing = true))
                } else {
                    stopForegroundAndSelf(startId)
                }
            }

            ACTION_CALL_ENDED -> {
                val isTest = intent.getBooleanExtra("test", false)
                val intentRecfile = intent.getStringExtra("recfile")?.takeIf { it.isNotBlank() }
                val snapshot = synchronized(sessionLock) {
                    val incomingVal = intent.getBooleanExtra("incoming", activeCallIncoming)
                    val resolvedRecfile = intentRecfile ?: currentRecfile
                    val snap = CallSessionSnapshot(
                        incoming = incomingVal,
                        phoneNumber = activeCallPhoneNumber,
                        contactName = activeCallContactName,
                        recfile = resolvedRecfile,
                        skipped = skipRequestedForActiveCall,
                        ownerUid = activeSessionOwnerUid,
                        ownerKey = activeSessionOwnerKey,
                        minShortSecOverride = activeSessionShortSecOverride,
                    )
                    isRecordingActive = false
                    isRecordingPaused = false
                    recordingStartTime = 0L
                    accumulatedDurationMs = 0L
                    activeCallPhoneNumber = null
                    activeCallContactName = null
                    currentRecfile = null
                    skipRequestedForActiveCall = false
                    activeNotificationText = null
                    activeSessionOwnerUid = 0
                    activeSessionOwnerKey = null
                    activeSessionShortSecOverride = null
                    snap
                }
                Log.i(TAG, "ACTION_CALL_ENDED: recfile=${snapshot.recfile}, incoming=${snapshot.incoming}, test=$isTest, skipped=${snapshot.skipped}")

                if (!isTest && !snapshot.skipped && !snapshot.recfile.isNullOrBlank()) {
                    activeForegroundTasks.incrementAndGet()
                    promoteToForeground(buildNotification(getString(R.string.rec_notif_finalizing), ongoing = true))
                    notifyStateChanged(RecordCompanionContract.STATE_FINALIZING, 0L, snapshot.recfile, targetUid = snapshot.ownerUid)
                    scope.launch {
                        try {
                            val outcome = RecordingCollector.collect(
                                context = this@RivoRecorderService,
                                recfile = snapshot.recfile,
                                incoming = snapshot.incoming,
                                knownPhone = snapshot.phoneNumber,
                                knownContact = snapshot.contactName,
                                minShortSecOverride = snapshot.minShortSecOverride,
                                ownerKey = snapshot.ownerKey,
                            )
                            if (outcome != null) {
                                notifyRecordingReady(outcome.fileName, targetUid = snapshot.ownerUid)
                                OemReadinessHelper.notifyCompanionStatusChanged(this@RivoRecorderService)
                            }
                        } finally {
                            notifyStateChanged(RecordCompanionContract.STATE_IDLE, 0L, null, targetUid = snapshot.ownerUid)
                            activeForegroundTasks.decrementAndGet()
                            stopForegroundAndSelf(startId)
                        }
                    }
                } else {
                    notifyStateChanged(RecordCompanionContract.STATE_IDLE, 0L, null, targetUid = snapshot.ownerUid)
                    stopForegroundAndSelf(startId)
                }
            }

            ACTION_CABLE, ACTION_BACKGROUND_KILLED -> {
                Log.i(TAG, "Daemon event: $action")
                activeForegroundTasks.incrementAndGet()
                scope.launch {
                    try {
                        RecordingCollector.reconcilePending(this@RivoRecorderService)
                        if (action == ACTION_CABLE) {
                            kotlinx.coroutines.delay(1_500)
                            if (!DaemonLauncher.isRunningConfirmed(this@RivoRecorderService) &&
                                Setup.hasSecureSettings(this@RivoRecorderService)
                            ) {
                                Log.i(TAG, "Daemon stopped after cable event; attempting auto-revive")
                                Setup.finish(this@RivoRecorderService)
                                OemReadinessHelper.notifyCompanionStatusChanged(this@RivoRecorderService)
                            }
                        } else if (action == ACTION_BACKGROUND_KILLED) {
                            postWatchdogNotification()
                            notifyError(RecordCompanionContract.ERROR_BACKGROUND_KILLED, "Background capture stopped")
                            OemReadinessHelper.notifyCompanionStatusChanged(this@RivoRecorderService)
                        }
                    } finally {
                        activeForegroundTasks.decrementAndGet()
                        stopForegroundAndSelf(startId)
                    }
                }
            }

            else -> {
                Log.w(TAG, "Unhandled action: $action")
                stopForegroundAndSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun stopForegroundAndSelf(@Suppress("UNUSED_PARAMETER") startId: Int) {
        scope.launch(Dispatchers.Main) {
            val idToStop = synchronized(sessionLock) {
                if (!isRecordingActive && activeForegroundTasks.get() <= 0) latestStartId else -1
            }
            if (idToStop != -1) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(idToStop)
            }
        }
    }

    private fun promoteToForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground error", t)
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun recordingText(label: String): String =
        if (label.isNotBlank()) getString(R.string.rec_notif_recording_named, label)
        else getString(R.string.service_notification_recording)

    private fun pausedText(label: String): String =
        if (label.isNotBlank()) getString(R.string.rec_notif_paused_named, label)
        else getString(R.string.rec_notif_paused)

    private fun resolveCallerKey(callerUid: Int): String =
        CallerVerifier.resolveAuthorizedPackage(this, callerUid) ?: "uid:$callerUid"

    private fun shouldClientControlGlobalDaemon(callerKey: String, callerUid: Int): Boolean {
        if (callerUid == Process.myUid()) return true
        val ownerMatches = synchronized(sessionLock) {
            activeSessionOwnerUid != 0 && activeSessionOwnerUid == callerUid
        }
        if (ownerMatches) return true
        val defaultDialer = runCatching {
            getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        }.getOrNull()
        return defaultDialer.isNullOrBlank() || defaultDialer == callerKey
    }

    private fun canInspectActiveSessionLocked(callerUid: Int): Boolean =
        activeSessionOwnerUid == 0 || activeSessionOwnerUid == callerUid || callerUid == Process.myUid()

    private fun currentDurationMsLocked(): Long {
        if (!isRecordingActive) return 0L
        if (isRecordingPaused) return accumulatedDurationMs
        val running = if (recordingStartTime > 0L) {
            (SystemClock.elapsedRealtime() - recordingStartTime).coerceAtLeast(0L)
        } else 0L
        return accumulatedDurationMs + running
    }

    private fun pauseRecordingInternal(callerUid: Int): Boolean {
        Log.i(TAG, "AIDL pauseRecording: uid=$callerUid")
        synchronized(sessionLock) {
            if (!isRecordingActive) return false
            if (activeSessionOwnerUid != 0 && activeSessionOwnerUid != callerUid) {
                Log.w(TAG, "AIDL pauseRecording refused: active session owned by uid=$activeSessionOwnerUid (caller=$callerUid)")
                notifyError(
                    RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER,
                    "Active recording is owned by another app",
                    targetUid = callerUid,
                )
                return false
            }
            if (isRecordingPaused) return true
        }
        val ok = runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(3_000L) { DaemonClient.pauseRecording(this@RivoRecorderService) } ?: false
            }
        }.getOrDefault(false)
        if (!ok) return false

        val (title, durationMs, recfile, ownerUid) = synchronized(sessionLock) {
            if (!isRecordingActive) return false
            if (!isRecordingPaused && recordingStartTime > 0L) {
                accumulatedDurationMs += (SystemClock.elapsedRealtime() - recordingStartTime).coerceAtLeast(0L)
            }
            recordingStartTime = 0L
            isRecordingPaused = true
            val label = activeCallContactName ?: activeCallPhoneNumber ?: ""
            Quad(pausedText(label), accumulatedDurationMs, currentRecfile, activeSessionOwnerUid)
        }
        showRecordingNotification(title)
        notifyStateChanged(RecordCompanionContract.STATE_PAUSED, durationMs, recfile, targetUid = ownerUid)
        return true
    }

    private fun resumeRecordingInternal(callerUid: Int): Boolean {
        Log.i(TAG, "AIDL resumeRecording: uid=$callerUid")
        synchronized(sessionLock) {
            if (!isRecordingActive) return false
            if (activeSessionOwnerUid != 0 && activeSessionOwnerUid != callerUid) {
                Log.w(TAG, "AIDL resumeRecording refused: active session owned by uid=$activeSessionOwnerUid (caller=$callerUid)")
                notifyError(
                    RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER,
                    "Active recording is owned by another app",
                    targetUid = callerUid,
                )
                return false
            }
            if (!isRecordingPaused) return true
        }
        val ok = runCatching {
            runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(3_000L) { DaemonClient.resumeRecording(this@RivoRecorderService) } ?: false
            }
        }.getOrDefault(false)
        if (!ok) return false

        val (title, durationMs, recfile, ownerUid) = synchronized(sessionLock) {
            if (!isRecordingActive) return false
            isRecordingPaused = false
            recordingStartTime = SystemClock.elapsedRealtime()
            val label = activeCallContactName ?: activeCallPhoneNumber ?: ""
            Quad(recordingText(label), accumulatedDurationMs, currentRecfile, activeSessionOwnerUid)
        }
        showRecordingNotification(title)
        notifyStateChanged(RecordCompanionContract.STATE_RECORDING, durationMs, recfile, targetUid = ownerUid)
        return true
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun showRecordingNotification(text: String) {
        synchronized(sessionLock) { activeNotificationText = text }
        promoteToForeground(buildNotification(text, ongoing = true))
    }

    private fun dismissNotification() {
        synchronized(sessionLock) { activeNotificationText = null }
        if (activeForegroundTasks.get() <= 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID)
    }

    private fun buildNotification(text: String, ongoing: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !recordingChannelCreated) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.service_notification_title),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setSound(null, null)
                    setShowBadge(false)
                }
            )
            recordingChannelCreated = true
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingIntent)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun postWatchdogNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !watchdogChannelCreated) {
            manager.createNotificationChannel(
                NotificationChannel(
                    WATCHDOG_CHANNEL_ID,
                    getString(R.string.watchdog_killed_title),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
            watchdogChannelCreated = true
        }
        val openIntent = PendingIntent.getActivity(
            this,
            20,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val reconnectIntent = PendingIntent.getForegroundService(
            this,
            21,
            Intent(this, RivoRecorderService::class.java).apply {
                action = ACTION_RECONNECT_DAEMON
                putExtra("token", DaemonClient.token(this@RivoRecorderService))
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(this, WATCHDOG_CHANNEL_ID)
            .setContentTitle(getString(R.string.watchdog_killed_title))
            .setContentText(getString(R.string.watchdog_killed_body))
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.watchdog_action_reconnect),
                    reconnectIntent
                ).build()
            )
            .build()
        manager.notify(WATCHDOG_NOTIFICATION_ID, notif)
    }

    private fun broadcastCallbacks(targetUid: Int = 0, action: (IRecorderCallback) -> Unit) {
        synchronized(callbacks) {
            val count = callbacks.beginBroadcast()
            try {
                for (i in 0 until count) {
                    val cookieUid = callbacks.getBroadcastCookie(i) as? Int ?: 0
                    if (targetUid == 0 || cookieUid == targetUid || cookieUid == Process.myUid()) {
                        runCatching { action(callbacks.getBroadcastItem(i)) }
                    }
                }
            } finally {
                callbacks.finishBroadcast()
            }
        }
    }

    private fun notifyStateChanged(
        stateCode: Int,
        durationMs: Long,
        activeFileName: String?,
        targetUid: Int = 0,
    ) {
        broadcastCallbacks(targetUid) { it.onStateChanged(stateCode, durationMs, activeFileName) }
    }

    private fun notifyRecordingReady(fileName: String, targetUid: Int = 0) {
        broadcastCallbacks(targetUid) { it.onRecordingReady(fileName) }
    }

    private fun notifyError(errorCode: Int, message: String?, targetUid: Int = 0) {
        broadcastCallbacks(targetUid) { it.onError(errorCode, message) }
    }

    override fun onDestroy() {
        callbacks.kill()
        scope.cancel()
        super.onDestroy()
    }
}
