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

import com.grinch.rivorecorder.R
import androidx.annotation.StringRes
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

internal object AutoStart {

    private const val TAG = "RivoRecorder"

    private val CANDIDATES = listOf(
        "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.hihonor.systemmanager" to "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        "com.letv.android.letvsafe" to "com.letv.android.letvsafe.AutobootManageActivity",
        "com.asus.mobilemanager" to "com.asus.mobilemanager.entry.FunctionActivity",
        "com.meizu.safe" to "com.meizu.safe.security.SHOW_APPSEC",
    )

    @Volatile
    private var resolvedComponent: ComponentName? = null

    @Volatile
    private var componentLookupDone: Boolean = false

    private fun candidate(context: Context): Intent? {
        val component = if (componentLookupDone) {
            resolvedComponent
        } else {
            synchronized(this) {
                if (!componentLookupDone) {
                    val manager = context.applicationContext.packageManager
                    var found: ComponentName? = null
                    for ((pkg, activity) in CANDIDATES) {
                        val cn = ComponentName(pkg, activity)
                        val resolved = runCatching {
                            manager.resolveActivity(Intent().setComponent(cn), 0)
                        }.getOrNull()
                        if (resolved != null) {
                            found = cn
                            break
                        }
                    }
                    resolvedComponent = found
                    componentLookupDone = true
                }
                resolvedComponent
            }
        }
        return component?.let { Intent().setComponent(it) }
    }

    fun available(context: Context): Boolean = candidate(context) != null

    fun open(context: Context) {
        candidate(context)?.let { intent ->
            val launched = runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (launched) return
            Log.w(TAG, "autostart: ${intent.component?.className} would not open")
        }
        runCatching {
            context.startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Log.w(TAG, "autostart: could not open any settings screen", it) }
    }

    fun label(context: Context): String =
        context.getString(labelResFor(candidate(context)?.component?.packageName) ?: R.string.autostart_label_fallback)

    /** OEM name of the start-up screen, or null when the package is not a known manager. */
    @StringRes
    internal fun labelResFor(pkg: String?): Int? = when (pkg) {
        "com.hihonor.systemmanager", "com.huawei.systemmanager" -> R.string.autostart_label_huawei
        "com.miui.securitycenter" -> R.string.oem_autostart_title
        "com.coloros.safecenter", "com.oppo.safe" -> R.string.autostart_label_oppo
        "com.vivo.permissionmanager", "com.iqoo.secure" -> R.string.autostart_label_vivo
        "com.samsung.android.lool" -> R.string.oem_battery_title
        else -> null
    }

    data class Screen(val label: String, val instruction: String)

    fun screen(context: Context): Screen? = candidate(context)?.component?.let {
        Screen(
            label = context.getString(labelResFor(it.packageName) ?: R.string.autostart_label_generic),
            instruction = context.getString(instructionResFor(it.packageName, it.className))
        )
    }

    @StringRes
    internal fun instructionResFor(pkg: String?, activity: String?): Int = when {
        activity?.endsWith(".ProtectActivity") == true -> R.string.autostart_instr_protect
        pkg == "com.hihonor.systemmanager" || pkg == "com.huawei.systemmanager" -> R.string.autostart_instr_huawei
        pkg == "com.miui.securitycenter" || pkg == "com.coloros.safecenter" || pkg == "com.oppo.safe" ||
            pkg == "com.vivo.permissionmanager" || pkg == "com.letv.android.letvsafe" -> R.string.autostart_instr_switch
        pkg == "com.samsung.android.lool" -> R.string.autostart_instr_samsung
        else -> R.string.autostart_instr_generic
    }
}
