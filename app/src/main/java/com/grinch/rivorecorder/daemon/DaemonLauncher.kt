/*
 * Copyright (c) 2026 jemcik
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.grinch.rivorecorder.daemon

import android.content.Context
import android.util.Log
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.adb.AdbTransport
import com.grinch.rivorecorder.calls.RecorderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

object DaemonLauncher {

    private const val TAG = "RivoRecorder"
    private const val ASSET = "jemrec-capture.jar"
    private const val DEVICE_PATH = "/data/local/tmp/rivo-capture.jar"
    private const val LOG_PATH = "/data/local/tmp/rivo-capture.out"
    private const val MAIN_CLASS = "com.jemcik.jemrec.shell.Main"
    private const val PORT = DaemonClient.PORT
    private const val PKILL = "pkill -f '[c]om.jemcik.jemrec.shell.Main $PORT'"

    private const val PING_ATTEMPTS = 2
    private const val PING_RETRY_GAP_MS = 150L
    private const val PORT_FREE_ATTEMPTS = 20
    private const val PORT_FREE_GAP_MS = 150L

    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changed: SharedFlow<Unit> = _changed.asSharedFlow()

    private val lifecycleMutex = Mutex()

    @Volatile
    private var cachedBundledBuild: String? = null

    suspend fun isRunning(context: Context): Boolean = withContext(Dispatchers.IO) {
        DaemonClient.probe(context) != null
    }

    suspend fun isRunningConfirmed(context: Context): Boolean = withContext(Dispatchers.IO) {
        repeat(PING_ATTEMPTS) { attempt ->
            if (DaemonClient.probe(context) != null) return@withContext true
            if (attempt < PING_ATTEMPTS - 1) delay(PING_RETRY_GAP_MS)
        }
        false
    }

    suspend fun answer(context: Context): DaemonClient.Answer? = withContext(Dispatchers.IO) {
        repeat(PING_ATTEMPTS) { attempt ->
            DaemonClient.probe(context)?.let { return@withContext it }
            if (attempt < PING_ATTEMPTS - 1) delay(PING_RETRY_GAP_MS)
        }
        null
    }

    fun upToDate(context: Context, answer: DaemonClient.Answer): Boolean =
        answer.version == DaemonClient.PROTOCOL_VERSION && answer.build == bundledBuild(context)

    fun bundledBuild(context: Context): String {
        cachedBundledBuild?.let { return it }
        return context.assets.open(ASSET).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            var n: Int
            while (input.read(buffer).also { n = it } != -1) {
                digest.update(buffer, 0, n)
            }
            digest.digest().take(4).joinToString("") { "%02x".format(it) }
        }.also { cachedBundledBuild = it }
    }

    suspend fun syncPersistedSettings(context: Context) {
        runCatching {
            DaemonClient.syncMode(context)
        }
        runCatching {
            DaemonClient.syncTracking(context, RecorderSettings.isExactCallTracking(context))
        }
        // Normal cellular calls only: ensure VoIP capture and local answering machine are off.
        runCatching {
            DaemonClient.syncVoipApps(context, emptySet())
        }
        runCatching {
            DaemonClient.syncAnsweringMachine(context, false, 60, "music")
        }
    }

    suspend fun ensureRunning(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            val running = answer(context)
            if (running != null) {
                if (upToDate(context, running)) {
                    Log.i(TAG, "daemon: already running and up-to-date")
                    return@withLock Result.success(Unit)
                }
                if (!AdbTransport.isConnected) {
                    Log.i(TAG, "daemon: running build ${running.build}, needs update when ADB connects")
                    return@withLock Result.success(Unit)
                }
                Log.i(TAG, "daemon: replacing build ${running.build} with ${bundledBuild(context)}")
                when (DaemonClient.quitReply(context)) {
                    DaemonClient.QuitReply.BYE -> Log.i(TAG, "daemon: exited cleanly for update")
                    DaemonClient.QuitReply.BUSY -> {
                        Log.w(TAG, "daemon: busy with active call or fetch, deferring update")
                        return@withLock Result.success(Unit)
                    }

                    DaemonClient.QuitReply.REFUSED -> exec(PKILL)
                }
            }

            runCatching {
                check(AdbTransport.isConnected) { context.getString(R.string.setup_connect_failed) }

                if (DaemonClient.portInUse()) {
                    if (isRunningConfirmed(context)) {
                        Log.i(TAG, "daemon: port $PORT held by our daemon")
                        return@runCatching Unit
                    }
                    exec(PKILL)
                }

                var freed = false
                for (attempt in 0 until PORT_FREE_ATTEMPTS) {
                    if (!DaemonClient.portInUse()) {
                        freed = true
                        break
                    }
                    delay(PORT_FREE_GAP_MS)
                }

                val staged = stageAsset(context)
                Log.i(TAG, "daemon: staged jar at $staged")

                exec("cp '$staged' $DEVICE_PATH && chmod 600 $DEVICE_PATH && echo staged")
                    .also { check(it.contains("staged")) { "${context.getString(R.string.setup_daemon_start_failed)}\n$it" } }

                val appPkg = context.packageName
                val token = DaemonClient.token(context)
                val mode = DaemonClient.currentMode(context)
                val track = if (RecorderSettings.isExactCallTracking(context)) 1 else 0

                exec(
                    "mv -f $LOG_PATH $LOG_PATH.1 2>/dev/null; " +
                            "JEMREC_APP_PACKAGE=$appPkg " +
                            "JEMREC_TOKEN=$token " +
                            "JEMREC_MODE=$mode " +
                            "JEMREC_VOIP='' " +
                            "JEMREC_TRACK=$track " +
                            "JEMREC_ANSWER='0:60:music' " +
                            "CLASSPATH=$DEVICE_PATH setsid nohup " +
                            "app_process / $MAIN_CLASS $PORT < /dev/null > $LOG_PATH 2>&1 &"
                )

                var started = false
                var tries = 0
                for (attempt in 0 until 20) {
                    delay(250)
                    tries++
                    if (DaemonClient.probe(context) != null) {
                        started = true
                        break
                    }
                }

                if (!started) {
                    val log = exec("cat $LOG_PATH")
                    error("${context.getString(R.string.setup_daemon_start_failed)}\n$log")
                }
                Log.i(TAG, "daemon: listening on 127.0.0.1:$PORT (after $tries checks)")
                syncPersistedSettings(context)
                _changed.tryEmit(Unit)
                Unit
            }
        }
    }

    suspend fun readLog(context: Context, maxLines: Int = 200): String {
        if (!AdbTransport.isConnected) {
            AdbTransport.autoConnect(context, timeoutMs = 3_000)
        }
        if (!AdbTransport.isConnected) {
            return if (isRunningConfirmed(context)) {
                context.getString(R.string.log_daemon_running_no_adb, PORT.toString())
            } else {
                context.getString(R.string.log_daemon_offline_no_adb)
            }
        }
        return exec("tail -n $maxLines $LOG_PATH 2>/dev/null || cat $LOG_PATH 2>/dev/null").trim()
    }

    suspend fun clearLog(context: Context? = null): Boolean {
        if (!AdbTransport.isConnected && context != null) {
            AdbTransport.autoConnect(context, timeoutMs = 3_000)
        }
        if (!AdbTransport.isConnected) return false
        return AdbTransport.exec(": > $LOG_PATH").isSuccess
    }

    suspend fun stop(context: Context? = null): String = lifecycleMutex.withLock {
        if (context != null) {
            val quit = runCatching { DaemonClient.quitReply(context) }.getOrNull()
            if (quit == DaemonClient.QuitReply.BYE) return@withLock "stopped"
        }
        exec("$PKILL; echo stopped")
    }

    private fun stageAsset(context: Context): String {
        val dir = context.getExternalFilesDir(null)
            ?: error("no external files directory for staging")
        val out = File(dir, ASSET)
        context.assets.open(ASSET).use { input ->
            out.outputStream().use { input.copyTo(it) }
        }
        return out.absolutePath
    }

    private suspend fun exec(command: String): String =
        AdbTransport.exec(command).getOrElse { "<failed: ${it.message}>" }
}
