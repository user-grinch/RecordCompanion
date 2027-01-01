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
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object DaemonClient {

    private const val PREFS_NAME = "rivo_recorder_prefs"
    private const val KEY_TOKEN = "daemon_token"
    private const val KEY_AUTO_RECORD = "auto_record_enabled"

    internal const val PING_CONNECT_MS = 500
    internal const val PING_READ_MS = 800
    private const val PORT_PROBE_MS = 200

    const val PORT = 28473
    private const val LOOPBACK = "127.0.0.1"

    internal const val PROTOCOL_VERSION = 2
    private const val LEGACY_PROTOCOL_VERSION = 1

    private const val COMMAND_PING = 'P'.code.toByte()
    private const val COMMAND_HELLO = 'A'.code.toByte()
    private const val COMMAND_RECORD = 'R'.code.toByte()
    private const val COMMAND_QUIT = 'Q'.code.toByte()
    private const val COMMAND_FETCH = 'F'.code.toByte()
    private const val COMMAND_DELETE = 'D'.code.toByte()
    private const val COMMAND_SET_ENABLED = 'E'.code.toByte()
    private const val COMMAND_LIST = 'L'.code.toByte()
    private const val COMMAND_START = 'S'.code.toByte()
    private const val COMMAND_STOP = 'Z'.code.toByte()
    private const val COMMAND_PAUSE = 'U'.code.toByte()
    private const val COMMAND_RESUME = 'I'.code.toByte()
    private const val COMMAND_SET_VOIP = 'V'.code.toByte()
    private const val COMMAND_SET_TRACKING = 'T'.code.toByte()
    private const val COMMAND_SKIP = 'K'.code.toByte()
    private const val COMMAND_DEBUGGING_OFF = 'O'.code.toByte()
    private const val COMMAND_ANSWER_SETTINGS = 'N'.code.toByte()
    private const val COMMAND_GO_AHEAD = 'Y'.code.toByte()
    private const val COMMAND_HANDOVER = 'H'.code.toByte()
    private const val COMMAND_GREETING = 'G'.code.toByte()
    private const val COMMAND_LEVEL = 'M'.code.toByte()

    private const val NONCE_BYTES = 16
    private const val MAC_BYTES = 32
    private const val MAC_ALGORITHM = "HmacSHA256"
    private val DAEMON_LABEL = "jemrec-daemon".toByteArray()
    private val CLIENT_LABEL = "jemrec-client".toByteArray()
    private val EMPTY = ByteArray(0)
    private val random = SecureRandom()

    @Volatile
    private var cachedToken: String? = null

    private const val REPLY_MS = 3_000
    private const val FETCH_READ_MS = 30_000

    const val MODE_OFF = 0
    const val MODE_AUTOMATIC = 1
    const val MODE_ON_DEMAND = 2

    data class Answer(val version: Int, val build: String?)

    internal fun parsePong(line: String?): Answer? {
        if (line == null || !line.startsWith("PONG")) return null
        val rest = line.removePrefix("PONG")
        if (rest.isNotEmpty() && rest[0] != ' ') return null
        val parts = rest.trim().split(' ').filter { it.isNotEmpty() }
        return Answer(
            version = parts.getOrNull(0)?.toIntOrNull() ?: LEGACY_PROTOCOL_VERSION,
            build = parts.getOrNull(1),
        )
    }

    internal fun probe(context: Context): Answer? =
        try {
            open(context, COMMAND_PING, connectMs = PING_CONNECT_MS, readMs = PING_READ_MS).use { socket ->
                parsePong(socket.getInputStream().bufferedReader().readLine())
            }
        } catch (_: Exception) {
            null
        }

    internal fun version(): Answer? =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(LOOPBACK, PORT), PING_CONNECT_MS)
                socket.soTimeout = PING_READ_MS
                socket.getOutputStream().apply { write(byteArrayOf(COMMAND_PING)); flush() }
                parsePong(socket.getInputStream().bufferedReader().readLine())
            }
        } catch (_: Exception) {
            null
        }

    internal fun portInUse(): Boolean =
        try {
            Socket().use {
                it.connect(InetSocketAddress(LOOPBACK, PORT), PORT_PROBE_MS)
                true
            }
        } catch (_: Exception) {
            false
        }

    private fun open(
        context: Context,
        command: Byte,
        payload: ByteArray = EMPTY,
        extraPayload: ByteArray = EMPTY,
        connectMs: Int = 1_500,
        readMs: Int = REPLY_MS,
    ): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(LOOPBACK, PORT), connectMs)
            socket.soTimeout = REPLY_MS
            val key = token(context).toByteArray()
            val ours = ByteArray(NONCE_BYTES).also(random::nextBytes)
            val out = socket.getOutputStream()
            out.write(byteArrayOf(COMMAND_HELLO))
            out.write(ours)
            out.flush()

            val input = DataInputStream(socket.getInputStream())
            val theirs = ByteArray(NONCE_BYTES)
            val proof = ByteArray(MAC_BYTES)
            try {
                input.readFully(theirs)
                input.readFully(proof)
            } catch (_: EOFException) {
                throw IOException("recorder on port $PORT hung up during handshake")
            }
            if (!MessageDigest.isEqual(proof, daemonProof(key, ours, theirs))) {
                throw SecurityException("recorder on port $PORT does not know app token")
            }

            out.write(clientProof(key, ours, theirs))
            out.write(byteArrayOf(command))
            if (payload.isNotEmpty()) out.write(payload)
            if (extraPayload.isNotEmpty()) out.write(extraPayload)
            out.flush()
            socket.soTimeout = readMs
            return socket
        } catch (t: Throwable) {
            runCatching { socket.close() }
            throw t
        }
    }

    internal fun daemonProof(key: ByteArray, ours: ByteArray, theirs: ByteArray): ByteArray =
        mac(key, DAEMON_LABEL, ours, theirs)

    internal fun clientProof(key: ByteArray, ours: ByteArray, theirs: ByteArray): ByteArray =
        mac(key, CLIENT_LABEL, ours, theirs)

    private fun mac(key: ByteArray, label: ByteArray, a: ByteArray, b: ByteArray): ByteArray =
        Mac.getInstance(MAC_ALGORITHM).run {
            init(SecretKeySpec(key, MAC_ALGORITHM))
            update(label)
            update(a)
            update(b)
            doFinal()
        }

    fun token(context: Context): String {
        cachedToken?.let { return it }
        return synchronized(this) {
            cachedToken?.let { return@synchronized it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_TOKEN, null)
            val resolved = existing ?: ByteArray(24).also { random.nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
                .also { prefs.edit { putString(KEY_TOKEN, it) } }
            cachedToken = resolved
            resolved
        }
    }

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    enum class QuitReply { BYE, BUSY, REFUSED }

    suspend fun quitReply(context: Context): QuitReply = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_QUIT, readMs = 1_500).use { socket ->
                when (socket.getInputStream().bufferedReader().readLine()?.trim()) {
                    "BYE" -> QuitReply.BYE
                    "BUSY" -> QuitReply.BUSY
                    else -> QuitReply.REFUSED
                }
            }
        }.getOrDefault(QuitReply.REFUSED)
    }

    suspend fun startOnDemand(context: Context): String? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_START, readMs = 5_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim()?.ifBlank { null }
            }
        }.getOrNull()
    }

    suspend fun stopRecording(context: Context): String? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_STOP, readMs = 5_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim()?.ifBlank { null }
            }
        }.getOrNull()
    }

    suspend fun pauseRecording(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_PAUSE, readMs = 3_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim() == "PAUSED"
            }
        }.getOrDefault(false)
    }

    suspend fun resumeRecording(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_RESUME, readMs = 3_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim() == "RESUMED"
            }
        }.getOrDefault(false)
    }

    suspend fun fetch(context: Context, name: String, timeoutMs: Int = 3_000): Socket =
        withContext(Dispatchers.IO) {
            open(context, COMMAND_FETCH, nameFrame(name), connectMs = timeoutMs, readMs = FETCH_READ_MS)
        }

    suspend fun listPendingOrNull(context: Context): List<String>? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_LIST).use { socket ->
                socket.getInputStream().bufferedReader().readLines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    suspend fun deleteRecording(context: Context, name: String): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_DELETE, nameFrame(name), readMs = 1_500).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim() == "OK"
            }
        }.getOrDefault(false)
    }

    internal fun nameFrame(name: String): ByteArray {
        val bytes = name.toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..512) { "implausible name length: ${bytes.size}" }
        return byteArrayOf(
            ((bytes.size ushr 8) and 0xFF).toByte(),
            (bytes.size and 0xFF).toByte(),
        ) + bytes
    }

    fun isAutoRecordEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_RECORD, true)
    }

    fun setAutoRecordEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_AUTO_RECORD, enabled) }
    }

    fun currentMode(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("recorder_master_enabled", true)) return MODE_OFF
        return if (isAutoRecordEnabled(context)) MODE_AUTOMATIC else MODE_ON_DEMAND
    }

    suspend fun syncMode(context: Context): Boolean = withContext(Dispatchers.IO) {
        val mode = currentMode(context)
        val ok = runCatchingCancellable {
            open(context, COMMAND_SET_ENABLED, byteArrayOf(mode.toByte()), readMs = 1_500).use { socket ->
                socket.getInputStream().read() >= 0
            }
        }.getOrDefault(false)
        if (ok) {
            val shouldTurnOffDebugging = mode == MODE_OFF &&
                com.grinch.rivorecorder.calls.RecorderSettings.getOffBehavior(context) ==
                com.grinch.rivorecorder.calls.OffBehavior.TURN_OFF_DEBUGGING
            turnDebuggingOff(context, shouldTurnOffDebugging)
        }
        ok
    }

    suspend fun syncTracking(context: Context, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val b = if (enabled) 1.toByte() else 0.toByte()
        runCatchingCancellable {
            open(context, COMMAND_SET_TRACKING, byteArrayOf(b), readMs = 1_500).use { socket ->
                socket.getInputStream().read() >= 0
            }
        }.getOrDefault(false)
    }

    suspend fun skipCurrentCall(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_SKIP, byteArrayOf(1), readMs = 1_500).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("SKIP") == true
            }
        }.getOrDefault(false)
    }

    suspend fun turnDebuggingOff(context: Context, off: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        val b = if (off) 1.toByte() else 0.toByte()
        runCatchingCancellable {
            open(context, COMMAND_DEBUGGING_OFF, byteArrayOf(b), readMs = 1_500).use { socket ->
                socket.getInputStream().read() >= 0
            }
        }.getOrDefault(false)
    }

    internal fun parseLevelReply(line: String?): Int {
        if (line == null || !line.startsWith("LEVEL ")) return 0
        return line.removePrefix("LEVEL ").trim().toIntOrNull()?.coerceIn(0, 1000) ?: 0
    }

    internal fun parseGreetingSizeReply(line: String?): Long {
        if (line == null || !line.startsWith("GREETING ")) return 0L
        return line.removePrefix("GREETING ").trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    internal fun parseTakeSizeReply(line: String?): Long {
        if (line == null || !line.startsWith("TAKE ")) return 0L
        return line.removePrefix("TAKE ").trim().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    internal fun formatAnswerSettingsWire(enabled: Boolean, maxMessageSeconds: Int, route: String): String {
        val clampedSec = if (maxMessageSeconds <= 0) 0 else maxMessageSeconds.coerceIn(10, 600)
        val safeRoute = if (route == "screening") "screening" else "music"
        return "${if (enabled) "1" else "0"},$clampedSec,$safeRoute"
    }

    internal fun formatVoipList(packages: Collection<String>): String =
        packages.map { it.trim() }
            .filter { it.matches(Regex("[A-Za-z0-9_.]{1,200}")) }
            .distinct()
            .joinToString(",")

    suspend fun getLiveAudioLevel(context: Context): Int = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_LEVEL, connectMs = 500, readMs = 800).use { socket ->
                parseLevelReply(socket.getInputStream().bufferedReader().readLine())
            }
        }.getOrDefault(0)
    }

    suspend fun syncVoipApps(context: Context, packages: Collection<String>): Boolean = withContext(Dispatchers.IO) {
        val csv = formatVoipList(packages)
        val bytes = csv.toByteArray(Charsets.UTF_8)
        val frame = byteArrayOf(
            ((bytes.size ushr 8) and 0xFF).toByte(),
            (bytes.size and 0xFF).toByte(),
        ) + bytes
        runCatchingCancellable {
            open(context, COMMAND_SET_VOIP, frame, readMs = 2_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("VOIP") == true
            }
        }.getOrDefault(false)
    }

    suspend fun syncAnsweringMachine(
        context: Context,
        enabled: Boolean,
        maxMessageSeconds: Int,
        route: String
    ): Boolean = withContext(Dispatchers.IO) {
        val wire = formatAnswerSettingsWire(enabled, maxMessageSeconds, route)
        runCatchingCancellable {
            open(context, COMMAND_ANSWER_SETTINGS, nameFrame(wire), readMs = 2_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("ANSWER") == true
            }
        }.getOrDefault(false)
    }

    suspend fun queryGreetingSize(context: Context): Long = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_GREETING, byteArrayOf('Q'.code.toByte()), readMs = 1_500).use { socket ->
                parseGreetingSizeReply(socket.getInputStream().bufferedReader().readLine())
            }
        }.getOrDefault(0L)
    }

    suspend fun startGreetingTake(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_GREETING, byteArrayOf('R'.code.toByte()), readMs = 2_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.trim() == "TAKE recording"
            }
        }.getOrDefault(false)
    }

    suspend fun stopGreetingTake(context: Context): Long = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_GREETING, byteArrayOf('S'.code.toByte()), readMs = 2_000).use { socket ->
                parseTakeSizeReply(socket.getInputStream().bufferedReader().readLine())
            }
        }.getOrDefault(0L)
    }

    suspend fun fetchGreetingTake(context: Context): ByteArray? = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_GREETING, byteArrayOf('T'.code.toByte()), readMs = 10_000).use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val len = input.readInt()
                if (len <= 0 || len > 16 * 1024 * 1024) return@use null
                ByteArray(len).also { input.readFully(it) }
            }
        }.getOrNull()
    }

    suspend fun putGreeting(context: Context, pcmBytes: ByteArray): Long = withContext(Dispatchers.IO) {
        if (pcmBytes.isEmpty() || pcmBytes.size > 16 * 1024 * 1024) return@withContext 0L
        val header = byteArrayOf(
            'P'.code.toByte(),
            ((pcmBytes.size ushr 24) and 0xFF).toByte(),
            ((pcmBytes.size ushr 16) and 0xFF).toByte(),
            ((pcmBytes.size ushr 8) and 0xFF).toByte(),
            (pcmBytes.size and 0xFF).toByte()
        )
        runCatchingCancellable {
            open(
                context,
                COMMAND_GREETING,
                payload = header,
                extraPayload = pcmBytes,
                readMs = 15_000,
            ).use { socket ->
                parseGreetingSizeReply(socket.getInputStream().bufferedReader().readLine())
            }
        }.getOrDefault(0L)
    }

    suspend fun deleteGreeting(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_GREETING, byteArrayOf('D'.code.toByte()), readMs = 1_500).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("GREETING 0") == true
            }
        }.getOrDefault(false)
    }

    suspend fun sendGoAhead(context: Context, delayMs: Int, ringElapsedMs: Long): Boolean = withContext(Dispatchers.IO) {
        val payload = java.nio.ByteBuffer.allocate(12).putInt(delayMs).putLong(ringElapsedMs).array()
        runCatchingCancellable {
            open(context, COMMAND_GO_AHEAD, payload, readMs = 2_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("GO ") == true
            }
        }.getOrDefault(false)
    }

    suspend fun sendHandover(context: Context, action: Char): Boolean = withContext(Dispatchers.IO) {
        runCatchingCancellable {
            open(context, COMMAND_HANDOVER, byteArrayOf(action.code.toByte()), readMs = 2_000).use { socket ->
                socket.getInputStream().bufferedReader().readLine()?.startsWith("HAND ") == true
            }
        }.getOrDefault(false)
    }
}
