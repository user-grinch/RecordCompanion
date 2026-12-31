/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Triggers a silent daemon revive after boot or app update if Wi-Fi and WRITE_SECURE_SETTINGS are ready.
 */
class BootReviveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val appContext = context.applicationContext ?: context
        if (!Setup.isComplete(appContext) || !Setup.hasPaired(appContext)) return

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val revived = withTimeoutOrNull(8_500L) {
                    // Give Wi-Fi stack a brief moment after boot to associate while staying under the 10s ANR window
                    delay(2_000L)
                    runCatching { Setup.trySilentRevive(appContext) }.getOrDefault(false)
                } ?: false
                Log.i("RivoRecorder", "BootReviveReceiver($action): revived=$revived")
            } finally {
                pending.finish()
            }
        }
    }
}
