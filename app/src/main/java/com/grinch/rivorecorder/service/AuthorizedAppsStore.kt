/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object AuthorizedAppsStore {

    private const val PREFS_NAME = "recorder_authorized_apps"
    private const val KEY_APPS_JSON = "authorized_apps_json"
    private const val KEY_REVOKED_DEFAULTS = "revoked_defaults"
    private val HEX_SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    val DEFAULT_TRUSTED_ENTRIES: List<AuthorizedApp> = listOf(
        AuthorizedApp(
            packageName = "com.grinch.rivo4",
            label = "Rivo Phone (Google Play)",
            certSha256 = "af7bc8101ac9d74b935b314b71c7ee1ded0f9d45ab074c727f821189f45650c5",
            isBuiltInDefault = true,
        ),
        AuthorizedApp(
            packageName = "com.grinch.rivo4",
            label = "Rivo Phone (GitHub Release)",
            certSha256 = "a8feb90f2a3341c04315bfe2e0bcb639b422006185ca41cc68dfcd21f20fba18",
            isBuiltInDefault = true,
        ),
    )

    data class AuthorizedApp(
        val packageName: String,
        val label: String,
        val certSha256: String,
        val addedAtMillis: Long = System.currentTimeMillis(),
        val isBuiltInDefault: Boolean = false,
    )

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun listAuthorized(context: Context): List<AuthorizedApp> {
        val p = prefs(context)
        val revokedDefaults = p.getStringSet(KEY_REVOKED_DEFAULTS, emptySet()).orEmpty()
        val result = mutableListOf<AuthorizedApp>()

        DEFAULT_TRUSTED_ENTRIES.forEach { def ->
            val key = entryKey(def.packageName, def.certSha256)
            if (key !in revokedDefaults) {
                result.add(def)
            }
        }

        val raw = p.getString(KEY_APPS_JSON, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val pkg = obj.optString("packageName")
                    val sha = obj.optString("certSha256").lowercase()
                    if (pkg.isNotBlank() && sha.length == 64) {
                        result.add(
                            AuthorizedApp(
                                packageName = pkg,
                                label = obj.optString("label", pkg),
                                certSha256 = sha,
                                addedAtMillis = obj.optLong("addedAtMillis", 0L),
                                isBuiltInDefault = false,
                            )
                        )
                    }
                }
            }
        }
        return result.distinctBy { entryKey(it.packageName, it.certSha256) }
    }

    fun isAuthorized(context: Context, packageName: String, certDigests: Collection<String>): Boolean =
        matchesAnyEntry(listAuthorized(context), packageName, certDigests)

    internal fun matchesAnyEntry(
        entries: List<AuthorizedApp>,
        packageName: String,
        certDigests: Collection<String>,
    ): Boolean {
        if (packageName.isBlank() || certDigests.isEmpty()) return false
        val normalized = certDigests.map { normalizeSha256(it) }.filter { isValidSha256(it) }.toSet()
        if (normalized.isEmpty()) return false
        return entries.any { entry ->
            entry.packageName == packageName && normalizeSha256(entry.certSha256) in normalized
        }
    }

    internal fun normalizeSha256(raw: String): String =
        raw.lowercase().replace(":", "").trim()

    internal fun isValidSha256(normalized: String): Boolean =
        HEX_SHA256_REGEX.matches(normalized)

    fun authorize(context: Context, packageName: String, label: String, certSha256: String) {
        val p = prefs(context)
        val cleanSha = normalizeSha256(certSha256)
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(isValidSha256(cleanSha)) { "certSha256 must be a 64-character lowercase hex SHA-256 digest" }

        val key = entryKey(packageName, cleanSha)
        val revoked = p.getStringSet(KEY_REVOKED_DEFAULTS, emptySet()).orEmpty().toMutableSet()
        if (revoked.remove(key)) {
            p.edit().putStringSet(KEY_REVOKED_DEFAULTS, revoked).apply()
        }

        val current = loadUserEntries(context).filterNot {
            it.packageName == packageName && it.certSha256.equals(cleanSha, ignoreCase = true)
        } + AuthorizedApp(
            packageName = packageName,
            label = label.ifBlank { packageName },
            certSha256 = cleanSha,
            addedAtMillis = System.currentTimeMillis(),
            isBuiltInDefault = false,
        )
        saveUserEntries(context, current)
        CallerVerifier.clearCache()
    }

    fun revoke(context: Context, packageName: String, certSha256: String) {
        val p = prefs(context)
        val cleanSha = normalizeSha256(certSha256)
        val key = entryKey(packageName, cleanSha)

        if (DEFAULT_TRUSTED_ENTRIES.any { entryKey(it.packageName, it.certSha256) == key }) {
            val revoked = p.getStringSet(KEY_REVOKED_DEFAULTS, emptySet()).orEmpty().toMutableSet()
            revoked.add(key)
            p.edit().putStringSet(KEY_REVOKED_DEFAULTS, revoked).apply()
        }

        val remaining = loadUserEntries(context).filterNot {
            it.packageName == packageName && it.certSha256.equals(cleanSha, ignoreCase = true)
        }
        saveUserEntries(context, remaining)
        CallerVerifier.clearCache()
    }

    private fun loadUserEntries(context: Context): List<AuthorizedApp> {
        val raw = prefs(context).getString(KEY_APPS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val pkg = obj.optString("packageName")
                    val sha = obj.optString("certSha256").lowercase()
                    if (pkg.isNotBlank() && sha.length == 64) {
                        add(
                            AuthorizedApp(
                                packageName = pkg,
                                label = obj.optString("label", pkg),
                                certSha256 = sha,
                                addedAtMillis = obj.optLong("addedAtMillis", 0L),
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveUserEntries(context: Context, entries: List<AuthorizedApp>) {
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(
                JSONObject().apply {
                    put("packageName", entry.packageName)
                    put("label", entry.label)
                    put("certSha256", entry.certSha256)
                    put("addedAtMillis", entry.addedAtMillis)
                }
            )
        }
        prefs(context).edit().putString(KEY_APPS_JSON, arr.toString()).apply()
    }

    private fun entryKey(packageName: String, certSha256: String): String =
        "$packageName|${certSha256.lowercase()}"
}
