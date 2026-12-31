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
import com.grinch.rivorecorder.R

internal object ShellGrant {

    const val MONITORING_PROPERTY = "persist.sys.permission.enable"

    @Volatile
    internal var actAsRefused = false

    internal const val REFUSAL =
        "Exception occurred while executing 'grant':\n" +
            "java.lang.SecurityException: grantRuntimePermission: Neither user 2000 nor current " +
            "process has android.permission.GRANT_RUNTIME_PERMISSIONS.\npm-exit=255"

    enum class Outcome {
        GRANTED,
        REFUSED,
        NOT_GRANTED,
    }

    fun grantCommand(packageName: String, permission: String): String =
        "pm grant $packageName $permission 2>&1; echo pm-exit=\$?"

    fun readBackCommand(packageName: String, permission: String): String =
        "dumpsys package $packageName | grep -F -e 'Package [$packageName]' -e '${permission.substringAfterLast('.')}'"

    fun outcome(packageName: String, permission: String, grant: String, readBack: String?): Outcome {
        val lines = readBack.orEmpty().lines().map { it.trim() }
        if (lines.any { it.contains("$permission: granted=true") }) return Outcome.GRANTED
        if (refused(grant)) return Outcome.REFUSED
        val listed = lines.any { it.startsWith("Package [$packageName]") }
        return when {
            listed -> Outcome.NOT_GRANTED
            exitStatus(grant) == 0 -> Outcome.GRANTED
            else -> Outcome.NOT_GRANTED
        }
    }

    fun refused(grant: String): Boolean =
        grant.contains("SecurityException") || grant.contains("GRANT_RUNTIME_PERMISSIONS")

    private fun exitStatus(grant: String): Int? =
        Regex("""pm-exit=(\d+)""").find(grant)?.groupValues?.get(1)?.toIntOrNull()

    fun monitoring(property: String?): Boolean? = when (property?.trim()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    fun switchMayBeOff(): Boolean =
        DeviceSkin.current() == DeviceSkin.OPLUS && switchMayBeOff(SystemProperty.read(MONITORING_PROPERTY))

    internal fun switchMayBeOff(property: String?): Boolean = monitoring(property) != false

    fun advice(context: Context, outcome: Outcome, skin: DeviceSkin, monitoring: Boolean?): String {
        val what = if (outcome == Outcome.REFUSED) R.string.grant_refused else R.string.grant_not_given
        val todo = when {
            monitoring == true || (monitoring == null && skin == DeviceSkin.OPLUS) -> R.string.grant_fix_switch_first
            monitoring == false -> R.string.grant_fix_restart
            skin == DeviceSkin.XIAOMI -> R.string.grant_fix_xiaomi
            else -> R.string.grant_fix_generic
        }
        return "${context.getString(what)} ${context.getString(todo)}"
    }
}
