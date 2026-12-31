/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.grinch.rivorecorder.audio.AudioExportHelper
import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.calls.RecordingItem
import com.grinch.rivorecorder.daemon.DaemonLauncher
import com.grinch.rivorecorder.setup.Setup
import com.grinch.rivorecorder.setup.SetupStep
import com.grinch.rivorecorder.system.OemCheckId
import com.grinch.rivorecorder.system.OemCheckItem
import com.grinch.rivorecorder.system.OemReadinessHelper
import com.grinch.rivorecorder.ui.RivoSettingsScreen
import com.grinch.rivorecorder.ui.SetupScreen
import com.grinch.rivorecorder.ui.components.RivoHeroStatusCard
import com.grinch.rivorecorder.ui.components.RivoOemChecklistRow
import com.grinch.rivorecorder.ui.theme.CompanionExpressiveGroup
import com.grinch.rivorecorder.ui.theme.CompanionFeedback
import com.grinch.rivorecorder.ui.theme.CompanionFeedbackHost
import com.grinch.rivorecorder.ui.theme.CompanionTopAppBar
import com.grinch.rivorecorder.ui.theme.CompanionTopBarIconButton
import com.grinch.rivorecorder.ui.theme.RivoRecorderTheme
import com.grinch.rivorecorder.ui.theme.companionSquircleIconButtonShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private var windowFocusEpoch by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            RivoRecorderTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Box(Modifier.fillMaxSize()) {
                        RivoRecorderHostApp(windowFocusEpoch = windowFocusEpoch)
                        CompanionFeedbackHost(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .imePadding()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            windowFocusEpoch++
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RivoRecorderHostApp(windowFocusEpoch: Int = 0) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var showSetupScreen by remember { mutableStateOf(false) }
    var showSettingsScreen by remember { mutableStateOf(false) }
    var currentStep by remember { mutableStateOf(SetupStep.CHECKING) }
    var isDaemonRunning by remember { mutableStateOf(false) }
    var oemChecklist by remember { mutableStateOf<List<OemCheckItem>>(emptyList()) }
    var isBackgroundReady by remember { mutableStateOf(true) }
    var recordings by remember { mutableStateOf<List<RecordingItem>>(emptyList()) }
    var exportingId by remember { mutableStateOf<String?>(null) }
    var protectedNames by remember { mutableStateOf(RecorderSettings.getProtectedRecordings(context)) }

    val refreshRotation = remember { Animatable(0f) }

    var oemCheckJob by remember { mutableStateOf<Job?>(null) }
    fun refreshOemChecklistNow() {
        oemCheckJob?.cancel()
        oemCheckJob = coroutineScope.launch {
            val nextChecklist = withContext(Dispatchers.IO) {
                OemReadinessHelper.buildChecklist(context)
            }
            val nextBgReady = OemReadinessHelper.isBackgroundReady(nextChecklist)
            val changed = nextChecklist != oemChecklist || nextBgReady != isBackgroundReady
            oemChecklist = nextChecklist
            isBackgroundReady = nextBgReady
            if (changed) {
                OemReadinessHelper.notifyCompanionStatusChanged(context)
            }
        }
    }

    var statusCheckJob by remember { mutableStateOf<Job?>(null) }
    fun refreshReadinessAndStatus() {
        // 1. Update OEM/Battery checklist immediately on calling frame — never block behind ADB
        refreshOemChecklistNow()

        // 2. Check daemon & ADB setup asynchronously without stalling OEM readiness
        statusCheckJob?.cancel()
        statusCheckJob = coroutineScope.launch {
            val running = DaemonLauncher.isRunningConfirmed(context)
            val step = Setup.currentStep(context)
            val listed = withContext(Dispatchers.IO) {
                runCatching { RecorderSettings.loadAllRecordings(context).take(8) }.getOrDefault(emptyList())
            }
            val prevStep = currentStep
            val prevRunning = isDaemonRunning
            isDaemonRunning = running
            currentStep = step
            recordings = listed
            if (prevStep != step || prevRunning != running) {
                OemReadinessHelper.notifyCompanionStatusChanged(context)
            }
        }
    }

    var delayedOemJob by remember { mutableStateOf<Job?>(null) }
    var lastMultiPassTriggerMs by remember { mutableLongStateOf(0L) }
    fun scheduleMultiPassRefresh(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastMultiPassTriggerMs < 300L) return
        lastMultiPassTriggerMs = now
        refreshReadinessAndStatus()
        delayedOemJob?.cancel()
        delayedOemJob = coroutineScope.launch {
            // OEM settings (MIUI SecurityCenter, PowerKeeper, Android Doze) commit asynchronously after return
            delay(350L)
            refreshOemChecklistNow()
            delay(650L)
            refreshOemChecklistNow()
            delay(1_000L)
            refreshOemChecklistNow()
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        scheduleMultiPassRefresh(force = true)
    }

    // Prompt notification permission right away on Android 13+ if missing when opening Rivo Recorder
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !OemReadinessHelper.hasNotificationsEnabled(context)
        ) {
            runCatching {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        scheduleMultiPassRefresh()
    }

    LaunchedEffect(windowFocusEpoch) {
        if (windowFocusEpoch > 0) {
            scheduleMultiPassRefresh(force = true)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scheduleMultiPassRefresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            delayedOemJob?.cancel()
            statusCheckJob?.cancel()
            oemCheckJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Periodic foreground OEM checklist poll so changes made via split-screen or system overlays appear live
    LaunchedEffect(lifecycleOwner, showSetupScreen, showSettingsScreen) {
        if (showSetupScreen || showSettingsScreen) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                delay(5_000L)
                refreshOemChecklistNow()
            }
        }
    }

    fun triggerRefresh() {
        coroutineScope.launch {
            launch {
                refreshRotation.animateTo(
                    targetValue = refreshRotation.value + 360f,
                    animationSpec = tween(durationMillis = 600)
                )
            }
            scheduleMultiPassRefresh(force = true)
        }
    }

    if (showSetupScreen) {
        BackHandler { showSetupScreen = false }
        SetupScreen(
            step = currentStep,
            onRefresh = { refreshReadinessAndStatus() },
            onBack = { showSetupScreen = false },
            onRequestNotifications = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    OemReadinessHelper.openNotificationSettings(context)
                }
            }
        )
        return
    }

    if (showSettingsScreen) {
        BackHandler { showSettingsScreen = false }
        RivoSettingsScreen(
            onBack = { showSettingsScreen = false },
            onOpenSetup = {
                showSettingsScreen = false
                showSetupScreen = true
            },
            onSettingsChanged = { scheduleMultiPassRefresh() }
        )
        return
    }

    Scaffold(
        topBar = {
            CompanionTopAppBar(
                title = stringResource(R.string.app_name),
                onBack = null
            ) {
                FilledTonalIconButton(
                    onClick = { triggerRefresh() },
                    shapes = companionSquircleIconButtonShapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        modifier = Modifier
                            .size(20.dp)
                            .graphicsLayer { rotationZ = refreshRotation.value }
                    )
                }
                CompanionTopBarIconButton(
                    onClick = { showSettingsScreen = true },
                    icon = Icons.Outlined.Settings,
                    contentDescription = stringResource(R.string.settings_title)
                )
            }
        },
        containerColor = MaterialTheme.colorScheme.surface
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "hero_card", contentType = "hero_card") {
                RivoHeroStatusCard(
                    step = currentStep,
                    isDaemonRunning = isDaemonRunning,
                    isBackgroundReady = isBackgroundReady,
                    onStartSetup = { showSetupScreen = true },
                    onRestartDaemon = {
                        coroutineScope.launch {
                            CompanionFeedback.show(context, resources.getString(R.string.settings_toast_restarting))
                            val res = withContext(Dispatchers.IO) {
                                DaemonLauncher.stop(context)
                                Setup.finish(context)
                            }
                            res.onSuccess {
                                CompanionFeedback.show(context, resources.getString(R.string.settings_toast_restarted))
                            }.onFailure {
                                CompanionFeedback.show(context, resources.getString(R.string.settings_toast_restart_failed, it.message ?: ""), long = true)
                            }
                            refreshReadinessAndStatus()
                        }
                    },
                    onOpenRivo = {
                        if (!OemReadinessHelper.openAuthorizedDialer(context)) {
                            CompanionFeedback.show(context, resources.getString(R.string.settings_rivo_not_installed))
                        }
                    }
                )
            }

            item(key = "oem_readiness_group", contentType = "oem_readiness_group") {
                CompanionExpressiveGroup(
                    title = stringResource(R.string.settings_group_background, OemReadinessHelper.manufacturerDisplayName()),
                    icon = Icons.Outlined.Shield
                ) {
                    oemChecklist.forEach { checkItem ->
                        item(key = checkItem.id.name) {
                            RivoOemChecklistRow(
                                item = checkItem,
                                onActionClick = {
                                    when (checkItem.id) {
                                        OemCheckId.NOTIFICATIONS -> {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                !OemReadinessHelper.hasNotificationsEnabled(context)
                                            ) {
                                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                OemReadinessHelper.openNotificationSettings(context)
                                            }
                                        }

                                        else -> {
                                            if (!OemReadinessHelper.openAction(context, checkItem.id)) {
                                                CompanionFeedback.show(context, resources.getString(R.string.settings_open_failed))
                                            }
                                        }
                                    }
                                },
                                onToggleManualConfirm = if (checkItem.canConfirmManually) {
                                    { confirmed ->
                                        OemReadinessHelper.setManuallyConfirmed(context, checkItem.id, confirmed)
                                        scheduleMultiPassRefresh()
                                    }
                                } else null
                            )
                        }
                    }
                }
            }

            if (recordings.isNotEmpty()) {
                item(key = "recordings_export_group", contentType = "recordings_export_group") {
                    CompanionExpressiveGroup(
                        title = stringResource(R.string.recordings_title),
                        icon = Icons.Outlined.GraphicEq
                    ) {
                        recordings.forEach { rec ->
                            item(key = "rec_${rec.id}") {
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            text = rec.nameWithoutExtension,
                                            maxLines = 1
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            text = "${(rec.sizeBytes / 1024L).coerceAtLeast(1L)} KB",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    },
                                    trailingContent = {
                                        val isBusy = exportingId == rec.id
                                        if (isBusy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(20.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            val isProtected = rec.name in protectedNames
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                IconButton(
                                                    onClick = {
                                                        RecorderSettings.toggleProtectedRecording(context, rec.name)
                                                        protectedNames = RecorderSettings.getProtectedRecordings(context)
                                                    },
                                                    modifier = Modifier.size(34.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (isProtected) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                                                        contentDescription = stringResource(R.string.recording_protect_cd),
                                                        tint = if (isProtected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                FilledTonalButton(
                                                    onClick = {
                                                        coroutineScope.launch {
                                                            exportingId = rec.id
                                                            val exported = try {
                                                                withContext(Dispatchers.IO) {
                                                                    exportRecordingFile(context, rec, asM4a = true)
                                                                }
                                                            } finally {
                                                                exportingId = null
                                                            }
                                                            if (exported != null) {
                                                                if (!shareExportedFile(context, exported, "audio/mp4")) {
                                                                    CompanionFeedback.show(context, resources.getString(R.string.export_failed))
                                                                }
                                                            } else {
                                                                CompanionFeedback.show(context, resources.getString(R.string.export_failed))
                                                            }
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(stringResource(R.string.export_m4a))
                                                }
                                                OutlinedButton(
                                                    onClick = {
                                                        coroutineScope.launch {
                                                            exportingId = rec.id
                                                            val exported = try {
                                                                withContext(Dispatchers.IO) {
                                                                    exportRecordingFile(context, rec, asM4a = false)
                                                                }
                                                            } finally {
                                                                exportingId = null
                                                            }
                                                            if (exported != null) {
                                                                if (!shareExportedFile(context, exported, "audio/wav")) {
                                                                    CompanionFeedback.show(context, resources.getString(R.string.export_failed))
                                                                }
                                                            } else {
                                                                CompanionFeedback.show(context, resources.getString(R.string.export_failed))
                                                            }
                                                        }
                                                    },
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(stringResource(R.string.export_wav))
                                                }
                                            }
                                        }
                                    },
                                    colors = ListItemDefaults.colors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun exportRecordingFile(
    context: android.content.Context,
    item: RecordingItem,
    asM4a: Boolean
): File? {
    val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
    val staleCutoff = System.currentTimeMillis() - 60 * 60_000L
    exportDir.listFiles()?.forEach { old ->
        if (old.isFile && old.lastModified() < staleCutoff) {
            runCatching { old.delete() }
        }
    }
    var tempSourceFile: File? = null
    return try {
        val sourceFile = item.file ?: item.uri?.let { uri ->
            val tmp = File.createTempFile("src_", ".tmp", exportDir)
            tempSourceFile = tmp
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            tmp.takeIf { it.isFile && it.length() > 0L }
        } ?: return null

        val ext = if (asM4a) "m4a" else "wav"
        val target = File(exportDir, "${item.nameWithoutExtension}.$ext")
        val bitrateBps = RecorderSettings.getExportBitrateKbps(context) * 1000
        val gainDb = RecorderSettings.getExportGainDb(context).toFloat()
        val trimSilence = RecorderSettings.isExportTrimSilence(context)

        val ok = if (asM4a) {
            AudioExportHelper.transcodeToM4a(
                sourceFile = sourceFile,
                targetM4a = target,
                bitRate = bitrateBps,
                gainDb = gainDb,
                trimSilence = trimSilence,
                downmixToMono = false,
            )
        } else {
            val rawOk = AudioExportHelper.transcodeToWav(sourceFile, target)
            if (rawOk && (gainDb > 0f || trimSilence)) {
                AudioExportHelper.processWavFile(
                    sourceWav = target,
                    targetWav = target,
                    gainDb = gainDb,
                    trimSilence = trimSilence,
                    downmixToMono = false,
                )
            } else {
                rawOk
            }
        }
        target.takeIf { ok && it.isFile && it.length() > 0L }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { tempSourceFile?.delete() }
    }
}

private fun shareExportedFile(context: android.content.Context, file: File, mimeType: String): Boolean {
    return runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(shareIntent, context.getString(R.string.export_share_title))
        )
    }.isSuccess
}
