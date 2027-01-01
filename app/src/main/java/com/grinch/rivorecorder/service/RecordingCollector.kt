/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import android.content.Context
import android.util.Log
import com.grinch.rivorecorder.audio.AudioStream
import com.grinch.rivorecorder.audio.OggSink
import com.grinch.rivorecorder.audio.OpusOggWriter
import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.daemon.DaemonClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class CollectOutcome(
    val savedLocation: String,
    val callerLabel: String,
    val fileName: String,
)

object RecordingCollector {

    private const val TAG = "RivoRecorderCollector"
    private const val RECENT_TTL_MS = 5 * 60_000L

    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<CollectOutcome?>>()
    private val recentlyCollected = Collections.synchronizedMap(
        mutableMapOf<String, Pair<Long, CollectOutcome?>>()
    )

    suspend fun collect(
        context: Context,
        recfile: String,
        incoming: Boolean? = null,
        knownPhone: String? = null,
        knownContact: String? = null,
        runRetentionCleanup: Boolean = true,
        minShortSecOverride: Int? = null,
        ownerKey: String? = null,
    ): CollectOutcome? {
        if (recfile.isBlank()) return null

        pruneRecent()
        synchronized(recentlyCollected) {
            val cached = recentlyCollected[recfile]
            if (cached != null) {
                Log.d(TAG, "Recording $recfile already collected recently")
                return cached.second
            }
        }

        val created = CompletableDeferred<CollectOutcome?>()
        val existing = inFlight.putIfAbsent(recfile, created)
        if (existing != null) {
            Log.d(TAG, "Awaiting in-flight collection for $recfile")
            return existing.await()
        }

        return try {
            val outcome = collectInternal(
                context = context.applicationContext,
                recfile = recfile,
                incoming = incoming,
                knownPhone = knownPhone,
                knownContact = knownContact,
                runRetentionCleanup = runRetentionCleanup,
                minShortSecOverride = minShortSecOverride,
                ownerKey = ownerKey,
            )
            if (outcome != null) {
                synchronized(recentlyCollected) {
                    recentlyCollected[recfile] = System.currentTimeMillis() to outcome
                }
            }
            created.complete(outcome)
            outcome
        } catch (e: CancellationException) {
            created.complete(null)
            throw e
        } catch (t: Throwable) {
            created.complete(null)
            Log.e(TAG, "Failed collecting $recfile", t)
            null
        } finally {
            inFlight.remove(recfile, created)
        }
    }

    suspend fun reconcilePending(context: Context): List<CollectOutcome> {
        val pending = DaemonClient.listPendingOrNull(context) ?: return emptyList()
        if (pending.isEmpty()) return emptyList()

        Log.i(TAG, "Reconciling ${pending.size} pending recording(s) from daemon")
        val outcomes = mutableListOf<CollectOutcome>()
        for (name in pending) {
            val outcome = collect(
                context = context,
                recfile = name,
                incoming = null,
                knownPhone = null,
                knownContact = null,
            )
            if (outcome != null) {
                outcomes.add(outcome)
            }
        }
        return outcomes
    }

    private suspend fun collectInternal(
        context: Context,
        recfile: String,
        incoming: Boolean?,
        knownPhone: String?,
        knownContact: String?,
        runRetentionCleanup: Boolean = true,
        minShortSecOverride: Int? = null,
        ownerKey: String? = null,
    ): CollectOutcome? {
        val resolvedIncoming = incoming ?: parseIncomingFromRecfile(recfile)
        val recTimestampMs = parseTimestampMs(recfile) ?: System.currentTimeMillis()

        val phone = knownPhone?.takeIf { it.isNotBlank() }
        val contact = knownContact?.takeIf { it.isNotBlank() }

        Log.i(TAG, "Fetching recording $recfile from daemon…")
        val fileName = RecorderSettings.buildOutputFileName(
            incoming = resolvedIncoming,
            phoneNumber = phone,
            contactName = contact,
            timestampMs = recTimestampMs,
        )

        val tempFile = File.createTempFile("rivo_mux_", ".ogg", context.cacheDir)
        try {
            var packetsWritten = 0L
            var durationSec = 0L
            var codecSupported = false

            DaemonClient.fetch(context, recfile).use { socket ->
                AudioStream(socket).use { stream ->
                    if (stream.codecId != "opus") {
                        Log.w(TAG, "Skipping $recfile: daemon answered codecId='${stream.codecId}'")
                        return null
                    }
                    codecSupported = true

                    FileOutputStream(tempFile).use { fos ->
                        val result = muxAudioStream(stream) { head -> OpusOggWriter(fos.fd, head) }
                        packetsWritten = result.packetsWritten
                        durationSec = result.durationSec
                    }
                }
            }

            if (!codecSupported || packetsWritten == 0L || tempFile.length() == 0L) {
                Log.w(
                    TAG,
                    "Fetched recording $recfile had no audio packets (packets=$packetsWritten, size=${tempFile.length()})"
                )
                DaemonClient.deleteRecording(context, recfile)
                return null
            }

            val minShortSec = minShortSecOverride ?: RecorderSettings.getAutoDeleteShortSec(context)
            if (minShortSec > 0 && durationSec < minShortSec.toLong()) {
                Log.i(TAG, "Dropping short call (${durationSec}s < ${minShortSec}s): $fileName")
                DaemonClient.deleteRecording(context, recfile)
                return null
            }

            val savedLocation = RecorderSettings.saveRecordingFile(context, tempFile, fileName)
            if (savedLocation == null) {
                Log.e(TAG, "Failed to save muxed recording $fileName to storage")
                return null
            }
            if (!ownerKey.isNullOrBlank()) {
                RecorderSettings.setStagedRecordingOwner(context, fileName, ownerKey)
            }

            Log.i(TAG, "Recording staged: $savedLocation (${tempFile.length()} bytes, ${durationSec}s)")
            DaemonClient.deleteRecording(context, recfile)
            runCatching {
                if (tempFile.isFile) {
                    RecorderSettings.copyToExternalSyncFolder(context, tempFile, fileName)
                }
            }
            if (runRetentionCleanup) {
                RecorderSettings.runRetentionCleanup(context)
            }

            val callerLabel = contact ?: phone ?: "Voice Call"
            return CollectOutcome(
                savedLocation = savedLocation,
                callerLabel = callerLabel,
                fileName = fileName,
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    internal data class MuxResult(val packetsWritten: Long, val durationSec: Long)

    internal fun muxAudioStream(
        stream: AudioStream,
        createSink: (opusHead: ByteArray) -> OggSink,
    ): MuxResult {
        var writer: OggSink? = null
        var packetsWritten = 0L
        var failed = false
        try {
            while (true) {
                val packet = stream.readPacket() ?: break
                if (packet.isConfig) {
                    writer?.let { prev -> runCatching { prev.finish() } }
                    writer = createSink(packet.data)
                } else {
                    checkNotNull(writer) { "Missing Opus configuration" }.write(packet.data, packet.pts)
                    packetsWritten++
                }
            }
            val finalized = writer?.finish() ?: true
            if (!finalized) throw java.io.IOException("Could not finalize Ogg recording")
            return MuxResult(
                packetsWritten = packetsWritten,
                durationSec = writer?.durationSeconds?.toLong() ?: 0L,
            )
        } catch (t: Throwable) {
            failed = true
            throw t
        } finally {
            if (failed) {
                runCatching { writer?.finish() }
            }
        }
    }

    internal fun parseTimestampMs(recfile: String): Long? {
        val afterPrefix = recfile.substringAfter("rec_", "")
        if (afterPrefix.isEmpty()) return null
        return afterPrefix.substringBefore('_').toLongOrNull()
    }

    internal fun parseIncomingFromRecfile(recfile: String): Boolean =
        recfile.contains("_in")

    private fun pruneRecent() {
        val now = System.currentTimeMillis()
        synchronized(recentlyCollected) {
            val it = recentlyCollected.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value.first > RECENT_TTL_MS) {
                    it.remove()
                }
            }
        }
    }
}
