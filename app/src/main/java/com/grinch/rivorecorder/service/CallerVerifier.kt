/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Process
import android.util.Log
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal object CallerVerifier {

    private const val TAG = "RecordCompanionAuth"

    private data class CachedDecision(
        val lastUpdateTime: Long,
        val authorized: Boolean,
    )

    private val decisionCache = ConcurrentHashMap<String, CachedDecision>()

    fun clearCache() {
        decisionCache.clear()
    }

    fun enforceAuthorizedCaller(context: Context, callingUid: Int = Binder.getCallingUid()) {
        if (!isAuthorizedCaller(context, callingUid)) {
            Log.w(TAG, "Rejected unauthorized IPC caller uid=$callingUid")
            throw SecurityException(
                "Unauthorized caller uid=$callingUid. Request access via " +
                    "com.grinch.rivorecorder.action.REQUEST_ACCESS."
            )
        }
    }

    fun isAuthorizedCaller(context: Context, callingUid: Int = Binder.getCallingUid()): Boolean =
        resolveAuthorizedPackage(context, callingUid) != null

    fun resolveAuthorizedPackage(context: Context, callingUid: Int = Binder.getCallingUid()): String? {
        val appCtx = context.applicationContext ?: context
        if (callingUid == Process.myUid()) return appCtx.packageName

        val pm = appCtx.packageManager ?: return null
        val packages = pm.getPackagesForUid(callingUid) ?: return null

        for (pkgName in packages) {
            val pkgInfo = runCatching {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
            }.getOrNull() ?: continue

            val cacheKey = "$callingUid:$pkgName"
            val cached = decisionCache[cacheKey]
            if (cached != null && cached.lastUpdateTime == pkgInfo.lastUpdateTime) {
                if (cached.authorized) return pkgName
                continue
            }

            val callerDigests = extractActiveCertSha256Digests(pkgInfo)
            val authorized = AuthorizedAppsStore.isAuthorized(appCtx, pkgName, callerDigests)
            decisionCache[cacheKey] = CachedDecision(pkgInfo.lastUpdateTime, authorized)
            if (authorized) return pkgName
        }

        return null
    }

    internal fun extractActiveCertSha256Digests(pkgInfo: PackageInfo): List<String> {
        val signingInfo = pkgInfo.signingInfo ?: return emptyList()
        val signatures = signingInfo.apkContentsSigners ?: return emptyList()
        return signatures
            .mapNotNull { sig -> runCatching { sha256Hex(sig.toByteArray()) }.getOrNull() }
            .distinct()
            .sorted()
    }

    internal fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private const val HEX_CHARS = "0123456789abcdef"

    internal fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
