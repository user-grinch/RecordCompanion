/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder

import android.app.Application
import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.setup.Setup
import com.grinch.rivorecorder.system.GlobalSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Keeps the off-Wi-Fi shield (adb_enabled=1) armed against OEM auto-disable and
 * silently revives the capture daemon whenever Wi-Fi becomes available after a reboot or kill.
 */
class RivoRecorderApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        registerUsbDebuggingWatch()
        registerWifiAutoRevive()
    }

    private fun registerUsbDebuggingWatch() {
        val uri = Settings.Global.getUriFor(GlobalSettings.ADB_ENABLED)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                if (!Setup.isComplete(this@RivoRecorderApplication)) return
                if (!Setup.hasSecureSettings(this@RivoRecorderApplication)) return
                if (!GlobalSettings.isOn(this@RivoRecorderApplication, GlobalSettings.ADB_ENABLED)) {
                    appScope.launch {
                        if (DaemonLauncher.isRunningConfirmed(this@RivoRecorderApplication)) {
                            Log.i(TAG, "UsbDebuggingWatch: restoring adb_enabled=1 to protect daemon off Wi-Fi")
                            runCatching {
                                GlobalSettings.set(this@RivoRecorderApplication, GlobalSettings.ADB_ENABLED, true)
                            }
                        }
                    }
                }
            }
        }
        runCatching {
            contentResolver.registerContentObserver(uri, false, observer)
        }.onFailure { err ->
            Log.w(TAG, "Could not register UsbDebuggingWatch: ${err.message}")
        }
    }

    private fun registerWifiAutoRevive() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                appScope.launch {
                    Setup.trySilentRevive(this@RivoRecorderApplication)
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
        }.onFailure { err ->
            Log.w(TAG, "Could not register Wi-Fi auto-revive callback: ${err.message}")
        }
    }

    companion object {
        private const val TAG = "RecorderCompanionApp"
    }
}
