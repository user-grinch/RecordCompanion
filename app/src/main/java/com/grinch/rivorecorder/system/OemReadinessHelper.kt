/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.system

import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.service.AuthorizedAppsStore
import android.Manifest
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.lang.reflect.Method
import java.util.Locale

enum class OemCheckId {
    NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    BACKGROUND_UNRESTRICTED,
    OEM_AUTOSTART,
    OEM_BATTERY_SAVER,
    OEM_BACKGROUND_POPUP,
}

data class OemCheckItem(
    val id: OemCheckId,
    val title: String,
    val subtitle: String,
    val isReady: Boolean,
    val isCritical: Boolean,
    val actionLabel: String,
    val canConfirmManually: Boolean = false,
)

object OemReadinessHelper {

    private const val TAG = "RivoRecorderOEM"
    private const val PREFS_NAME = "rivo_recorder_prefs"
    private const val KEY_CONFIRMED_PREFIX = "oem_confirmed_"

    const val RIVO_PACKAGE = "com.grinch.rivo4"
    const val ACTION_STATUS_CHANGED = "com.grinch.rivorecorder.STATUS_CHANGED"

    const val OP_AUTO_START = 10008
    const val OP_SHOW_WHEN_LOCKED = 10020
    const val OP_BACKGROUND_START_ACTIVITY = 10021

    private fun appCtx(context: Context): Context = context.applicationContext ?: context

    fun notifyCompanionStatusChanged(context: Context) {
        val ctx = appCtx(context)
        val targets = AuthorizedAppsStore.listAuthorized(ctx)
            .map { it.packageName }
            .distinct()
        for (pkg in targets) {
            runCatching {
                val intent = Intent(ACTION_STATUS_CHANGED).apply {
                    setPackage(pkg)
                }
                ctx.sendBroadcast(intent)
            }.onFailure { err ->
                Log.v(TAG, "Status change broadcast skipped for $pkg: ${err.message}")
            }
        }
    }

    fun manufacturerDisplayName(): String = when {
        isXiaomi() -> "Xiaomi"
        isSamsung() -> "Samsung"
        isOppo() -> "OPPO"
        isRealme() -> "realme"
        isOnePlus() -> "OnePlus"
        isVivo() -> "vivo"
        isHuawei() -> "Huawei"
        isHonor() -> "HONOR"
        isTranssion() -> "TECNO / Infinix"
        isAsus() -> "ASUS"
        isMeizu() -> "Meizu"
        isMotorola() -> "Motorola"
        else -> Build.MANUFACTURER.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase() else it.toString()
        }.ifBlank { "Android" }
    }

    private val deviceId: String by lazy {
        "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)
    }

    @Volatile
    private var appOpsCheckMethodResolved = false

    @Volatile
    private var appOpsCheckMethod: Method? = null

    fun isXiaomi(): Boolean =
        deviceId.contains("xiaomi") || deviceId.contains("redmi") || deviceId.contains("poco")

    fun isSamsung(): Boolean = deviceId.contains("samsung")
    fun isOppo(): Boolean = deviceId.contains("oppo")
    fun isRealme(): Boolean = deviceId.contains("realme")
    fun isOnePlus(): Boolean = deviceId.contains("oneplus")
    fun isVivo(): Boolean = deviceId.contains("vivo") || deviceId.contains("iqoo")

    fun isHuawei(): Boolean = deviceId.contains("huawei")
    fun isHonor(): Boolean = deviceId.contains("honor")
    fun isTranssion(): Boolean =
        deviceId.contains("transsion") || deviceId.contains("tecno") || deviceId.contains("infinix") || deviceId.contains("itel")

    fun isAsus(): Boolean = deviceId.contains("asus")
    fun isMeizu(): Boolean = deviceId.contains("meizu")
    fun isMotorola(): Boolean = deviceId.contains("motorola") || deviceId.contains("lenovo")

    fun requiresOemAutostart(): Boolean =
        isXiaomi() || isOppo() || isRealme() || isOnePlus() || isVivo() ||
                isHuawei() || isHonor() || isTranssion() || isAsus() || isMeizu()

    fun requiresOemBatteryStep(): Boolean =
        isXiaomi() || isSamsung() || isOppo() || isRealme() || isOnePlus() ||
                isVivo() || isHuawei() || isHonor() || isTranssion() || isAsus() || isMotorola()

    fun hasNotificationsEnabled(context: Context): Boolean {
        val ctx = appCtx(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm?.areNotificationsEnabled() ?: true
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val ctx = appCtx(context)
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    fun isBackgroundRestricted(context: Context): Boolean {
        val ctx = appCtx(context)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return am.isBackgroundRestricted
    }

    private fun resolveAppOpsCheckMethod(appOps: AppOpsManager): Method? {
        if (appOpsCheckMethodResolved) return appOpsCheckMethod
        return synchronized(this) {
            if (!appOpsCheckMethodResolved) {
                val candidateMethods = listOf(
                    "checkOpNoThrow",
                    "unsafeCheckOpNoThrow",
                    "unsafeCheckOpRawNoThrow",
                    "checkOp"
                )
                var resolved: Method? = null
                for (methodName in candidateMethods) {
                    try {
                        resolved = appOps.javaClass.getMethod(
                            methodName,
                            Int::class.javaPrimitiveType,
                            Int::class.javaPrimitiveType,
                            String::class.java
                        )
                        break
                    } catch (_: Throwable) {
                        // Try next reflection signature
                    }
                }
                appOpsCheckMethod = resolved
                appOpsCheckMethodResolved = true
            }
            appOpsCheckMethod
        }
    }

    fun checkAppOp(context: Context, op: Int): Boolean? {
        val ctx = appCtx(context)
        val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return null
        val method = resolveAppOpsCheckMethod(appOps) ?: return null
        return try {
            val result = method.invoke(appOps, op, Process.myUid(), ctx.packageName) as? Int ?: return null
            result == AppOpsManager.MODE_ALLOWED
        } catch (_: Throwable) {
            null
        }
    }

    fun isXiaomiAutostartGranted(context: Context): Boolean {
        val opResult = checkAppOp(context, OP_AUTO_START)
        return when (opResult) {
            true -> true
            // Do not let manual confirmation mask an explicitly denied OP_AUTO_START:
            // HyperOS / MIUI blocks cross-app bindService when OP_AUTO_START is denied.
            false -> false
            null -> isManuallyConfirmed(context, OemCheckId.OEM_AUTOSTART)
        }
    }

    fun isXiaomiBackgroundStartGranted(context: Context): Boolean {
        val bgStart = checkAppOp(context, OP_BACKGROUND_START_ACTIVITY)
        val lockScreen = checkAppOp(context, OP_SHOW_WHEN_LOCKED)
        return when {
            bgStart == true -> true
            bgStart == false -> isManuallyConfirmed(context, OemCheckId.OEM_BACKGROUND_POPUP)
            lockScreen == true -> true
            else -> isManuallyConfirmed(context, OemCheckId.OEM_BACKGROUND_POPUP)
        }
    }

    fun isManuallyConfirmed(context: Context, id: OemCheckId): Boolean {
        return appCtx(context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONFIRMED_PREFIX + id.name, false)
    }

    fun setManuallyConfirmed(context: Context, id: OemCheckId, confirmed: Boolean) {
        appCtx(context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putBoolean(KEY_CONFIRMED_PREFIX + id.name, confirmed)
        }
        notifyCompanionStatusChanged(context)
    }

    fun buildChecklist(context: Context): List<OemCheckItem> {
        val ctx = appCtx(context)
        val items = mutableListOf<OemCheckItem>()

        val notifOk = hasNotificationsEnabled(ctx)
        items.add(
            OemCheckItem(
                id = OemCheckId.NOTIFICATIONS,
                title = ctx.getString(R.string.setup_notifications_title),
                subtitle = if (notifOk) {
                    ctx.getString(R.string.oem_allowed)
                } else {
                    ctx.getString(R.string.oem_notifications_needed)
                },
                isReady = notifOk,
                isCritical = true,
                actionLabel = ctx.getString(R.string.oem_action_allow),
            )
        )

        val batteryIgnored = isIgnoringBatteryOptimizations(ctx)
        items.add(
            OemCheckItem(
                id = OemCheckId.BATTERY_OPTIMIZATION,
                title = ctx.getString(R.string.oem_battery_title),
                subtitle = if (batteryIgnored) {
                    ctx.getString(R.string.oem_unrestricted)
                } else {
                    ctx.getString(R.string.oem_battery_needed)
                },
                isReady = batteryIgnored,
                isCritical = true,
                actionLabel = ctx.getString(R.string.oem_action_unrestrict),
            )
        )

        if (isBackgroundRestricted(ctx)) {
            items.add(
                OemCheckItem(
                    id = OemCheckId.BACKGROUND_UNRESTRICTED,
                    title = ctx.getString(R.string.oem_bg_restricted_title),
                    subtitle = ctx.getString(R.string.oem_bg_restricted_sum),
                    isReady = false,
                    isCritical = true,
                    actionLabel = ctx.getString(R.string.oem_action_fix),
                )
            )
        }

        val autoStartScreen = AutoStart.screen(ctx)
        if (requiresOemAutostart() || autoStartScreen != null) {
            val opDetected = if (isXiaomi()) checkAppOp(ctx, OP_AUTO_START) else null
            val autoStartReady = when {
                isXiaomi() -> when (opDetected) {
                    true -> true
                    false -> false
                    null -> isManuallyConfirmed(ctx, OemCheckId.OEM_AUTOSTART)
                }
                else -> isManuallyConfirmed(ctx, OemCheckId.OEM_AUTOSTART)
            }
            val oemHint = when {
                isXiaomi() -> ctx.getString(R.string.oem_hint_autostart_xiaomi)
                isHuawei() || isHonor() -> ctx.getString(R.string.oem_hint_autostart_huawei)
                isOppo() || isRealme() || isOnePlus() -> ctx.getString(R.string.oem_hint_autostart_oppo)
                isVivo() -> ctx.getString(R.string.oem_hint_autostart_vivo)
                isTranssion() -> ctx.getString(R.string.oem_hint_autostart_transsion)
                isAsus() -> ctx.getString(R.string.oem_hint_autostart_asus)
                else -> autoStartScreen?.instruction ?: ctx.getString(R.string.oem_hint_autostart_generic)
            }
            items.add(
                OemCheckItem(
                    id = OemCheckId.OEM_AUTOSTART,
                    title = autoStartScreen?.label ?: ctx.getString(R.string.oem_autostart_title),
                    subtitle = oemHint,
                    isReady = autoStartReady,
                    isCritical = isXiaomi(),
                    actionLabel = ctx.getString(R.string.oem_action_open),
                    // On Xiaomi, only allow manual confirmation when AppOps reflection is unavailable
                    canConfirmManually = if (isXiaomi()) opDetected == null else true,
                )
            )
        }

        if (requiresOemBatteryStep()) {
            val confirmed = isManuallyConfirmed(ctx, OemCheckId.OEM_BATTERY_SAVER)
            val batteryHint = when {
                isXiaomi() -> ctx.getString(R.string.oem_battery_hint_xiaomi)
                isSamsung() -> ctx.getString(R.string.oem_battery_hint_samsung)
                isOppo() || isRealme() || isOnePlus() -> ctx.getString(R.string.oem_battery_hint_oppo)
                isVivo() -> ctx.getString(R.string.oem_battery_hint_vivo)
                isHuawei() || isHonor() -> ctx.getString(R.string.oem_battery_hint_huawei)
                isTranssion() -> ctx.getString(R.string.oem_battery_hint_transsion)
                else -> ctx.getString(R.string.oem_battery_hint_generic)
            }
            items.add(
                OemCheckItem(
                    id = OemCheckId.OEM_BATTERY_SAVER,
                    title = ctx.getString(R.string.oem_battery_saver_title),
                    subtitle = batteryHint,
                    isReady = confirmed,
                    isCritical = false,
                    actionLabel = ctx.getString(R.string.oem_action_open),
                    canConfirmManually = true,
                )
            )
        }

        if (isXiaomi() || isVivo() || isOppo() || isRealme() || isMeizu()) {
            val opBgDetected = if (isXiaomi()) checkAppOp(ctx, OP_BACKGROUND_START_ACTIVITY) else null
            val popupReady = when {
                isXiaomi() -> when {
                    opBgDetected == true -> true
                    opBgDetected == false -> isManuallyConfirmed(ctx, OemCheckId.OEM_BACKGROUND_POPUP)
                    checkAppOp(ctx, OP_SHOW_WHEN_LOCKED) == true -> true
                    else -> isManuallyConfirmed(ctx, OemCheckId.OEM_BACKGROUND_POPUP)
                }
                else -> isManuallyConfirmed(ctx, OemCheckId.OEM_BACKGROUND_POPUP)
            }
            val popupHint = when {
                isXiaomi() -> ctx.getString(R.string.oem_popup_hint_xiaomi)
                isVivo() -> ctx.getString(R.string.oem_popup_hint_vivo)
                else -> ctx.getString(R.string.oem_popup_hint_generic)
            }
            items.add(
                OemCheckItem(
                    id = OemCheckId.OEM_BACKGROUND_POPUP,
                    title = ctx.getString(R.string.oem_popup_title),
                    subtitle = popupHint,
                    isReady = popupReady,
                    isCritical = false,
                    actionLabel = ctx.getString(R.string.oem_action_open),
                    canConfirmManually = opBgDetected != true,
                )
            )
        }

        return items
    }

    fun isBackgroundReady(checklist: List<OemCheckItem>): Boolean =
        checklist.none { it.isCritical && !it.isReady }

    fun isBackgroundReady(context: Context): Boolean {
        val ctx = appCtx(context)
        if (!hasNotificationsEnabled(ctx)) return false
        if (!isIgnoringBatteryOptimizations(ctx)) return false
        if (isBackgroundRestricted(ctx)) return false
        if (isXiaomi() && !isXiaomiAutostartGranted(ctx)) return false
        return true
    }

    fun summary(context: Context): String {
        val checklist = buildChecklist(context)
        val criticalMissing = checklist.filter { it.isCritical && !it.isReady }
        if (criticalMissing.isNotEmpty()) {
            return "Needs: ${criticalMissing.joinToString(", ") { it.title }}"
        }
        val recommendedMissing = checklist.filter { !it.isCritical && !it.isReady }
        if (recommendedMissing.isNotEmpty()) {
            return "Ready (${recommendedMissing.size} optional)"
        }
        return "Ready"
    }

    fun openAction(context: Context, id: OemCheckId): Boolean {
        return when (id) {
            OemCheckId.NOTIFICATIONS -> openNotificationSettings(context)
            OemCheckId.BATTERY_OPTIMIZATION -> requestIgnoreBatteryOptimizations(context)
            OemCheckId.BACKGROUND_UNRESTRICTED -> openAppBatteryDetails(context)
            OemCheckId.OEM_AUTOSTART -> openOemAutostartSettings(context)
            OemCheckId.OEM_BATTERY_SAVER -> openOemBatterySaverSettings(context)
            OemCheckId.OEM_BACKGROUND_POPUP -> openOemOtherPermissions(context)
        }
    }

    fun openAppBatteryDetails(context: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            },
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        )
        return launchFirstWorkingIntent(context, intents)
    }

    fun openNotificationSettings(context: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        return launchFirstWorkingIntent(context, intents)
    }

    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        val intents = mutableListOf<Intent>()
        if (!isIgnoringBatteryOptimizations(context)) {
            intents.add(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
            )
        }
        intents.add(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        intents.add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        return launchFirstWorkingIntent(context, intents)
    }

    fun openOemAutostartSettings(context: Context): Boolean {
        val intents = mutableListOf<Intent>()

        if (isXiaomi()) {
            // Rivo Recorder has no launcher icon, so HyperOS/MIUI's global AutoStartManagementActivity
            // often hides it. App info directly exposes the "Background autostart" toggle for this package.
            intents.add(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                }
            )
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"
                    )
                }
            )
        }
        if (isOppo() || isRealme() || isOnePlus()) {
            intents.addAll(
                listOf(
                    ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                    ),
                    ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                    ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                    ComponentName(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.permission.startup.StartupAppListActivity"
                    ),
                    ComponentName(
                        "com.oneplus.security",
                        "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                    ),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isVivo()) {
            intents.addAll(
                listOf(
                    ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                    ),
                    ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                    ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.PurviewTabActivity"
                    ),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isHuawei()) {
            intents.addAll(
                listOf(
                    ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                    ),
                    ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
                    ),
                    ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.bootstart.BootStartActivity"
                    ),
                    ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.process.ProtectActivity"
                    ),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isHonor()) {
            intents.addAll(
                listOf(
                    ComponentName(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                    ),
                    ComponentName(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"
                    ),
                    ComponentName(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.optimize.bootstart.BootStartActivity"
                    ),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isTranssion()) {
            intents.addAll(
                listOf(
                    ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
                    ComponentName("com.transsion.phonemaster", "com.transsion.phonemaster.AutoStartActivity"),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isAsus()) {
            intents.addAll(
                listOf(
                    ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.autostart.AutoStartActivity"),
                    ComponentName("com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isMeizu()) {
            intents.add(
                Intent("com.meizu.safe.security.SHOW_APPSEC").apply {
                    putExtra("packageName", context.packageName)
                }
            )
        }

        intents.add(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        return launchFirstWorkingIntent(context, intents)
    }

    fun openOemBatterySaverSettings(context: Context): Boolean {
        val intents = mutableListOf<Intent>()

        if (isXiaomi()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                    )
                    putExtra("package_name", context.packageName)
                    putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager).toString())
                }
            )
        }
        if (isSamsung()) {
            intents.addAll(
                listOf(
                    ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                    ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                    ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                    ComponentName("com.samsung.android.sm", "com.samsung.android.sm.ui.battery.AppSleepListActivity"),
                    ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isHuawei()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.power.ui.HwPowerManagerActivity"
                    )
                }
            )
        }
        if (isHonor()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.power.ui.HwPowerManagerActivity"
                    )
                }
            )
        }
        if (isOppo() || isRealme() || isOnePlus()) {
            intents.addAll(
                listOf(
                    ComponentName(
                        "com.coloros.oppoguardelf",
                        "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
                    ),
                    ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionTopActivity"),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isVivo()) {
            intents.addAll(
                listOf(
                    ComponentName("com.vivo.abe", "com.vivo.abe.feature.screen.service.BatteryPerfDetailsActivity"),
                    ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                ).map { cn -> Intent().apply { component = cn } }
            )
        }
        if (isAsus()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.asus.mobilemanager",
                        "com.asus.mobilemanager.powersaver.PowerSaverSettings"
                    )
                }
            )
        }
        if (!isIgnoringBatteryOptimizations(context)) {
            intents.add(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
            )
        }
        intents.add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        intents.add(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        return launchFirstWorkingIntent(context, intents)
    }

    fun openOemOtherPermissions(context: Context): Boolean {
        val intents = mutableListOf<Intent>()
        if (isXiaomi()) {
            intents.add(
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                    putExtra("extra_pkgname", context.packageName)
                }
            )
            intents.add(
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    setPackage("com.miui.securitycenter")
                    putExtra("extra_pkgname", context.packageName)
                }
            )
            intents.add(
                Intent().apply {
                    setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.AppPermissionsEditorActivity"
                    )
                    putExtra("extra_pkgname", context.packageName)
                }
            )
        }
        if (isVivo()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity"
                    )
                    putExtra("packagename", context.packageName)
                    putExtra("packageName", context.packageName)
                }
            )
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.vivo.permissioncontroller",
                        "com.vivo.permissioncontroller.activity.SoftPermissionDetailActivity"
                    )
                    putExtra("packagename", context.packageName)
                    putExtra("packageName", context.packageName)
                }
            )
        }
        if (isOppo() || isRealme() || isOnePlus()) {
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.PermissionManagerActivity"
                    )
                }
            )
            intents.add(
                Intent().apply {
                    component = ComponentName(
                        "com.oplus.safecenter",
                        "com.oplus.safecenter.permission.PermissionManagerActivity"
                    )
                }
            )
        }
        if (isMeizu()) {
            intents.add(
                Intent("com.meizu.safe.security.SHOW_APPSEC").apply {
                    putExtra("packageName", context.packageName)
                }
            )
        }
        intents.add(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
        return launchFirstWorkingIntent(context, intents)
    }

    fun openAuthorizedDialer(context: Context): Boolean {
        val pm = context.packageManager
        val authorizedPackages = AuthorizedAppsStore.listAuthorized(context)
            .map { it.packageName }
            .distinct()
        if (authorizedPackages.isEmpty()) return false

        val defaultDialer = runCatching {
            context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        }.getOrNull()

        val candidates = buildList {
            if (defaultDialer != null && defaultDialer in authorizedPackages) {
                add(defaultDialer)
            }
            authorizedPackages.forEach { pkg ->
                if (pkg != defaultDialer) add(pkg)
            }
        }
        for (pkg in candidates) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: continue
            val opened = runCatching {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                context.startActivity(launchIntent)
                true
            }.getOrDefault(false)
            if (opened) return true
        }
        return false
    }

    private fun launchFirstWorkingIntent(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
                Log.v(TAG, "OEM intent unavailable: ${intent.component?.className ?: intent.action}")
            }
        }
        return false
    }
}
