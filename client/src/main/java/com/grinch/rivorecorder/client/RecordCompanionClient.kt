/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.client

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import androidx.core.content.ContextCompat
import com.grinch.rivorecorder.aidl.IRecorderCallback
import com.grinch.rivorecorder.aidl.IRivoRecorderService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.Closeable

class RecordCompanionClient(context: Context) : Closeable {

    private val appContext: Context = context.applicationContext ?: context
    private val lock = Any()

    @Volatile
    private var service: IRivoRecorderService? = null

    @Volatile
    private var bound = false

    @Volatile
    private var statusReceiverRegistered = false

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _recordingState = MutableStateFlow(RecordingSnapshot())
    val recordingState: StateFlow<RecordingSnapshot> = _recordingState.asStateFlow()

    private val _events = MutableSharedFlow<CompanionEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<CompanionEvent> = _events.asSharedFlow()

    private val pushCallback = object : IRecorderCallback.Stub() {
        override fun onStateChanged(stateCode: Int, durationMs: Long, activeFileName: String?) {
            _recordingState.value = RecordingSnapshot(
                state = RecordingState.fromCode(stateCode),
                durationMs = durationMs.coerceAtLeast(0L),
                activeFileName = activeFileName?.takeIf { it.isNotBlank() },
            )
        }

        override fun onRecordingReady(fileName: String?) {
            if (!fileName.isNullOrBlank()) {
                _events.tryEmit(CompanionEvent.RecordingReady(fileName))
            }
        }

        override fun onError(errorCode: Int, message: String?) {
            _events.tryEmit(
                CompanionEvent.Error(
                    error = CompanionErrorCode.fromCode(errorCode),
                    message = message,
                )
            )
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RecordCompanionContract.ACTION_STATUS_CHANGED) {
                _events.tryEmit(CompanionEvent.StatusChanged)
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val aidl = IRivoRecorderService.Stub.asInterface(binder)
            synchronized(lock) {
                service = aidl
                bound = true
            }
            try {
                aidl.registerCallback(pushCallback)
                _connectionState.value = ConnectionState.CONNECTED
            } catch (_: SecurityException) {
                _connectionState.value = ConnectionState.UNAUTHORIZED
                _events.tryEmit(
                    CompanionEvent.Error(
                        CompanionErrorCode.UNAUTHORIZED,
                        "Request access via REQUEST_ACCESS"
                    )
                )
            } catch (_: RemoteException) {
                // Older companion builds without contract v3 still work via direct AIDL calls.
                _connectionState.value = ConnectionState.CONNECTED
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            clearBindingState()
        }

        override fun onBindingDied(name: ComponentName?) {
            unbind()
        }

        override fun onNullBinding(name: ComponentName?) {
            unbind()
        }
    }

    fun isInstalled(): Boolean = installedVersionCode() > 0L

    fun installedVersionCode(): Long = runCatching {
        val info = appContext.packageManager.getPackageInfo(RecordCompanionContract.COMPANION_PACKAGE, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrDefault(0L)

    fun createRequestAccessIntent(): Intent =
        Intent(RecordCompanionContract.ACTION_REQUEST_ACCESS).apply {
            setPackage(RecordCompanionContract.COMPANION_PACKAGE)
        }

    fun createOpenRecorderIntent(): Intent =
        Intent(RecordCompanionContract.ACTION_OPEN_RECORDER).apply {
            setPackage(RecordCompanionContract.COMPANION_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun bind(): Boolean {
        registerStatusReceiverIfNeeded()
        synchronized(lock) {
            if (service != null) return true
            _connectionState.value = ConnectionState.CONNECTING
            val intent = Intent(RecordCompanionContract.ACTION_BIND_RECORDER).apply {
                component = ComponentName(
                    RecordCompanionContract.COMPANION_PACKAGE,
                    RecordCompanionContract.SERVICE_CLASS,
                )
            }
            val ok = runCatching {
                appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!ok) {
                _connectionState.value = ConnectionState.DISCONNECTED
            } else {
                bound = true
            }
            return ok
        }
    }

    fun unbind() {
        val current = synchronized(lock) {
            val s = service
            service = null
            if (bound) {
                runCatching { appContext.unbindService(serviceConnection) }
                bound = false
            }
            s
        }
        if (current != null) {
            runCatching { current.unregisterCallback(pushCallback) }
        }
        _connectionState.value = ConnectionState.DISCONNECTED
        _recordingState.value = RecordingSnapshot()
    }

    override fun close() {
        unbind()
        synchronized(lock) {
            if (statusReceiverRegistered) {
                runCatching { appContext.unregisterReceiver(statusReceiver) }
                statusReceiverRegistered = false
            }
        }
    }

    fun rawService(): IRivoRecorderService? = service

    suspend fun isAdbConnected(): Boolean = withService(false) { it.isAdbConnected }

    suspend fun isRecording(): Boolean = withService(false) { it.isRecording }

    suspend fun startRecording(
        phoneNumber: String?,
        contactName: String? = null,
        isIncoming: Boolean = false,
    ): Int = withService(-1) { it.startRecording(phoneNumber, contactName, isIncoming) }

    suspend fun stopRecording(): String? = withService(null) { it.stopRecording() }

    suspend fun pauseRecording(): Boolean = withService(false) { it.pauseRecording() }

    suspend fun resumeRecording(): Boolean = withService(false) { it.resumeRecording() }

    suspend fun isPaused(): Boolean = withService(false) { it.isPaused }

    suspend fun skipCurrentCall(): Boolean = withService(false) {
        it.skipCurrentCall()
        true
    }

    suspend fun getRecordingDurationMs(): Long = withService(0L) { it.recordingDurationMs }

    suspend fun getLiveAudioLevel(): Int = withService(0) { it.liveAudioLevel }

    suspend fun isAutoRecordEnabled(): Boolean = withService(false) { it.isAutoRecordEnabled }

    suspend fun setAutoRecordEnabled(enabled: Boolean): Boolean = withService(false) {
        it.isAutoRecordEnabled = enabled
        true
    }

    suspend fun syncConfig(config: RecorderConfig): Boolean = withService(false) {
        it.syncConfig(
            config.autoRecordEnabled,
            config.exactCallTracking,
            config.afterCallNotification,
            config.autoDeleteShortSec,
            config.autoDeleteDays,
        )
        true
    }

    suspend fun getSetupStepCode(): Int = withService(0) { it.setupStepCode }

    suspend fun isOemBackgroundReady(): Boolean = withService(false) { it.isOemBackgroundReady }

    suspend fun getOemReadinessSummary(): String = withService("") { it.oemReadinessSummary.orEmpty() }

    suspend fun restartDaemon(): Boolean = withService(false) { it.restartDaemon() }

    suspend fun listRecordingNames(): List<String> = withService(emptyList()) {
        it.listRecordingNames()?.toList().orEmpty()
    }

    suspend fun openRecordingFd(fileName: String): ParcelFileDescriptor? = withService(null) {
        it.openRecordingFd(fileName)
    }

    suspend fun deleteRecordingByName(fileName: String): Boolean = withService(false) {
        it.deleteRecordingByName(fileName)
    }

    suspend fun cleanupOlderThanDays(maxAgeDays: Int): Int = withService(0) {
        it.cleanupOlderThanDays(maxAgeDays)
    }

    private suspend fun <T> withService(default: T, block: (IRivoRecorderService) -> T): T {
        val current = service ?: return default
        return withContext(Dispatchers.IO) {
            try {
                block(current)
            } catch (se: SecurityException) {
                _connectionState.value = ConnectionState.UNAUTHORIZED
                _events.tryEmit(CompanionEvent.Error(CompanionErrorCode.UNAUTHORIZED, se.message))
                default
            } catch (_: RemoteException) {
                default
            }
        }
    }

    private fun registerStatusReceiverIfNeeded() {
        synchronized(lock) {
            if (statusReceiverRegistered) return
            val filter = IntentFilter(RecordCompanionContract.ACTION_STATUS_CHANGED)
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    statusReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED,
                )
                statusReceiverRegistered = true
            }
        }
    }

    private fun clearBindingState() {
        synchronized(lock) {
            service = null
        }
        _connectionState.value = ConnectionState.DISCONNECTED
        _recordingState.value = RecordingSnapshot()
    }

    companion object {
        fun parseAccessResult(resultCode: Int, data: Intent?): AccessResult {
            val granted = resultCode == Activity.RESULT_OK &&
                data?.getBooleanExtra(RecordCompanionContract.EXTRA_GRANTED, false) == true
            return AccessResult(
                granted = granted,
                packageName = data?.getStringExtra(RecordCompanionContract.EXTRA_PACKAGE),
                certSha256 = data?.getStringExtra(RecordCompanionContract.EXTRA_CERT_SHA256),
            )
        }
    }
}
