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

package com.grinch.rivorecorder.setup

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.adb.AdbTransport
import com.grinch.rivorecorder.system.GlobalSettings
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var running = false

    @Volatile
    private var timedOut = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote(PairingNotification.build(this, getString(R.string.setup_pairing_progress), withReply = false))

        if (timedOut) {
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (running) {
            return START_NOT_STICKY
        }

        val code = pairingCodeFrom(
            intent?.let { RemoteInput.getResultsFromIntent(it) }
                ?.getCharSequence(PairingNotification.KEY_CODE),
        )

        if (code == null) {
            finishWith(getString(R.string.pairing_not_six_digits), withReply = true)
            return START_NOT_STICKY
        }

        running = true
        scope.launch {
            try {
                run(code)
            } finally {
                running = false
            }
        }
        return START_NOT_STICKY
    }

    private fun promote(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    PairingNotification.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
                )
            } else {
                startForeground(PairingNotification.NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "pairing service: startForeground failed, posting plain notification", t)
            getSystemService(NotificationManager::class.java)
                .notify(PairingNotification.NOTIFICATION_ID, notification)
        }
    }

    private suspend fun run(code: String) {
        val app = applicationContext
        try {
            val port = AdbTransport.discoverPort(
                app, AdbMdns.SERVICE_TYPE_TLS_PAIRING, timeoutMs = 15_000,
            )
            if (port == null) {
                finishWith(
                    getString(R.string.pairing_no_dialog),
                    withReply = true,
                )
                return
            }

            if (AdbTransport.pair(app, AdbTransport.LOOPBACK, port, code).isFailure) {
                finishWith(
                    getString(R.string.pairing_rejected),
                    withReply = true,
                )
                return
            }

            Setup.markPaired(app)

            if (!waitAndConnect(app)) {
                finishWith(getString(R.string.pairing_switches_timeout), withReply = false)
                return
            }

            say(getString(R.string.pairing_starting_daemon))
            if (Setup.finish(app).isSuccess) {
                Log.i(TAG, "pairing service: setup finished successfully")
                stopForeground(STOP_FOREGROUND_REMOVE)
                PairingNotification.dismiss(app)
                stopSelf()
            } else {
                finishWith(
                    getString(R.string.pairing_daemon_failed),
                    withReply = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "pairing service: error", t)
            finishWith(getString(R.string.pairing_error, t.message ?: t.javaClass.simpleName), withReply = false)
        }
    }

    private suspend fun waitAndConnect(app: Context): Boolean {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val usb = Setup.usbDebugging(app)
            val usbOff = usb == GlobalSettings.Reading.OFF
            val wd = Setup.wirelessDebuggingOn(app)
            when {
                usbOff && !wd -> say(getString(R.string.pairing_enable_both))
                usbOff -> say(getString(R.string.pairing_enable_usb))
                !wd -> say(getString(R.string.pairing_enable_wireless))
                else -> {
                    say(getString(R.string.setup_connecting))
                    if (AdbTransport.autoConnect(app, timeoutMs = 4_000).isSuccess) return true
                }
            }
            delay(1_000)
        }
        return false
    }

    private fun say(text: String, withReply: Boolean = false) {
        getSystemService(NotificationManager::class.java)
            .notify(PairingNotification.NOTIFICATION_ID, PairingNotification.build(this, text, withReply = withReply))
    }

    private fun finishWith(text: String, withReply: Boolean) {
        say(text, withReply = withReply)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        if (timedOut) return
        timedOut = true
        Log.w(TAG, "pairing service: shortService timeout reached (startId=$startId)")
        running = false
        scope.cancel()
        say(getString(R.string.pairing_timed_out), withReply = false)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RivoRecorder"
        private const val WAIT_MS = 60_000L

        internal fun pairingCodeFrom(input: CharSequence?): String? =
            input?.toString()?.filter(Char::isDigit)?.takeIf { it.length == 6 }
    }
}
