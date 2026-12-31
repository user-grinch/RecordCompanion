/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.ui

import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.calls.OffBehavior
import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.daemon.DaemonClient
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.service.AuthorizedAppsStore
import com.grinch.rivorecorder.setup.Setup
import com.grinch.rivorecorder.system.OemCheckId
import com.grinch.rivorecorder.system.OemReadinessHelper
import com.grinch.rivorecorder.ui.components.RivoCreditsDialog
import com.grinch.rivorecorder.ui.theme.CompanionConfirmationDialog
import com.grinch.rivorecorder.ui.theme.CompanionDialog
import com.grinch.rivorecorder.ui.theme.CompanionExpressiveGroup
import com.grinch.rivorecorder.ui.theme.CompanionFeedback
import com.grinch.rivorecorder.ui.theme.CompanionListItem
import com.grinch.rivorecorder.ui.theme.CompanionSwitchListItem
import com.grinch.rivorecorder.ui.theme.CompanionTopAppBar
import com.grinch.rivorecorder.ui.theme.LocalCardRoundness
import com.grinch.rivorecorder.ui.theme.companionCornerDp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ActiveSettingsDialog {
    OFF_BEHAVIOR,
    DAEMON_LOG,
    CONFIRM_RESET,
    EXPORT_BITRATE,
    CREDITS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RivoSettingsScreen(
    onBack: () -> Unit,
    onOpenSetup: () -> Unit,
    onSettingsChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val coroutineScope = rememberCoroutineScope()

    var offBehavior by remember { mutableStateOf(RecorderSettings.getOffBehavior(context)) }
    var externalSyncUri by remember { mutableStateOf(RecorderSettings.getExternalSyncTreeUri(context)) }
    var exportBitrateKbps by remember { mutableIntStateOf(RecorderSettings.getExportBitrateKbps(context)) }
    var exportGainDb by remember { mutableIntStateOf(RecorderSettings.getExportGainDb(context)) }
    var exportTrimSilence by remember { mutableStateOf(RecorderSettings.isExportTrimSilence(context)) }

    val safFolderLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            RecorderSettings.setExternalSyncTreeUri(context, uri.toString())
            externalSyncUri = uri.toString()
        }
    }

    var activeDialog by remember { mutableStateOf<ActiveSettingsDialog?>(null) }
    var authorizedApps by remember { mutableStateOf(AuthorizedAppsStore.listAuthorized(context)) }
    var pendingRevokeApp by remember { mutableStateOf<AuthorizedAppsStore.AuthorizedApp?>(null) }
    var daemonLogText by remember { mutableStateOf("") }
    var isLoadingLog by remember { mutableStateOf(false) }
    var isDaemonActiveForLog by remember { mutableStateOf(false) }
    var isAdbConnectedForLog by remember { mutableStateOf(false) }
    var isBatteryOptIgnored by remember { mutableStateOf(true) }
    var isBgRestricted by remember { mutableStateOf(false) }
    var isAutostartGranted by remember { mutableStateOf(false) }

    fun loadServiceLog() {
        coroutineScope.launch {
            isLoadingLog = true
            val (running, adbOk, text) = withContext(Dispatchers.IO) {
                val log = DaemonLauncher.readLog(context).ifBlank { resources.getString(R.string.settings_log_empty) }
                val active = DaemonLauncher.isRunningConfirmed(context)
                val adb = com.grinch.rivorecorder.adb.AdbTransport.isConnected
                Triple(active, adb, log)
            }
            isDaemonActiveForLog = running
            isAdbConnectedForLog = adbOk
            daemonLogText = text
            isLoadingLog = false
        }
    }

    var oemStateJob by remember { mutableStateOf<Job?>(null) }
    var hasLoadedOemStates by remember { mutableStateOf(false) }
    fun refreshOemStatesNow() {
        oemStateJob?.cancel()
        oemStateJob = coroutineScope.launch {
            val (nextBattery, nextRestricted, nextAutostart) = withContext(Dispatchers.IO) {
                val battery = OemReadinessHelper.isIgnoringBatteryOptimizations(context)
                val restricted = OemReadinessHelper.isBackgroundRestricted(context)
                val autostart = if (OemReadinessHelper.isXiaomi()) {
                    OemReadinessHelper.isXiaomiAutostartGranted(context)
                } else {
                    OemReadinessHelper.isManuallyConfirmed(context, OemCheckId.OEM_AUTOSTART)
                }
                Triple(battery, restricted, autostart)
            }
            val changed = hasLoadedOemStates && (
                nextBattery != isBatteryOptIgnored ||
                    nextRestricted != isBgRestricted ||
                    nextAutostart != isAutostartGranted
                )
            hasLoadedOemStates = true
            isBatteryOptIgnored = nextBattery
            isBgRestricted = nextRestricted
            isAutostartGranted = nextAutostart
            if (changed) {
                OemReadinessHelper.notifyCompanionStatusChanged(context)
                onSettingsChanged()
            }
        }
    }

    var delayedCheckJob by remember { mutableStateOf<Job?>(null) }
    fun scheduleMultiPassOemRefresh() {
        refreshOemStatesNow()
        delayedCheckJob?.cancel()
        delayedCheckJob = coroutineScope.launch {
            delay(350L)
            refreshOemStatesNow()
            delay(650L)
            refreshOemStatesNow()
            delay(1_000L)
            refreshOemStatesNow()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                authorizedApps = AuthorizedAppsStore.listAuthorized(context)
                scheduleMultiPassOemRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            delayedCheckJob?.cancel()
            oemStateJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(view) {
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) {
                scheduleMultiPassOemRefresh()
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        }
    }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            refreshOemStatesNow()
            while (isActive) {
                delay(5_000L)
                refreshOemStatesNow()
            }
        }
    }

    val restartingMsg = stringResource(R.string.settings_toast_restarting)
    val restartedMsg = stringResource(R.string.settings_toast_restarted)
    val setupResetMsg = stringResource(R.string.settings_toast_setup_reset)
    val rivoMissingMsg = stringResource(R.string.settings_rivo_not_installed)

    Scaffold(
        topBar = {
            CompanionTopAppBar(
                title = stringResource(R.string.settings_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back)
            )
        },
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Recorder Group
            CompanionExpressiveGroup(
                title = stringResource(R.string.settings_group_recorder),
                icon = Icons.Outlined.Terminal
            ) {
                item(key = "when_off") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_when_off),
                        supporting = stringResource(offBehavior.titleRes),
                        leadingIcon = Icons.Outlined.PowerSettingsNew,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = { activeDialog = ActiveSettingsDialog.OFF_BEHAVIOR }
                    )
                }

                item(key = "wireless_setup") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_wireless_debugging),
                        supporting = stringResource(R.string.settings_wireless_debugging_sum),
                        leadingIcon = Icons.Outlined.WifiTethering,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = onOpenSetup
                    )
                }

                item(key = "restart_daemon") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_restart_service),
                        supporting = stringResource(R.string.settings_restart_service_sum),
                        leadingIcon = Icons.Outlined.Refresh,
                        onClick = {
                            coroutineScope.launch {
                                CompanionFeedback.show(context, restartingMsg)
                                val res = withContext(Dispatchers.IO) {
                                    DaemonLauncher.stop(context)
                                    Setup.finish(context)
                                }
                                res.onSuccess {
                                    CompanionFeedback.show(context, restartedMsg)
                                }.onFailure { err ->
                                    CompanionFeedback.show(context, resources.getString(R.string.settings_toast_restart_failed, err.message ?: ""), long = true)
                                }
                                onSettingsChanged()
                            }
                        }
                    )
                }

                item(key = "view_log") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_service_log),
                        supporting = stringResource(R.string.settings_service_log_sum),
                        leadingIcon = Icons.Outlined.Description,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            activeDialog = ActiveSettingsDialog.DAEMON_LOG
                            loadServiceLog()
                        }
                    )
                }

                item(key = "start_fresh") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_reset_setup),
                        supporting = stringResource(R.string.settings_reset_setup_sum),
                        leadingIcon = Icons.Outlined.Restore,
                        onClick = { activeDialog = ActiveSettingsDialog.CONFIRM_RESET }
                    )
                }
            }

            // 2. External Sync & Audio Export Quality (storage is always unlimited)
            CompanionExpressiveGroup(
                title = stringResource(R.string.settings_group_storage_audio),
                icon = Icons.Outlined.GraphicEq
            ) {
                item(key = "external_sync_folder") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_external_sync_folder),
                        supporting = if (externalSyncUri != null) {
                            stringResource(R.string.settings_external_sync_configured)
                        } else {
                            stringResource(R.string.settings_external_sync_none)
                        },
                        leadingIcon = Icons.Outlined.FolderOpen,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            if (externalSyncUri != null) {
                                RecorderSettings.setExternalSyncTreeUri(context, null)
                                externalSyncUri = null
                            } else {
                                safFolderLauncher.launch(null)
                            }
                        }
                    )
                }
                item(key = "export_bitrate") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_export_bitrate),
                        supporting = "$exportBitrateKbps kbps (AAC / M4A)",
                        leadingIcon = Icons.Outlined.HighQuality,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = { activeDialog = ActiveSettingsDialog.EXPORT_BITRATE }
                    )
                }
                item(key = "export_gain_slider") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(companionCornerDp(14, LocalCardRoundness.current)),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.VolumeUp,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_export_gain),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.settings_boost_export_sum),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (exportGainDb > 0) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                            ) {
                                Text(
                                    text = if (exportGainDb == 0) {
                                        stringResource(R.string.settings_export_gain_normal)
                                    } else {
                                        "+$exportGainDb dB"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (exportGainDb > 0) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                        Slider(
                            value = exportGainDb.toFloat(),
                            onValueChange = { raw ->
                                val next = kotlin.math.round(raw).toInt().coerceIn(0, 12)
                                if (next != exportGainDb) {
                                    exportGainDb = next
                                }
                            },
                            onValueChangeFinished = {
                                RecorderSettings.setExportGainDb(context, exportGainDb)
                            },
                            valueRange = 0f..12f,
                            steps = 11,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "0 dB",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "+6 dB",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "+12 dB",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                item(key = "export_trim_silence") {
                    CompanionSwitchListItem(
                        headline = stringResource(R.string.settings_export_trim_silence),
                        supporting = stringResource(R.string.settings_export_trim_silence_sum),
                        leadingIcon = Icons.Outlined.ContentCut,
                        checked = exportTrimSilence,
                        onCheckedChange = {
                            exportTrimSilence = it
                            RecorderSettings.setExportTrimSilence(context, it)
                        }
                    )
                }
            }

            // 3. OEM Background & Communication Group
            CompanionExpressiveGroup(
                title = stringResource(R.string.settings_group_background, OemReadinessHelper.manufacturerDisplayName()),
                icon = Icons.Outlined.Shield
            ) {
                item(key = "battery_optimization") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_battery),
                        supporting = when {
                            isBgRestricted -> stringResource(R.string.settings_battery_restricted)
                            isBatteryOptIgnored -> stringResource(R.string.settings_battery_unrestricted)
                            else -> stringResource(R.string.settings_battery_tap_fix)
                        },
                        leadingIcon = Icons.Outlined.BatteryChargingFull,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            if (isBgRestricted) {
                                OemReadinessHelper.openAppBatteryDetails(context)
                            } else {
                                OemReadinessHelper.requestIgnoreBatteryOptimizations(context)
                            }
                        }
                    )
                }

                if (OemReadinessHelper.requiresOemAutostart()) {
                    item(key = "oem_autostart") {
                        CompanionListItem(
                            headline = stringResource(R.string.settings_autostart),
                            supporting = if (OemReadinessHelper.isXiaomi()) {
                                if (isAutostartGranted) {
                                    stringResource(R.string.settings_autostart_allowed)
                                } else {
                                    stringResource(R.string.settings_autostart_off)
                                }
                            } else {
                                stringResource(R.string.settings_autostart_allow)
                            },
                            leadingIcon = Icons.Outlined.AppShortcut,
                            trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            onClick = { OemReadinessHelper.openOemAutostartSettings(context) }
                        )
                    }
                }

                if (OemReadinessHelper.requiresOemBatteryStep()) {
                    item(key = "oem_battery_saver") {
                        CompanionListItem(
                            headline = stringResource(R.string.settings_battery_saver),
                            supporting = stringResource(R.string.settings_battery_saver_sum),
                            leadingIcon = Icons.Outlined.Bolt,
                            trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            onClick = { OemReadinessHelper.openOemBatterySaverSettings(context) }
                        )
                    }
                }

                item(key = "open_rivo") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_open_rivo),
                        supporting = stringResource(R.string.settings_open_rivo_sum),
                        leadingIcon = Icons.Outlined.Phone,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            if (!OemReadinessHelper.openAuthorizedDialer(context)) {
                                CompanionFeedback.show(context, rivoMissingMsg)
                            }
                        }
                    )
                }
            }

            CompanionExpressiveGroup(
                title = stringResource(R.string.settings_group_authorized_apps),
                icon = Icons.Outlined.Security
            ) {
                if (authorizedApps.isEmpty()) {
                    item(key = "no_authorized_apps") {
                        CompanionListItem(
                            headline = stringResource(R.string.settings_no_authorized_apps),
                            supporting = stringResource(R.string.settings_no_authorized_apps_sum),
                            leadingIcon = Icons.Outlined.VerifiedUser
                        )
                    }
                } else {
                    authorizedApps.forEach { entry ->
                        item(key = "auth_${entry.packageName}_${entry.certSha256}") {
                            val shortSha = entry.certSha256.take(12) + "…"
                            CompanionListItem(
                                headline = entry.label,
                                supporting = stringResource(
                                    R.string.settings_authorized_app_sum,
                                    entry.packageName,
                                    shortSha
                                ),
                                leadingIcon = Icons.Outlined.VerifiedUser,
                                trailingIcon = Icons.Outlined.Delete,
                                onClick = { pendingRevokeApp = entry }
                            )
                        }
                    }
                }
            }

            // 4. About Group
            CompanionExpressiveGroup(
                title = stringResource(R.string.settings_group_about),
                icon = Icons.Outlined.Info
            ) {
                item(key = "ivostudio_website") {
                    CompanionListItem(
                        headline = "IvoStudio",
                        supporting = "ivostudio.pages.dev",
                        leadingIcon = Icons.Outlined.Language,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://ivostudio.pages.dev")
                                    )
                                )
                            }
                        }
                    )
                }

                item(key = "discord_server") {
                    CompanionListItem(
                        headline = stringResource(R.string.about_discord),
                        supporting = stringResource(R.string.about_discord_sum),
                        leadingIcon = Icons.AutoMirrored.Filled.Chat,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        android.net.Uri.parse("https://discord.gg/h9n8a2rFwF")
                                    )
                                )
                            }
                        }
                    )
                }

                item(key = "open_source_credits") {
                    CompanionListItem(
                        headline = stringResource(R.string.settings_credits),
                        supporting = stringResource(R.string.settings_credits_sum),
                        leadingIcon = Icons.Outlined.Code,
                        trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        onClick = { activeDialog = ActiveSettingsDialog.CREDITS }
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))
        }
    }

    when (activeDialog) {
        ActiveSettingsDialog.OFF_BEHAVIOR -> {
            CompanionDialog(
                onDismissRequest = { activeDialog = null },
                title = stringResource(R.string.settings_when_off),
                dismissLabel = stringResource(R.string.action_close)
            ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OffBehavior.entries.forEach { behavior ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .selectable(
                                        selected = offBehavior == behavior,
                                        role = Role.RadioButton,
                                        onClick = {
                                            offBehavior = behavior
                                            RecorderSettings.setOffBehavior(context, behavior)
                                            coroutineScope.launch {
                                                DaemonClient.syncMode(context)
                                            }
                                            activeDialog = null
                                        }
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = offBehavior == behavior, onClick = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        stringResource(behavior.titleRes),
                                        style = MaterialTheme.typography.bodyLargeEmphasized
                                    )
                                    Text(
                                        stringResource(behavior.subtitleRes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
            }
        }

        ActiveSettingsDialog.DAEMON_LOG -> {
            val logClipLabel = stringResource(R.string.settings_service_log)
            val logCopiedMsg = stringResource(R.string.log_copied)
            val logClearedMsg = stringResource(R.string.log_cleared)
            val logClearNeedsAdbMsg = stringResource(R.string.log_clear_needs_adb)
            CompanionDialog(
                onDismissRequest = { activeDialog = null },
                title = stringResource(R.string.settings_service_log),
                dismissLabel = stringResource(R.string.action_close)
            ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        IconButton(
                            onClick = { loadServiceLog() },
                            enabled = !isLoadingLog
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = stringResource(R.string.log_refresh_cd)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Clean live status pills
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (isDaemonActiveForLog) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                }
                            ) {
                                Text(
                                    text = stringResource(if (isDaemonActiveForLog) R.string.log_daemon_active else R.string.log_daemon_offline),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isDaemonActiveForLog) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (isAdbConnectedForLog) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                            ) {
                                Text(
                                    text = stringResource(if (isAdbConnectedForLog) R.string.log_adb_connected else R.string.log_adb_standby),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isAdbConnectedForLog) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 340.dp)
                        ) {
                            if (isLoadingLog) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(140.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                }
                            } else {
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(rememberScrollState())
                                            .padding(12.dp)
                                    ) {
                                        Text(
                                            text = daemonLogText,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText(logClipLabel, daemonLogText))
                                    CompanionFeedback.show(context, logCopiedMsg)
                                },
                                enabled = !isLoadingLog && daemonLogText.isNotBlank(),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.action_copy))
                            }
                            OutlinedButton(
                                onClick = {
                                    coroutineScope.launch {
                                        val cleared = withContext(Dispatchers.IO) {
                                            DaemonLauncher.clearLog(context)
                                        }
                                        if (cleared) {
                                            daemonLogText = logClearedMsg
                                            CompanionFeedback.show(context, logClearedMsg)
                                        } else {
                                            CompanionFeedback.show(context, logClearNeedsAdbMsg)
                                        }
                                    }
                                },
                                enabled = !isLoadingLog && isAdbConnectedForLog,
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }
            }
        }

        ActiveSettingsDialog.CONFIRM_RESET -> {
            CompanionConfirmationDialog(
                onDismissRequest = { activeDialog = null },
                onConfirm = {
                    activeDialog = null
                    coroutineScope.launch {
                        Setup.reset(context)
                        CompanionFeedback.show(context, setupResetMsg)
                        onSettingsChanged()
                        onBack()
                    }
                },
                title = stringResource(R.string.settings_reset_confirm_title),
                message = stringResource(R.string.settings_reset_confirm_body),
                confirmLabel = stringResource(R.string.action_reset),
                dismissLabel = stringResource(R.string.action_cancel),
                isDestructive = true
            )
        }

        ActiveSettingsDialog.EXPORT_BITRATE -> {
            val options = listOf(64, 96, 128, 192)
            CompanionDialog(
                onDismissRequest = { activeDialog = null },
                title = stringResource(R.string.settings_export_bitrate),
                dismissLabel = stringResource(R.string.action_close)
            ) {
                Column {
                    options.forEach { kbps ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = exportBitrateKbps == kbps,
                                    role = Role.RadioButton,
                                    onClick = {
                                        exportBitrateKbps = kbps
                                        RecorderSettings.setExportBitrateKbps(context, kbps)
                                        activeDialog = null
                                    }
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = exportBitrateKbps == kbps, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.export_bitrate_kbps, kbps))
                        }
                    }
                }
            }
        }

        ActiveSettingsDialog.CREDITS -> {
            RivoCreditsDialog(onDismiss = { activeDialog = null })
        }

        null -> Unit
    }

    pendingRevokeApp?.let { target ->
        CompanionConfirmationDialog(
            onDismissRequest = { pendingRevokeApp = null },
            onConfirm = {
                AuthorizedAppsStore.revoke(context, target.packageName, target.certSha256)
                authorizedApps = AuthorizedAppsStore.listAuthorized(context)
                CompanionFeedback.show(context, resources.getString(R.string.settings_revoked_toast, target.label))
                pendingRevokeApp = null
            },
            title = stringResource(R.string.settings_revoke_app_title),
            message = stringResource(R.string.settings_revoke_app_body, target.label, target.packageName),
            confirmLabel = stringResource(R.string.settings_revoke_app_action),
            dismissLabel = stringResource(R.string.action_cancel),
            isDestructive = true
        )
    }
}
