/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.grinch.rivorecorder.client.CompanionEvent
import com.grinch.rivorecorder.client.ConnectionState
import com.grinch.rivorecorder.client.RecordCompanionClient
import kotlinx.coroutines.launch

class DemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DemoScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DemoScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { RecordCompanionClient(context) }

    val connectionState by client.connectionState.collectAsState()
    val recordingState by client.recordingState.collectAsState()
    var adbConnected by remember { mutableStateOf(false) }
    var recordings by remember { mutableStateOf<List<String>>(emptyList()) }
    val eventLog = remember { mutableStateListOf<String>() }

    fun log(entry: String) {
        eventLog.add(0, entry)
        if (eventLog.size > 30) eventLog.removeAt(eventLog.lastIndex)
    }

    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val parsed = RecordCompanionClient.parseAccessResult(res.resultCode, res.data)
        log("REQUEST_ACCESS granted=${parsed.granted}")
        if (parsed.granted) {
            client.bind()
        }
    }

    LaunchedEffect(client) {
        client.events.collect { event ->
            when (event) {
                is CompanionEvent.RecordingReady -> {
                    log("RecordingReady: ${event.fileName}")
                    recordings = client.listRecordingNames()
                }
                is CompanionEvent.Error -> {
                    log("Error(${event.error}): ${event.message.orEmpty()}")
                }
                CompanionEvent.StatusChanged -> {
                    log("StatusChanged broadcast")
                    adbConnected = client.isAdbConnected()
                    recordings = client.listRecordingNames()
                }
            }
        }
    }

    LaunchedEffect(connectionState) {
        if (connectionState == ConnectionState.CONNECTED) {
            adbConnected = client.isAdbConnected()
            recordings = client.listRecordingNames()
        }
    }

    DisposableEffect(client) {
        onDispose { client.close() }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Record Companion Demo") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                tonalElevation = 2.dp,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Installed: ${client.isInstalled()} (v${client.installedVersionCode()})")
                    Text("Connection: $connectionState")
                    Text("ADB Daemon: ${if (adbConnected) "Connected" else "Offline"}")
                    Text("State: ${recordingState.state} (${recordingState.durationMs} ms)")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { accessLauncher.launch(client.createRequestAccessIntent()) },
                    modifier = Modifier.weight(1f),
                ) { Text("Request Access") }
                OutlinedButton(
                    onClick = {
                        if (connectionState == ConnectionState.CONNECTED) client.unbind() else client.bind()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (connectionState == ConnectionState.CONNECTED) "Unbind" else "Bind")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        scope.launch {
                            val code = client.startRecording("+15550100", "Demo Caller", isIncoming = false)
                            log("startRecording -> $code")
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Start") }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val file = client.stopRecording()
                            log("stopRecording -> $file")
                            recordings = client.listRecordingNames()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Stop") }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            client.skipCurrentCall()
                            log("skipCurrentCall")
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Skip") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        runCatching { context.startActivity(client.createOpenRecorderIntent()) }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Open Companion") }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            adbConnected = client.isAdbConnected()
                            recordings = client.listRecordingNames()
                            log("Refreshed (${recordings.size} staged)")
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Refresh") }
            }

            Text("Staged recordings (${recordings.size})", style = MaterialTheme.typography.titleSmall)
            recordings.take(5).forEach { name ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(name, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        scope.launch {
                            client.deleteRecordingByName(name)
                            recordings = client.listRecordingNames()
                        }
                    }) { Text("Delete") }
                }
            }

            Text("Events", style = MaterialTheme.typography.titleSmall)
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(eventLog) { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
