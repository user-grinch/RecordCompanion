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

package com.grinch.rivorecorder.system

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log

object GlobalSettings {

    private const val TAG = "RivoRecorder"

    const val ADB_ENABLED = "adb_enabled"
    const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    const val DEVELOPMENT_SETTINGS_ENABLED = "development_settings_enabled"

    private val HIDEABLE = setOf(ADB_ENABLED, DEVELOPMENT_SETTINGS_ENABLED)
    const val HIDDEN_FROM_SDK = 37

    enum class Reading { ON, OFF, UNKNOWN }

    @Volatile
    internal var actAsHidden = false

    fun isOn(context: Context, name: String): Boolean = read(context, name) == Reading.ON

    fun read(context: Context, name: String): Reading {
        val value = if (actAsHidden && name in HIDEABLE) 0
        else Settings.Global.getInt(context.contentResolver, name, 0)
        return classify(name, value, Build.VERSION.SDK_INT)
    }

    internal fun classify(name: String, value: Int, sdk: Int): Reading = when {
        value == 1 -> Reading.ON
        sdk >= HIDDEN_FROM_SDK && name in HIDEABLE -> Reading.UNKNOWN
        else -> Reading.OFF
    }

    fun set(context: Context, name: String, on: Boolean): Boolean = runCatching {
        Settings.Global.putInt(context.contentResolver, name, if (on) 1 else 0)
        true
    }.getOrElse {
        Log.w(TAG, "settings: cannot write $name - ${it.javaClass.simpleName}")
        false
    }
}
