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

package com.grinch.rivorecorder.adb

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private class RivoAdbConnectionManager(context: Context) : AbsAdbConnectionManager() {
    private val identity = AdbIdentity.getOrCreate(context)

    init {
        setApi(Build.VERSION.SDK_INT)
        setTimeout(10, TimeUnit.SECONDS)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey
    override fun getCertificate(): Certificate = identity.certificate
    override fun getDeviceName(): String = "RivoRecorder"
}

object AdbTransport {

    private const val TAG = "RivoRecorder"
    const val LOOPBACK = "127.0.0.1"
    const val LEGACY_TCP_PORT = 5555
    private const val SHELL_SERVICE = "exec:sh"

    @Volatile
    private var manager: AbsAdbConnectionManager? = null

    private val shellRef = AtomicReference<ShellSession?>(null)
    private val mutex = Mutex()

    private fun manager(context: Context): AbsAdbConnectionManager =
        manager ?: synchronized(this) {
            manager ?: RivoAdbConnectionManager(context.applicationContext).also { manager = it }
        }

    @Volatile
    var lastKnownConnected: Boolean = false
        private set

    @Volatile
    var connectedPort: Int = 0
        private set

    val isConnected: Boolean
        get() = try {
            (manager?.isConnected == true).also { lastKnownConnected = it }
        } catch (_: Throwable) {
            lastKnownConnected = false
            false
        }

    private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

    suspend fun pair(context: Context, host: String, port: Int, code: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatchingCancellable {
                Log.i(TAG, "pair: $host:$port")
                val ok = manager(context).pair(host, port, code)
                check(ok) { "adbd rejected the pairing code" }
                Log.i(TAG, "pair: accepted")
                Unit
            }
        }

    suspend fun connect(context: Context, host: String, port: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatchingCancellable {
                    val mgr = manager(context)
                    if (mgr.isConnected) {
                        Log.i(TAG, "connect: already connected")
                        return@runCatchingCancellable
                    }
                    Log.i(TAG, "connect: $host:$port")
                    forgetShell()
                    val ok = mgr.connect(host, port)
                    check(ok || mgr.isConnected) { "connect refused by adbd at $host:$port" }
                    connectedPort = port
                    Log.i(TAG, "connect: established")
                }
            }
        }

    enum class ConnectOutcome { NONE, CONNECTED, NOT_FOUND, REFUSED }
    @Volatile var lastConnect: ConnectOutcome = ConnectOutcome.NONE

    suspend fun autoConnect(context: Context, timeoutMs: Long = 5_000): Result<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                lastConnect = ConnectOutcome.NONE
                runCatchingCancellable {
                    val mgr = manager(context)
                    if (mgr.isConnected) {
                        Log.i(TAG, "autoConnect: already connected")
                        lastConnect = ConnectOutcome.CONNECTED
                        return@runCatchingCancellable
                    }
                    forgetShell()

                    val discovered = discoverPort(context, AdbMdns.SERVICE_TYPE_TLS_CONNECT, timeoutMs)
                    if (discovered != null) {
                        Log.i(TAG, "autoConnect: mDNS found connect port $discovered")
                        val accepted = runCatchingCancellable { mgr.connect(LOOPBACK, discovered) }
                            .onFailure { Log.w(TAG, "autoConnect: port $discovered refused us - ${it.message}") }
                            .getOrDefault(false) || mgr.isConnected
                        if (accepted) {
                            lastConnect = ConnectOutcome.CONNECTED
                            connectedPort = discovered
                            return@runCatchingCancellable
                        }
                        Log.w(TAG, "autoConnect: mDNS port $discovered did not accept us")
                        lastConnect = ConnectOutcome.REFUSED
                    } else {
                        Log.i(TAG, "autoConnect: no mDNS advertisement")
                        lastConnect = ConnectOutcome.NOT_FOUND
                    }

                    Log.i(TAG, "autoConnect: trying fixed port $LEGACY_TCP_PORT")
                    val ok = mgr.connect(LOOPBACK, LEGACY_TCP_PORT)
                    check(ok || mgr.isConnected) {
                        "no adbd found by mDNS, and nothing listening on $LEGACY_TCP_PORT"
                    }
                    lastConnect = ConnectOutcome.CONNECTED
                    connectedPort = LEGACY_TCP_PORT
                }
            }
        }

    private fun forgetShell() {
        shellRef.getAndSet(null)?.let { runCatching { it.close() } }
    }

    suspend fun discoverPort(
        context: Context,
        serviceType: String,
        timeoutMs: Long = 5_000,
    ): Int? = withContext(Dispatchers.IO) {
        val stopped = AtomicBoolean(false)
        var mdnsRef: AdbMdns? = null
        fun stopMdns() {
            if (stopped.compareAndSet(false, true)) {
                runCatching { mdnsRef?.stop() }
            }
        }
        try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Int?> { cont ->
                    val port = AtomicInteger(-1)
                    val mdns = AdbMdns(context.applicationContext, serviceType) { _: InetAddress?, p: Int ->
                        if (p > 0 && port.compareAndSet(-1, p)) {
                            if (cont.isActive) cont.resume(p)
                        }
                    }
                    mdnsRef = mdns
                    cont.invokeOnCancellation {
                        stopMdns()
                    }
                    try {
                        mdns.start()
                    } catch (_: Throwable) {
                        stopMdns()
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } finally {
            stopMdns()
        }
    }

    suspend fun exec(command: String, timeoutMs: Long = 15_000): Result<String> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val mgr = manager
                if (mgr == null || !mgr.isConnected) {
                    return@withLock Result.failure(IllegalStateException("ADB is not connected"))
                }

                runCatchingCancellable {
                    val activeSession = AtomicReference<ShellSession?>(shellRef.get())
                    watched(timeoutMs, onTimeout = {
                        Log.w(TAG, "exec: '${command.substringBefore(' ')} ...' timed out after ${timeoutMs}ms")
                        val timedOut = activeSession.getAndSet(null)
                        if (timedOut != null) {
                            shellRef.compareAndSet(timedOut, null)
                            timedOut.closeImmediately()
                        } else {
                            shellRef.set(null)
                            runCatching { mgr.close() }
                        }
                    }) {
                        val open = activeSession.get() ?: runCatching { ShellSession(mgr.openStream(SHELL_SERVICE)) }
                            .getOrElse { t ->
                                runCatching { mgr.close() }
                                shellRef.set(null)
                                throw t
                            }
                            .also {
                                activeSession.set(it)
                                shellRef.set(it)
                            }
                        try {
                            open.run(command)
                        } catch (t: Throwable) {
                            shellRef.compareAndSet(open, null)
                            activeSession.compareAndSet(open, null)
                            open.closeImmediately()
                            throw t
                        }
                    }
                }
            }
        }

    private class ShellSession(private val stream: AdbStream) {
        private val input = stream.openInputStream().bufferedReader(Charsets.UTF_8)
        private val output = stream.openOutputStream()
        private var commandCount = 0

        fun run(command: String): String {
            val sentinel = "__RIVO_SENTINEL_${++commandCount}__"
            val wrapped = "$command\necho $sentinel\n"
            output.write(wrapped.toByteArray(Charsets.UTF_8))
            output.flush()

            val lines = mutableListOf<String>()
            while (true) {
                val line = input.readLine() ?: error("Stream closed before sentinel was seen")
                if (line.trim() == sentinel) break
                lines.add(line)
            }
            return lines.joinToString("\n")
        }

        fun close() {
            runCatching { output.write("exit\n".toByteArray(Charsets.UTF_8)); output.flush() }
            runCatching { stream.close() }
        }

        fun closeImmediately() {
            runCatching { stream.close() }
        }
    }

    suspend fun close() {
        mutex.withLock {
            forgetShell()
            runCatching { manager?.close() }
            manager = null
            lastKnownConnected = false
            connectedPort = 0
        }
    }
}
