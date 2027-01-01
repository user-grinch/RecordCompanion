/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import com.grinch.rivorecorder.calls.ClientRecorderConfig
import com.grinch.rivorecorder.calls.RecorderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityHardeningTest {

    private val validCertA = "a".repeat(64)
    private val validCertB = "b".repeat(64)

    @Test
    fun matchesAnyEntry_requiresBothPackageAndExactCertificate() {
        val entries = listOf(
            AuthorizedAppsStore.AuthorizedApp(
                packageName = "com.example.dialer",
                label = "Example Dialer",
                certSha256 = validCertA,
            )
        )

        assertTrue(AuthorizedAppsStore.matchesAnyEntry(entries, "com.example.dialer", listOf(validCertA)))
        // Uppercase + colon-separated digest should normalize cleanly
        val formatted = validCertA.uppercase().chunked(2).joinToString(":")
        assertTrue(AuthorizedAppsStore.matchesAnyEntry(entries, "com.example.dialer", listOf(formatted)))

        // Spoofed package with different signing cert -> rejected
        assertFalse(AuthorizedAppsStore.matchesAnyEntry(entries, "com.example.dialer", listOf(validCertB)))
        // Different package with same signing cert -> rejected
        assertFalse(AuthorizedAppsStore.matchesAnyEntry(entries, "com.evil.spoof", listOf(validCertA)))
        // Empty or malformed digests -> rejected
        assertFalse(AuthorizedAppsStore.matchesAnyEntry(entries, "com.example.dialer", emptyList()))
        assertFalse(AuthorizedAppsStore.matchesAnyEntry(entries, "com.example.dialer", listOf("not-a-hex-digest")))
    }

    @Test
    fun callerVerifier_sha256AndConstantTimeEquals() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            CallerVerifier.sha256Hex(ByteArray(0))
        )
        assertTrue(CallerVerifier.constantTimeEquals("secret-token-123", "secret-token-123"))
        assertFalse(CallerVerifier.constantTimeEquals("secret-token-123", "secret-token-124"))
        assertFalse(CallerVerifier.constantTimeEquals(null, "secret-token-123"))
        assertFalse(CallerVerifier.constantTimeEquals("secret-token-123", null))
    }

    @Test
    fun recordingFileName_blocksTraversalAndNonAudioExtensions() {
        assertTrue(RecorderSettings.isSafeRecordingFileName("Alice 2026-12-31 10-00-00.ogg"))
        assertTrue(RecorderSettings.isSafeRecordingFileName("call.m4a"))
        assertTrue(RecorderSettings.isSafeRecordingFileName("call.wav"))

        assertFalse(RecorderSettings.isSafeRecordingFileName(""))
        assertFalse(RecorderSettings.isSafeRecordingFileName("."))
        assertFalse(RecorderSettings.isSafeRecordingFileName(".."))
        assertFalse(RecorderSettings.isSafeRecordingFileName("../shared_prefs/rivo_recorder_prefs.xml"))
        assertFalse(RecorderSettings.isSafeRecordingFileName("subdir/call.ogg"))
        assertFalse(RecorderSettings.isSafeRecordingFileName("subdir\\call.ogg"))
        assertFalse(RecorderSettings.isSafeRecordingFileName("call.ogg\u0000.txt"))
        assertFalse(RecorderSettings.isSafeRecordingFileName("rivo_recorder_prefs.xml"))
    }

    @Test
    fun perClientConfigIsolation_doesNotOverwriteOtherClientConfig() {
        val rivoCfg = ClientRecorderConfig(
            autoRecordEnabled = false,
            exactCallTracking = true,
            afterCallNotification = true,
            autoDeleteShortSec = 10,
            autoDeleteDays = 30,
        )
        val otherCfg = ClientRecorderConfig(
            autoRecordEnabled = true,
            exactCallTracking = false,
            afterCallNotification = false,
            autoDeleteShortSec = 0,
            autoDeleteDays = 7,
        )

        val serialized1 = RecorderSettings.upsertClientConfigMap(null, "com.grinch.rivo4", rivoCfg)
        val serialized2 = RecorderSettings.upsertClientConfigMap(serialized1, "com.other.dialer", otherCfg)

        assertEquals(rivoCfg, RecorderSettings.parseClientConfigMap(serialized2, "com.grinch.rivo4"))
        assertEquals(otherCfg, RecorderSettings.parseClientConfigMap(serialized2, "com.other.dialer"))
        assertNull(RecorderSettings.parseClientConfigMap(serialized2, "com.unknown.app"))
    }

    @Test
    fun stagedRecordingAccess_enforcesOwnerIsolation() {
        // Owned recordings are only accessible to the owning client
        assertTrue(RecorderSettings.isRecordingAccessibleToClient("com.grinch.rivo4", "com.grinch.rivo4"))
        assertFalse(RecorderSettings.isRecordingAccessibleToClient("com.grinch.rivo4", "com.other.dialer"))
        assertFalse(RecorderSettings.isRecordingAccessibleToClient("com.grinch.rivo4", null))

        // Unowned (daemon auto-recorded) recordings remain accessible to authorized clients
        assertTrue(RecorderSettings.isRecordingAccessibleToClient(null, "com.grinch.rivo4"))
        assertTrue(RecorderSettings.isRecordingAccessibleToClient("", "com.other.dialer"))
    }
}
