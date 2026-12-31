/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.adb.AdbTransport
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.setup.PairingNotification
import com.grinch.rivorecorder.setup.Setup
import com.grinch.rivorecorder.setup.SetupStep
import com.grinch.rivorecorder.system.AutoStart
import com.grinch.rivorecorder.system.DeviceSkin
import com.grinch.rivorecorder.ui.theme.CompanionExpressiveGroup
import com.grinch.rivorecorder.ui.theme.CompanionFeedback
import com.grinch.rivorecorder.ui.theme.CompanionListItem
import com.grinch.rivorecorder.ui.theme.CompanionTopAppBar
import com.grinch.rivorecorder.ui.theme.CompanionTopBarIconButton
import com.grinch.rivorecorder.ui.theme.LocalCardRoundness
import com.grinch.rivorecorder.ui.theme.companionCornerDp
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(
    step: SetupStep,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onRequestNotifications: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val skin = remember { DeviceSkin.current() }
    val autoStartScreen by produceState<AutoStart.Screen?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) { AutoStart.screen(context) }
    }

    var isWorking by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var manualPort by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }

    // Listen for daemon start events from PairingService
    LaunchedEffect(Unit) {
        DaemonLauncher.changed.collect {
            onRefresh()
        }
    }

    // Periodically check if PairingService finished in the background while on NEEDS_PAIRING / NEEDS_CONNECTION
    LaunchedEffect(step, lifecycleOwner) {
        errorMessage = null
        if (step == SetupStep.NEEDS_PAIRING) {
            runCatching { PairingNotification.show(context) }
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2_000)
                    if (DaemonLauncher.isRunning(context)) {
                        onRefresh()
                        break
                    }
                }
            }
        } else if (step == SetupStep.FINISHING) {
            isWorking = true
            val res = withContext(Dispatchers.IO) { Setup.finish(context) }
            isWorking = false
            res.onSuccess {
                onRefresh()
            }.onFailure { err ->
                errorMessage = err.message ?: resources.getString(R.string.setup_daemon_start_failed)
            }
        }
    }

    Scaffold(
        topBar = {
            CompanionTopAppBar(
                title = stringResource(R.string.setup_title),
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back)
            ) {
                CompanionTopBarIconButton(
                    onClick = {
                        errorMessage = null
                        onRefresh()
                    },
                    icon = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.action_refresh)
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            when (step) {
                SetupStep.CHECKING -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(36.dp))
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_checking),
                                style = MaterialTheme.typography.titleMediumEmphasized
                            )
                        }
                    }
                }

                SetupStep.NEEDS_PERMISSIONS -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Outlined.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(stringResource(R.string.setup_notifications_title), style = MaterialTheme.typography.titleMediumEmphasized)
                                    Text(stringResource(R.string.setup_step_format, 1, 3), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_notifications_body),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 20.sp
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = onRequestNotifications,
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.setup_allow_notifications), style = MaterialTheme.typography.labelLargeEmphasized)
                            }
                        }
                    }
                }

                SetupStep.NEEDS_DEVELOPER_OPTIONS -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Outlined.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(stringResource(R.string.setup_dev_options_title), style = MaterialTheme.typography.titleMediumEmphasized)
                                    Text(stringResource(R.string.setup_step_format, 2, 3), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_dev_options_steps),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 22.sp
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = { Setup.openAboutPhone(context) },
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.setup_about_phone))
                                }
                                FilledTonalButton(
                                    onClick = {
                                        Setup.confirmDeveloperOptions(context)
                                        onRefresh()
                                    },
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                ) {
                                    Text(stringResource(R.string.setup_already_on))
                                }
                            }
                        }
                    }
                }

                SetupStep.NEEDS_PAIRING -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Outlined.WifiTethering, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(stringResource(R.string.setup_wireless_title), style = MaterialTheme.typography.titleMediumEmphasized)
                                    Text(stringResource(skin.developerOptionsHintRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_wireless_steps),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 22.sp
                            )

                            if (skin == DeviceSkin.XIAOMI || skin == DeviceSkin.OPLUS) {
                                val extraSwitch = stringResource(
                                    if (skin == DeviceSkin.XIAOMI) R.string.setup_switch_usb_security
                                    else R.string.setup_switch_permission_monitoring
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Surface(
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = stringResource(R.string.setup_also_enable, extraSwitch),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    PairingNotification.show(context)
                                    Setup.openWirelessDebugging(context)
                                },
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Launch, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.setup_open_dev_options), style = MaterialTheme.typography.labelLargeEmphasized)
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    PairingNotification.show(context)
                                    CompanionFeedback.show(context, resources.getString(R.string.setup_notification_sent))
                                },
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.setup_resend_notification))
                            }
                        }
                    }

                    // Split-screen / Manual Pairing fallback card
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                stringResource(R.string.setup_manual_pairing),
                                style = MaterialTheme.typography.titleSmallEmphasized
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.setup_manual_pairing_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedTextField(
                                    value = manualCode,
                                    onValueChange = { if (it.length <= 6) manualCode = it.filter(Char::isDigit) },
                                    label = { Text(stringResource(R.string.setup_code_label)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                )
                                OutlinedTextField(
                                    value = manualPort,
                                    onValueChange = { if (it.length <= 5) manualPort = it.filter(Char::isDigit) },
                                    label = { Text(stringResource(R.string.setup_port_label)) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                )
                            }
                            if (errorMessage != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = errorMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            FilledTonalButton(
                                onClick = {
                                    if (manualCode.length != 6) {
                                        CompanionFeedback.show(context, resources.getString(R.string.setup_enter_code))
                                        return@FilledTonalButton
                                    }
                                    isWorking = true
                                    errorMessage = null
                                    coroutineScope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val port = manualPort.toIntOrNull()
                                                    ?: AdbTransport.discoverPort(context, AdbMdns.SERVICE_TYPE_TLS_PAIRING, timeoutMs = 6_000)
                                                    ?: error(resources.getString(R.string.setup_port_not_found))
                                                AdbTransport.pair(context, AdbTransport.LOOPBACK, port, manualCode).getOrElse {
                                                    throw IllegalStateException(resources.getString(R.string.pairing_rejected), it)
                                                }
                                                Setup.markPaired(context)
                                                Setup.finish(context).getOrThrow()
                                            }
                                        }
                                        isWorking = false
                                        res.onSuccess {
                                            CompanionFeedback.show(context, resources.getString(R.string.setup_paired))
                                            onRefresh()
                                        }.onFailure { err ->
                                            errorMessage = err.message ?: resources.getString(R.string.setup_pairing_failed)
                                        }
                                    }
                                },
                                enabled = !isWorking && manualCode.length == 6,
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (isWorking) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.setup_pairing_progress))
                                } else {
                                    Text(stringResource(R.string.action_pair), style = MaterialTheme.typography.labelLargeEmphasized)
                                }
                            }
                        }
                    }
                }

                SetupStep.NEEDS_CONNECTION -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Outlined.Sync, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(stringResource(R.string.setup_reconnect_title), style = MaterialTheme.typography.titleMediumEmphasized)
                                    Text(stringResource(R.string.setup_already_paired), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_reconnect_body),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 20.sp
                            )
                            if (errorMessage != null) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = errorMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    isWorking = true
                                    errorMessage = null
                                    coroutineScope.launch {
                                        val res = withContext(Dispatchers.IO) { Setup.finish(context) }
                                        isWorking = false
                                        res.onSuccess {
                                            CompanionFeedback.show(context, resources.getString(R.string.setup_connected))
                                            onRefresh()
                                        }.onFailure { err ->
                                            errorMessage = err.message ?: resources.getString(R.string.setup_connect_failed)
                                        }
                                    }
                                },
                                enabled = !isWorking,
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (isWorking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.setup_connecting), style = MaterialTheme.typography.labelLargeEmphasized)
                                } else {
                                    Text(stringResource(R.string.setup_connect), style = MaterialTheme.typography.labelLargeEmphasized)
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { Setup.openWirelessDebugging(context) },
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.setup_dev_options_title))
                                }
                                TextButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            Setup.reset(context)
                                            onRefresh()
                                        }
                                    },
                                    shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                ) {
                                    Text(stringResource(R.string.setup_repair))
                                }
                            }
                        }
                    }
                }

                SetupStep.FINISHING -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (isWorking || errorMessage == null) {
                                CircularProgressIndicator(modifier = Modifier.size(40.dp))
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    stringResource(R.string.setup_starting),
                                    style = MaterialTheme.typography.titleMediumEmphasized
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    stringResource(R.string.setup_starting_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Icon(
                                    Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.setup_startup_failed),
                                    style = MaterialTheme.typography.titleMediumEmphasized
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    errorMessage!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            errorMessage = null
                                            isWorking = true
                                            coroutineScope.launch {
                                                val res = withContext(Dispatchers.IO) { Setup.finish(context) }
                                                isWorking = false
                                                res.onSuccess { onRefresh() }
                                                    .onFailure { errorMessage = it.message }
                                            }
                                        },
                                        shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                    ) {
                                        Text(stringResource(R.string.action_retry))
                                    }
                                    OutlinedButton(
                                        onClick = { Setup.openWirelessDebugging(context) },
                                        shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current))
                                    ) {
                                        Text(stringResource(R.string.settings_title))
                                    }
                                }
                            }
                        }
                    }
                }

                SetupStep.READY -> {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(28, LocalCardRoundness.current)),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    modifier = Modifier.size(44.dp),
                                    shape = RoundedCornerShape(companionCornerDp(16, LocalCardRoundness.current)),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column {
                                    Text(stringResource(R.string.setup_ready), style = MaterialTheme.typography.titleMediumEmphasized)
                                    Text(stringResource(R.string.setup_ready_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                stringResource(R.string.setup_ready_body),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 20.sp
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = onBack,
                                shape = RoundedCornerShape(companionCornerDp(20, LocalCardRoundness.current)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.action_done), style = MaterialTheme.typography.labelLargeEmphasized)
                            }
                        }
                    }
                }
            }

            val currentAutoStartScreen = autoStartScreen
            if (currentAutoStartScreen != null) {
                CompanionExpressiveGroup(
                    title = stringResource(R.string.setup_auto_start),
                    icon = Icons.Outlined.BatteryChargingFull
                ) {
                    item {
                        CompanionListItem(
                            headline = currentAutoStartScreen.label,
                            supporting = currentAutoStartScreen.instruction,
                            leadingIcon = Icons.Outlined.AppShortcut,
                            trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            onClick = { AutoStart.open(context) }
                        )
                    }
                }
            }

            CompanionExpressiveGroup(
                title = "IvoStudio",
                icon = Icons.Outlined.Language
            ) {
                item {
                    CompanionListItem(
                        headline = "IvoStudio",
                        supporting = "ivostudio.pages.dev",
                        leadingIcon = Icons.Outlined.Language,
                        trailingIcon = Icons.AutoMirrored.Outlined.Launch,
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
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
