/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.calls

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.grinch.rivorecorder.R
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class RecordingItem(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val file: File? = null,
    val uri: Uri? = null,
    val cachedDurationMs: Long = 0L,
) {
    val nameWithoutExtension: String
        get() = name.substringBeforeLast('.', name)
}

data class ClientRecorderConfig(
    val autoRecordEnabled: Boolean,
    val exactCallTracking: Boolean,
    val afterCallNotification: Boolean,
    val autoDeleteShortSec: Int,
    val autoDeleteDays: Int,
)

enum class OffBehavior(@param:StringRes val titleRes: Int, @param:StringRes val subtitleRes: Int) {
    KEEP_DEBUGGING(
        titleRes = R.string.off_keep_debugging_title,
        subtitleRes = R.string.off_keep_debugging_sum
    ),
    TURN_OFF_DEBUGGING(
        titleRes = R.string.off_turn_off_debugging_title,
        subtitleRes = R.string.off_turn_off_debugging_sum
    )
}

object RecorderSettings {

    private const val TAG = "RivoRecorder"
    private const val PREFS_NAME = "rivo_recorder_prefs"
    private const val MEDIA_STORE_FOLDER = "RivoRecordings"

    private const val KEY_RECORDER_ENABLED = "recorder_master_enabled"
    private const val KEY_AUTO_RECORD = "auto_record_enabled"
    private const val KEY_EXACT_TRACKING = "exact_call_tracking"
    private const val KEY_AUTO_DELETE_DAYS = "auto_delete_after_days"
    private const val KEY_AUTO_DELETE_SHORT_SEC = "auto_delete_shorter_than_sec"
    private const val KEY_AFTER_CALL_NOTICE = "after_call_notification"
    private const val KEY_OFF_BEHAVIOR = "off_behavior"
    private const val KEY_VOIP_APPS = "voip_apps_csv"
    private const val KEY_ANSWER_ENABLED = "answering_machine_enabled"
    private const val KEY_ANSWER_MAX_SEC = "answering_machine_max_sec"
    private const val KEY_ANSWER_ROUTE = "answering_machine_route"
    private const val KEY_PROTECTED_RECORDINGS = "protected_recording_names"
    private const val KEY_MAX_STORAGE_MB = "max_storage_quota_mb"
    private const val KEY_EXTERNAL_SYNC_TREE = "external_sync_tree_uri"
    private const val KEY_EXPORT_BITRATE_KBPS = "export_bitrate_kbps"
    private const val KEY_EXPORT_GAIN_DB = "export_gain_db"
    private const val KEY_EXPORT_TRIM_SILENCE = "export_trim_silence"
    private const val KEY_EXPORT_MONO_MIX = "export_mono_mix"
    private const val KEY_CLIENT_CONFIGS_JSON = "client_recorder_configs_json"
    private const val KEY_STAGED_FILE_OWNERS_JSON = "staged_file_owners_json"

    private val isolationLock = Any()

    data class VoipAppOption(val packageName: String, val displayName: String)

    val KNOWN_VOIP_APPS: List<VoipAppOption> = listOf(
        VoipAppOption("com.whatsapp", "WhatsApp"),
        VoipAppOption("com.whatsapp.w4b", "WhatsApp Business"),
        VoipAppOption("org.telegram.messenger", "Telegram"),
        VoipAppOption("org.thoughtcrime.securesms", "Signal"),
        VoipAppOption("com.viber.voip", "Viber"),
        VoipAppOption("com.facebook.orca", "Messenger"),
        VoipAppOption("com.discord", "Discord"),
        VoipAppOption("com.google.android.apps.tachyon", "Google Meet"),
    )

    // Jan 1, 2020 00:00:00 UTC - minimum plausible timestamp to guard against epoch/corrupted file mtimes
    private const val MIN_VALID_TIMESTAMP_MS = 1577836800000L
    private val LEGACY_FILE_TIMESTAMP_REGEX = Regex("""^Call_(\d{8}_\d{6})""")
    private val STANDARD_FILE_TIMESTAMP_REGEX = Regex("""(\d{4}-\d{2}-\d{2}\s+\d{2}-\d{2}-\d{2})\.[^.]+$""")
    private val ILLEGAL_FILENAME_CHARS_REGEX = Regex("""[/\\:*?"<>|]""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val AUDIO_EXTENSIONS = setOf("ogg", "m4a", "wav", "aac", "opus")
    private val OUTPUT_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.US)
    private val LEGACY_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isRecorderEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RECORDER_ENABLED, true)

    fun setRecorderEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_RECORDER_ENABLED, enabled) }
    }

    fun isAutoRecordEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_RECORD, true)

    fun setAutoRecordEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AUTO_RECORD, enabled) }
    }

    fun isExactCallTracking(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXACT_TRACKING, true)

    fun setExactCallTracking(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_EXACT_TRACKING, enabled) }
    }

    fun getAutoDeleteDays(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_DELETE_DAYS, 0)

    fun setAutoDeleteDays(context: Context, days: Int) {
        prefs(context).edit { putInt(KEY_AUTO_DELETE_DAYS, days) }
    }

    fun getAutoDeleteShortSec(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_DELETE_SHORT_SEC, 0)

    fun setAutoDeleteShortSec(context: Context, seconds: Int) {
        prefs(context).edit { putInt(KEY_AUTO_DELETE_SHORT_SEC, seconds) }
    }

    fun isAfterCallNotification(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AFTER_CALL_NOTICE, false)

    fun setAfterCallNotification(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_AFTER_CALL_NOTICE, enabled) }
    }

    fun getOffBehavior(context: Context): OffBehavior {
        val raw = prefs(context).getString(KEY_OFF_BEHAVIOR, OffBehavior.KEEP_DEBUGGING.name)
        return runCatching { OffBehavior.valueOf(raw ?: OffBehavior.KEEP_DEBUGGING.name) }
            .getOrDefault(OffBehavior.KEEP_DEBUGGING)
    }

    fun setOffBehavior(context: Context, behavior: OffBehavior) {
        prefs(context).edit { putString(KEY_OFF_BEHAVIOR, behavior.name) }
    }

    fun getVoipApps(context: Context): Set<String> {
        val raw = prefs(context).getString(KEY_VOIP_APPS, "").orEmpty()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
    }

    fun setVoipApps(context: Context, packages: Collection<String>) {
        val csv = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
        prefs(context).edit { putString(KEY_VOIP_APPS, csv) }
    }

    fun isAnsweringMachineEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANSWER_ENABLED, false)

    fun getAnsweringMaxSeconds(context: Context): Int =
        prefs(context).getInt(KEY_ANSWER_MAX_SEC, 60)

    fun getAnsweringRoute(context: Context): String =
        prefs(context).getString(KEY_ANSWER_ROUTE, "music").orEmpty().ifBlank { "music" }

    fun setAnsweringMachineConfig(context: Context, enabled: Boolean, maxSeconds: Int, route: String) {
        val clampedSec = if (maxSeconds <= 0) 0 else maxSeconds.coerceIn(10, 600)
        val safeRoute = if (route == "screening") "screening" else "music"
        prefs(context).edit {
            putBoolean(KEY_ANSWER_ENABLED, enabled)
            putInt(KEY_ANSWER_MAX_SEC, clampedSec)
            putString(KEY_ANSWER_ROUTE, safeRoute)
        }
    }

    fun getProtectedRecordings(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_PROTECTED_RECORDINGS, emptySet())?.toSet() ?: emptySet()

    fun isProtectedRecording(context: Context, fileName: String): Boolean =
        fileName in getProtectedRecordings(context)

    fun toggleProtectedRecording(context: Context, fileName: String): Boolean {
        val current = getProtectedRecordings(context).toMutableSet()
        val nowProtected = if (fileName in current) {
            current.remove(fileName)
            false
        } else {
            current.add(fileName)
            true
        }
        prefs(context).edit { putStringSet(KEY_PROTECTED_RECORDINGS, current) }
        return nowProtected
    }

    fun getMaxStorageMb(context: Context): Int = prefs(context).getInt(KEY_MAX_STORAGE_MB, 0).coerceAtLeast(0)
    fun setMaxStorageMb(context: Context, mb: Int) = prefs(context).edit { putInt(KEY_MAX_STORAGE_MB, mb.coerceAtLeast(0)) }

    fun getExternalSyncTreeUri(context: Context): String? =
        prefs(context).getString(KEY_EXTERNAL_SYNC_TREE, null)?.takeIf { it.isNotBlank() }

    fun setExternalSyncTreeUri(context: Context, uriString: String?) {
        prefs(context).edit {
            if (uriString.isNullOrBlank()) remove(KEY_EXTERNAL_SYNC_TREE)
            else putString(KEY_EXTERNAL_SYNC_TREE, uriString)
        }
    }

    fun getExportBitrateKbps(context: Context): Int = prefs(context).getInt(KEY_EXPORT_BITRATE_KBPS, 96).coerceIn(32, 256)
    fun setExportBitrateKbps(context: Context, kbps: Int) = prefs(context).edit { putInt(KEY_EXPORT_BITRATE_KBPS, kbps.coerceIn(32, 256)) }

    fun getExportGainDb(context: Context): Int = prefs(context).getInt(KEY_EXPORT_GAIN_DB, 0).coerceIn(0, 12)
    fun setExportGainDb(context: Context, db: Int) = prefs(context).edit { putInt(KEY_EXPORT_GAIN_DB, db.coerceIn(0, 12)) }

    fun isExportTrimSilence(context: Context): Boolean = prefs(context).getBoolean(KEY_EXPORT_TRIM_SILENCE, false)
    fun setExportTrimSilence(context: Context, enabled: Boolean) = prefs(context).edit { putBoolean(KEY_EXPORT_TRIM_SILENCE, enabled) }

    fun isExportMonoMix(context: Context): Boolean = prefs(context).getBoolean(KEY_EXPORT_MONO_MIX, false)
    fun setExportMonoMix(context: Context, enabled: Boolean) = prefs(context).edit { putBoolean(KEY_EXPORT_MONO_MIX, enabled) }

    fun copyToExternalSyncFolder(context: Context, sourceFile: File, displayName: String): Boolean {
        val treeStr = getExternalSyncTreeUri(context) ?: return false
        if (!sourceFile.isFile || sourceFile.length() == 0L) return false
        return runCatching {
            val treeUri = Uri.parse(treeStr)
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val mime = when (displayName.substringAfterLast('.', "").lowercase(Locale.US)) {
                "m4a" -> "audio/mp4"
                "wav" -> "audio/wav"
                else -> "audio/ogg"
            }
            val destUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mime, displayName)
                ?: return false
            context.contentResolver.openOutputStream(destUri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } ?: return false
            true
        }.getOrDefault(false)
    }

    /**
     * Pure-Kotlin quota pruner: returns oldest unprotected [RecordingItem]s to delete so
     * total storage drops below [maxBytes]. Protected items are never selected.
     */
    fun selectItemsToPruneForQuota(
        items: List<RecordingItem>,
        maxBytes: Long,
        protectedNames: Set<String>
    ): List<RecordingItem> {
        if (maxBytes <= 0L) return emptyList()
        var total = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        if (total <= maxBytes) return emptyList()
        val toDelete = mutableListOf<RecordingItem>()
        val candidates = items
            .filter { it.name !in protectedNames }
            .sortedBy { it.lastModifiedMs }
        for (candidate in candidates) {
            if (total <= maxBytes) break
            toDelete.add(candidate)
            total -= candidate.sizeBytes.coerceAtLeast(0L)
        }
        return toDelete
    }

    fun getStagingDirectory(context: Context): File {
        return File(context.filesDir, "recordings").apply { mkdirs() }
    }

    fun collectRecordingDirectories(context: Context): List<File> {
        val dirs = mutableListOf<File>()
        dirs.add(getStagingDirectory(context))
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let {
            dirs.add(File(it, "RivoRecordings"))
            dirs.add(File(it, "Rivo Recordings"))
            dirs.add(it)
        }
        context.getExternalFilesDir(null)?.let {
            dirs.add(File(it, "Recordings"))
            dirs.add(File(it, "RivoRecordings"))
            dirs.add(File(it, "Rivo Recordings"))
            dirs.add(it)
        }
        val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        if (musicDir != null) {
            dirs.add(File(musicDir, "RivoRecordings"))
            dirs.add(File(musicDir, "Rivo Recordings"))
        }
        return dirs.distinctBy { it.absolutePath }
    }

    /**
     * Saves a muxed `.ogg` recording into RivoRecorder's private staging directory.
     * Rivo pulls completed files via AIDL (`listRecordingNames` + `openRecordingFd` +
     * `deleteRecordingByName`) and publishes them to the user's chosen Rivo storage folder.
     */
    fun saveRecordingFile(context: Context, tempFile: File, fileName: String): String? {
        if (!tempFile.exists() || tempFile.length() == 0L) return null
        return runCatching {
            val stagingDir = getStagingDirectory(context)
            val dest = File(stagingDir, fileName)
            // The binder client may enumerate staging while collection is in progress.
            val pending = File.createTempFile("collect_", ".partial", stagingDir)
            try {
                tempFile.copyTo(pending, overwrite = true)
                android.system.Os.rename(pending.absolutePath, dest.absolutePath)
            } finally {
                pending.delete()
            }
            dest.absolutePath
        }.onFailure { e ->
            Log.e(TAG, "Failed to stage recording $fileName", e)
        }.getOrNull()
    }

    fun getClientConfig(context: Context, clientKey: String): ClientRecorderConfig? {
        if (clientKey.isBlank()) return null
        synchronized(isolationLock) {
            val raw = prefs(context).getString(KEY_CLIENT_CONFIGS_JSON, null) ?: return null
            return parseClientConfigMap(raw, clientKey)
        }
    }

    fun setClientConfig(context: Context, clientKey: String, config: ClientRecorderConfig) {
        if (clientKey.isBlank()) return
        synchronized(isolationLock) {
            val raw = prefs(context).getString(KEY_CLIENT_CONFIGS_JSON, null)
            val updated = upsertClientConfigMap(raw, clientKey, config)
            prefs(context).edit { putString(KEY_CLIENT_CONFIGS_JSON, updated) }
        }
    }

    internal fun parseClientConfigMap(raw: String, clientKey: String): ClientRecorderConfig? {
        val safeKey = sanitizeMapKey(clientKey)
        for (line in raw.lineSequence()) {
            val sep = line.indexOf('=')
            if (sep <= 0) continue
            if (line.substring(0, sep) != safeKey) continue
            val parts = line.substring(sep + 1).split(',')
            if (parts.size < 5) return null
            return ClientRecorderConfig(
                autoRecordEnabled = parts[0] == "1",
                exactCallTracking = parts[1] == "1",
                afterCallNotification = parts[2] == "1",
                autoDeleteShortSec = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                autoDeleteDays = parts[4].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            )
        }
        return null
    }

    internal fun upsertClientConfigMap(
        existing: String?,
        clientKey: String,
        config: ClientRecorderConfig,
    ): String {
        val safeKey = sanitizeMapKey(clientKey)
        val entries = LinkedHashMap<String, String>()
        existing?.lineSequence()?.forEach { line ->
            val sep = line.indexOf('=')
            if (sep > 0) {
                entries[line.substring(0, sep)] = line.substring(sep + 1)
            }
        }
        entries[safeKey] = listOf(
            if (config.autoRecordEnabled) "1" else "0",
            if (config.exactCallTracking) "1" else "0",
            if (config.afterCallNotification) "1" else "0",
            config.autoDeleteShortSec.coerceAtLeast(0).toString(),
            config.autoDeleteDays.coerceAtLeast(0).toString(),
        ).joinToString(",")
        return entries.entries.joinToString("\n") { (k, v) -> "$k=$v" }
    }

    fun setStagedRecordingOwner(context: Context, fileName: String, ownerKey: String?) {
        if (fileName.isBlank()) return
        synchronized(isolationLock) {
            val raw = prefs(context).getString(KEY_STAGED_FILE_OWNERS_JSON, null)
            val entries = LinkedHashMap<String, String>()
            raw?.lineSequence()?.forEach { line ->
                val sep = line.indexOf('=')
                if (sep > 0) {
                    entries[line.substring(0, sep)] = line.substring(sep + 1)
                }
            }
            val safeName = sanitizeMapKey(fileName)
            if (ownerKey.isNullOrBlank()) {
                entries.remove(safeName)
            } else {
                entries[safeName] = sanitizeMapKey(ownerKey)
            }
            val serialized = entries.entries.joinToString("\n") { (k, v) -> "$k=$v" }
            prefs(context).edit { putString(KEY_STAGED_FILE_OWNERS_JSON, serialized) }
        }
    }

    fun getStagedRecordingOwner(context: Context, fileName: String): String? {
        if (fileName.isBlank()) return null
        synchronized(isolationLock) {
            val raw = prefs(context).getString(KEY_STAGED_FILE_OWNERS_JSON, null) ?: return null
            val safeName = sanitizeMapKey(fileName)
            for (line in raw.lineSequence()) {
                val sep = line.indexOf('=')
                if (sep > 0 && line.substring(0, sep) == safeName) {
                    return line.substring(sep + 1).takeIf { it.isNotBlank() }
                }
            }
            return null
        }
    }

    private fun sanitizeMapKey(raw: String): String =
        raw.replace('\n', ' ').replace('\r', ' ').replace('=', '_').trim()

    fun removeStagedRecordingOwner(context: Context, fileName: String) {
        setStagedRecordingOwner(context, fileName, null)
    }

    internal fun isRecordingAccessibleToClient(ownerKey: String?, callerKey: String?): Boolean =
        ownerKey.isNullOrBlank() || (!callerKey.isNullOrBlank() && ownerKey == callerKey)

    // The transfer protocol owns staging only. Acknowledging an import must
    // never delete the just-published MediaStore file with the same name.
    fun listRecordingNames(context: Context): List<String> =
        getStagingDirectory(context).listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase(Locale.US) in AUDIO_EXTENSIONS && it.length() > 0 }
            .map { it.name }

    fun listRecordingNamesForClient(context: Context, callerKey: String?): List<String> =
        listRecordingNames(context).filter { name ->
            isRecordingAccessibleToClient(getStagedRecordingOwner(context, name), callerKey)
        }

    internal fun isSafeRecordingFileName(name: String): Boolean {
        if (name.isBlank() || name == "." || name == "..") return false
        if ('/' in name || '\\' in name || '\u0000' in name) return false
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in AUDIO_EXTENSIONS
    }

    private fun stagedRecording(context: Context, name: String): File? {
        if (!isSafeRecordingFileName(name)) return null
        val stagingDir = getStagingDirectory(context)
        val candidate = File(stagingDir, name)
        val canonicalStaging = runCatching { stagingDir.canonicalFile }.getOrNull() ?: return null
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (canonicalCandidate.parentFile != canonicalStaging) return null
        return canonicalCandidate.takeIf { it.isFile }
    }

    fun openRecordingPfd(context: Context, fileName: String): ParcelFileDescriptor? =
        stagedRecording(context, fileName)?.let { file ->
            runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
        }

    fun openRecordingPfdForClient(
        context: Context,
        fileName: String,
        callerKey: String?,
    ): ParcelFileDescriptor? {
        if (!isRecordingAccessibleToClient(getStagedRecordingOwner(context, fileName), callerKey)) {
            return null
        }
        return openRecordingPfd(context, fileName)
    }

    fun deleteRecordingByName(context: Context, fileName: String): Boolean {
        val deleted = stagedRecording(context, fileName)?.delete() == true
        if (deleted) {
            removeStagedRecordingOwner(context, fileName)
        }
        return deleted
    }

    fun deleteRecordingByNameForClient(
        context: Context,
        fileName: String,
        callerKey: String?,
    ): Boolean {
        if (!isRecordingAccessibleToClient(getStagedRecordingOwner(context, fileName), callerKey)) {
            return false
        }
        return deleteRecordingByName(context, fileName)
    }

    fun runRetentionCleanupForClient(
        context: Context,
        callerKey: String?,
        maxAgeDaysOverride: Int? = null,
    ): Int {
        val maxAgeDays = maxAgeDaysOverride
            ?: callerKey?.let { getClientConfig(context, it)?.autoDeleteDays }
            ?: getAutoDeleteDays(context)
        if (maxAgeDays <= 0) return 0
        val now = System.currentTimeMillis()
        if (now < MIN_VALID_TIMESTAMP_MS) return 0
        val cutoffMs = now - (maxAgeDays * 24L * 60L * 60L * 1000L)
        val protectedNames = getProtectedRecordings(context)
        var removedCount = 0
        val stagingDir = getStagingDirectory(context)
        stagingDir.listFiles()?.forEach { file ->
            if (!file.isFile || file.extension.lowercase(Locale.US) !in AUDIO_EXTENSIONS || file.name in protectedNames) {
                return@forEach
            }
            if (!isRecordingAccessibleToClient(getStagedRecordingOwner(context, file.name), callerKey)) {
                return@forEach
            }
            val parsedTs = extractTimestampFromFileName(file.name) ?: return@forEach
            val effectiveTime = maxOf(file.lastModified(), parsedTs)
            if (effectiveTime in MIN_VALID_TIMESTAMP_MS until cutoffMs) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removeStagedRecordingOwner(context, file.name)
                    removedCount++
                }
            }
        }
        return removedCount
    }

    fun loadAllRecordings(context: Context): List<RecordingItem> {
        val items = mutableListOf<RecordingItem>()

        for (dir in collectRecordingDirectories(context)) {
            if (!dir.exists() || !dir.canRead()) continue
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                if (file.extension.lowercase(Locale.US) !in AUDIO_EXTENSIONS) return@forEach
                val size = file.length()
                if (size <= 0L) return@forEach
                items.add(
                    RecordingItem(
                        id = file.absolutePath,
                        name = file.name,
                        sizeBytes = size,
                        lastModifiedMs = effectiveTimestampMs(file.name, file.lastModified()),
                        file = file,
                        uri = null,
                    )
                )
            }
        }

        items.addAll(queryMediaStoreRecordings(context))

        return items
            .filter { it.sizeBytes > 0L }
            .sortedByDescending { it.lastModifiedMs }
            .distinctBy { it.name }
    }

    private fun queryMediaStoreRecordings(context: Context): List<RecordingItem> {
        val result = mutableListOf<RecordingItem>()
        runCatching {
            val resolver = context.contentResolver
            val projection = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.Audio.AudioColumns.DURATION,
            )
            val selection =
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
            val selectionArgs = arrayOf("%$MEDIA_STORE_FOLDER%")
            resolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val durCol = cursor.getColumnIndex(MediaStore.Audio.AudioColumns.DURATION)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    if (ext !in AUDIO_EXTENSIONS) continue
                    val size = cursor.getLong(sizeCol)
                    val modifiedMs = cursor.getLong(modCol) * 1000L
                    val durationMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    result.add(
                        RecordingItem(
                            id = contentUri.toString(),
                            name = name,
                            sizeBytes = size,
                            lastModifiedMs = effectiveTimestampMs(name, modifiedMs),
                            file = null,
                            uri = contentUri,
                            cachedDurationMs = durationMs,
                        )
                    )
                }
            }
        }
        return result
    }

    /**
     * Canonical filename format:
     * - Saved contact: `<CONTACT_NAME> yyyy-MM-dd HH-mm-ss.ogg`
     * - Unknown number: `<NUMBER> yyyy-MM-dd HH-mm-ss.ogg`
     */
    fun buildOutputFileName(
        incoming: Boolean,
        phoneNumber: String?,
        contactName: String?,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val validTs = if (timestampMs >= MIN_VALID_TIMESTAMP_MS) timestampMs else System.currentTimeMillis()
        val timestampPart = Instant.ofEpochMilli(validTs)
            .atZone(ZoneId.systemDefault())
            .format(OUTPUT_TIMESTAMP_FORMATTER)
        val rawCaller = contactName?.takeIf { it.isNotBlank() }
            ?: phoneNumber?.takeIf { it.isNotBlank() }
        val cleanCaller = rawCaller
            ?.replace(ILLEGAL_FILENAME_CHARS_REGEX, " ")
            ?.replace(WHITESPACE_REGEX, " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Unknown"
        return "$cleanCaller $timestampPart.ogg"
    }

    private fun extractTimestampFromFileName(fileName: String): Long? {
        STANDARD_FILE_TIMESTAMP_REGEX.find(fileName)?.groupValues?.getOrNull(1)?.let { raw ->
            val normalized = raw.replace(WHITESPACE_REGEX, " ")
            runCatching {
                LocalDateTime.parse(normalized, OUTPUT_TIMESTAMP_FORMATTER)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()?.let { return it }
        }
        val legacyMatch = LEGACY_FILE_TIMESTAMP_REGEX.find(fileName) ?: return null
        val raw = legacyMatch.groupValues.getOrNull(1) ?: return null
        return runCatching {
            LocalDateTime.parse(raw, LEGACY_TIMESTAMP_FORMATTER)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        }.getOrNull()
    }

    private fun effectiveTimestampMs(fileName: String, modifiedMs: Long): Long {
        val parsed = extractTimestampFromFileName(fileName) ?: 0L
        return maxOf(modifiedMs, parsed).takeIf { it > 0L } ?: System.currentTimeMillis()
    }

    fun runRetentionCleanup(context: Context, maxAgeDaysOverride: Int? = null): Int {
        val maxAgeDays = maxAgeDaysOverride ?: getAutoDeleteDays(context)
        val protectedNames = getProtectedRecordings(context)
        var removedCount = 0

        val now = System.currentTimeMillis()
        if (maxAgeDays > 0 && now >= MIN_VALID_TIMESTAMP_MS) {
            val cutoffMs = now - (maxAgeDays * 24L * 60L * 60L * 1000L)
            for (dir in collectRecordingDirectories(context)) {
                if (!dir.exists()) continue
                dir.listFiles()?.forEach { file ->
                    if (!file.isFile || file.extension.lowercase(Locale.US) !in AUDIO_EXTENSIONS || file.name in protectedNames) return@forEach
                    val parsedTs = extractTimestampFromFileName(file.name) ?: return@forEach
                    val effectiveTime = maxOf(file.lastModified(), parsedTs)
                    if (effectiveTime in MIN_VALID_TIMESTAMP_MS until cutoffMs) {
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            removedCount++
                        }
                    }
                }
            }

            for (item in queryMediaStoreRecordings(context)) {
                if (item.name !in protectedNames && extractTimestampFromFileName(item.name) != null && item.lastModifiedMs in MIN_VALID_TIMESTAMP_MS until cutoffMs) {
                    val uri = item.uri ?: continue
                    val deleted = runCatching {
                        if (DocumentsContract.isDocumentUri(context, uri)) {
                            DocumentsContract.deleteDocument(context.contentResolver, uri)
                        } else {
                            context.contentResolver.delete(uri, null, null) > 0
                        }
                    }.getOrDefault(false)
                    if (deleted) removedCount++
                }
            }
        }

        // Storage is always unlimited (no max storage quota pruning).
        return removedCount
    }
}
