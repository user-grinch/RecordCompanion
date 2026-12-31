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

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.adb.AdbIdentity
import com.grinch.rivorecorder.adb.AdbTransport
import com.grinch.rivorecorder.daemon.DaemonClient
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.system.DeviceSkin
import com.grinch.rivorecorder.system.GlobalSettings
import com.grinch.rivorecorder.system.OemReadinessHelper
import com.grinch.rivorecorder.system.ShellGrant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class SetupStep {
    CHECKING,
    NEEDS_PERMISSIONS,
    NEEDS_DEVELOPER_OPTIONS,
    NEEDS_PAIRING,
    NEEDS_CONNECTION,
    FINISHING,
    READY,
}

object Setup {

    private const val TAG = "RivoRecorder"
    private const val PREFS_NAME = "rivo_recorder_prefs"
    private const val KEY_COMPLETE = "setup_complete"
    private const val KEY_PAIRED = "setup_paired"
    private const val KEY_DEV_OPTIONS_CONFIRMED = "setup_dev_options_confirmed"
    private const val PERMISSION = android.Manifest.permission.WRITE_SECURE_SETTINGS

    private val setupMutex = Mutex()

    fun hasSecureSettings(context: Context): Boolean =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun developerOptions(context: Context): GlobalSettings.Reading {
        if (wirelessDebuggingOn(context)) return GlobalSettings.Reading.ON
        val read = GlobalSettings.read(context, GlobalSettings.DEVELOPMENT_SETTINGS_ENABLED)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return if (read == GlobalSettings.Reading.UNKNOWN &&
            prefs.getBoolean(KEY_DEV_OPTIONS_CONFIRMED, false)
        ) GlobalSettings.Reading.ON else read
    }

    fun developerOptionsOn(context: Context): Boolean =
        developerOptions(context) == GlobalSettings.Reading.ON

    fun confirmDeveloperOptions(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_DEV_OPTIONS_CONFIRMED, true) }
    }

    fun isComplete(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_COMPLETE, false)
    }

    fun markComplete(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_COMPLETE, true) }
    }

    fun hasPaired(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_PAIRED, false) && AdbIdentity.exists(context)
    }

    fun markPaired(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit { putBoolean(KEY_PAIRED, true) }
    }

    fun wirelessDebuggingOn(context: Context): Boolean =
        GlobalSettings.isOn(context, GlobalSettings.ADB_WIFI_ENABLED)

    fun usbDebugging(context: Context): GlobalSettings.Reading =
        GlobalSettings.read(context, GlobalSettings.ADB_ENABLED)

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * Silently re-enables Wireless Debugging (using WRITE_SECURE_SETTINGS) and revives the
     * loopback capture daemon whenever Wi-Fi is available and the daemon is not running.
     * Once active, adb_enabled=1 keeps the daemon alive even after Wi-Fi is turned off.
     */
    suspend fun trySilentRevive(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isComplete(context) || !hasPaired(context) || !hasSecureSettings(context)) {
            return@withContext false
        }
        if (DaemonLauncher.isRunningConfirmed(context)) {
            runCatching { GlobalSettings.set(context, GlobalSettings.ADB_ENABLED, true) }
            return@withContext true
        }
        if (!isOnWifi(context)) {
            return@withContext false
        }
        val res = finish(context)
        if (res.isSuccess) {
            Log.i(TAG, "trySilentRevive: daemon revived automatically on Wi-Fi")
        } else {
            Log.w(TAG, "trySilentRevive: could not revive (${res.exceptionOrNull()?.message})")
        }
        res.isSuccess
    }

    fun openAboutPhone(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            openSettings(context)
        }
    }

    fun openSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openWirelessDebugging(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            openSettings(context)
        }
    }

    fun missingPermissions(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return true
            }
        }
        return false
    }

    suspend fun currentStep(context: Context): SetupStep = withContext(Dispatchers.IO) {
        setupMutex.withLock {
            if (missingPermissions(context)) {
                return@withLock SetupStep.NEEDS_PERMISSIONS
            }

            if (DaemonLauncher.isRunningConfirmed(context)) {
                if (hasSecureSettings(context)) {
                    runCatching { GlobalSettings.set(context, GlobalSettings.ADB_ENABLED, true) }
                }
                markComplete(context)
                return@withLock SetupStep.READY
            }

            if (hasPaired(context) && !AdbTransport.isConnected) {
                if (!wirelessDebuggingOn(context) && hasSecureSettings(context) && isOnWifi(context)) {
                    runCatching {
                        GlobalSettings.set(context, GlobalSettings.ADB_ENABLED, true)
                        GlobalSettings.set(context, GlobalSettings.ADB_WIFI_ENABLED, true)
                    }
                    kotlinx.coroutines.delay(500L)
                }
                if (wirelessDebuggingOn(context)) {
                    AdbTransport.autoConnect(context, timeoutMs = 3_000)
                }
            }

            if (!AdbTransport.isConnected) {
                return@withLock if (!developerOptionsOn(context)) {
                    SetupStep.NEEDS_DEVELOPER_OPTIONS
                } else if (hasPaired(context)) {
                    SetupStep.NEEDS_CONNECTION
                } else {
                    SetupStep.NEEDS_PAIRING
                }
            }

            SetupStep.FINISHING
        }
    }

    suspend fun finish(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        setupMutex.withLock {
            runCatching {
                if (!AdbTransport.isConnected) {
                    if (hasSecureSettings(context) && !wirelessDebuggingOn(context)) {
                        GlobalSettings.set(context, GlobalSettings.ADB_ENABLED, true)
                        GlobalSettings.set(context, GlobalSettings.ADB_WIFI_ENABLED, true)
                        kotlinx.coroutines.delay(500L)
                    }
                    AdbTransport.autoConnect(context, timeoutMs = 4_000).getOrElse {
                        // The setup screen shows this text; the technical reason stays in the cause and in the log
                        throw IllegalStateException(context.getString(R.string.setup_connect_failed), it)
                    }
                }

                if (!hasSecureSettings(context)) {
                    val pkg = context.packageName
                    val grant = AdbTransport.exec(ShellGrant.grantCommand(pkg, PERMISSION)).getOrElse {
                        error(context.getString(R.string.setup_connection_lost, it.message ?: it.javaClass.simpleName))
                    }
                    val readBack = AdbTransport.exec(ShellGrant.readBackCommand(pkg, PERMISSION)).getOrNull()
                    val outcome = ShellGrant.outcome(pkg, PERMISSION, grant, readBack)
                    Log.i(TAG, "setup: grant outcome -> $outcome")
                    if (outcome != ShellGrant.Outcome.GRANTED) {
                        val property = AdbTransport.exec("getprop ${ShellGrant.MONITORING_PROPERTY}").getOrNull()
                        error(ShellGrant.advice(context, outcome, DeviceSkin.current(), ShellGrant.monitoring(property)))
                    }
                }

                // Keep USB debugging enabled as an off-Wi-Fi shield so turning Wi-Fi off
                // does not tear down adbd and cgroup-kill the loopback capture daemon.
                if (hasSecureSettings(context)) {
                    runCatching { GlobalSettings.set(context, GlobalSettings.ADB_ENABLED, true) }
                }

                // Best-effort: lift background/doze/autostart restrictions via ADB shell where permitted
                val pkg = context.packageName
                runCatching { AdbTransport.exec("dumpsys deviceidle whitelist +$pkg") }
                runCatching { AdbTransport.exec("appops set $pkg RUN_IN_BACKGROUND allow") }
                runCatching { AdbTransport.exec("appops set $pkg RUN_ANY_IN_BACKGROUND allow") }
                if (OemReadinessHelper.isXiaomi()) {
                    runCatching { AdbTransport.exec("appops set $pkg ${OemReadinessHelper.OP_AUTO_START} allow") }
                }

                DaemonLauncher.ensureRunning(context).getOrThrow()
                DaemonLauncher.syncPersistedSettings(context)
                markComplete(context)
                OemReadinessHelper.notifyCompanionStatusChanged(context)
            }
        }
    }

    suspend fun reset(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        setupMutex.withLock {
            runCatching {
                DaemonClient.quitReply(context)
                runCatching { DaemonLauncher.stop(context) }
                AdbTransport.close()
                AdbIdentity.forget(context)
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit {
                    remove(KEY_COMPLETE)
                    remove(KEY_PAIRED)
                    remove(KEY_DEV_OPTIONS_CONFIRMED)
                }
                OemReadinessHelper.notifyCompanionStatusChanged(context)
            }
        }
    }
}
