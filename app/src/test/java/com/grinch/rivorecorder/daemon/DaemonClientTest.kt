/*
 * Copyright (C) 2025-2026 Rivo. All rights reserved.
 *
 * This software is proprietary. Unauthorized copying, modification, or distribution
 * is strictly prohibited.
 */

package com.grinch.rivorecorder.daemon

import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.service.RecordingCollector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DaemonClientTest {

    @Test
    fun portAndProtocolVersionMatchDaemonContract() {
        assertEquals(28473, DaemonClient.PORT)
        assertEquals(2, DaemonClient.PROTOCOL_VERSION)
    }

    @Test
    fun nameFrameUsesTwoByteBigEndianLengthForAsciiAndMultibyteNames() {
        val ascii = "rec_123456_in.raw"
        val asciiFrame = DaemonClient.nameFrame(ascii)
        assertEquals(2 + ascii.length, asciiFrame.size)
        assertEquals(0.toByte(), asciiFrame[0])
        assertEquals(ascii.length.toByte(), asciiFrame[1])
        assertEquals(ascii, asciiFrame.copyOfRange(2, asciiFrame.size).toString(Charsets.UTF_8))

        val longAscii = "a".repeat(260)
        val longFrame = DaemonClient.nameFrame(longAscii)
        assertEquals(2 + 260, longFrame.size)
        assertEquals(1.toByte(), longFrame[0])
        assertEquals(4.toByte(), longFrame[1])

        // 130 characters x 2 UTF-8 bytes each = 260 bytes (0x0104)
        val multibyte = "é".repeat(130)
        val multibyteFrame = DaemonClient.nameFrame(multibyte)
        assertEquals(2 + 260, multibyteFrame.size)
        assertEquals(1.toByte(), multibyteFrame[0])
        assertEquals(4.toByte(), multibyteFrame[1])
    }

    @Test(expected = IllegalArgumentException::class)
    fun nameFrameRejectsEmptyName() {
        DaemonClient.nameFrame("")
    }

    @Test(expected = IllegalArgumentException::class)
    fun nameFrameRejectsOversizedName() {
        DaemonClient.nameFrame("x".repeat(513))
    }

    @Test
    fun parsePongHandlesModernLegacyAndInvalidReplies() {
        assertEquals(DaemonClient.Answer(2, "abcd1234"), DaemonClient.parsePong("PONG 2 abcd1234"))
        assertEquals(DaemonClient.Answer(1, null), DaemonClient.parsePong("PONG"))
        assertNull(DaemonClient.parsePong("PONGX"))
        assertNull(DaemonClient.parsePong(null))
    }

    @Test
    fun daemonAndClientProofsAreDistinctAndDeterministic() {
        val key = "0123456789abcdef0123456789abcdef".toByteArray()
        val ours = ByteArray(16) { it.toByte() }
        val theirs = ByteArray(16) { (15 - it).toByte() }

        val daemon1 = DaemonClient.daemonProof(key, ours, theirs)
        val daemon2 = DaemonClient.daemonProof(key, ours, theirs)
        val client = DaemonClient.clientProof(key, ours, theirs)

        assertEquals(32, daemon1.size)
        assertArrayEquals(daemon1, daemon2)
        assertFalse(daemon1.contentEquals(client))
    }

    @Test
    fun recordingCollectorParsesRecfileTimestampsAndDirection() {
        assertEquals(1730000000000L, RecordingCollector.parseTimestampMs("rec_1730000000000_in.pcm"))
        assertEquals(1730000000000L, RecordingCollector.parseTimestampMs("rec_1730000000000_out.pcm"))
        assertNull(RecordingCollector.parseTimestampMs("invalid.pcm"))
        assertTrue(RecordingCollector.parseIncomingFromRecfile("rec_1730000000000_in.pcm"))
        assertFalse(RecordingCollector.parseIncomingFromRecfile("rec_1730000000000_out.pcm"))
    }

    @Test
    fun recorderSettingsBuildsFixedCanonicalFileName() {
        val ts = 1775800000000L
        val expectedDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ts))
        val expectedTime = SimpleDateFormat("HH-mm-ss", Locale.US).format(Date(ts))

        val incomingContact = RecorderSettings.buildOutputFileName(
            incoming = true,
            phoneNumber = "+15551234567",
            contactName = "Alice Smith",
            timestampMs = ts
        )
        assertEquals("Alice Smith $expectedDate $expectedTime.ogg", incomingContact)

        val outgoingPhone = RecorderSettings.buildOutputFileName(
            incoming = false,
            phoneNumber = "+15551234567",
            contactName = null,
            timestampMs = ts
        )
        assertEquals("+15551234567 $expectedDate $expectedTime.ogg", outgoingPhone)

        val bare = RecorderSettings.buildOutputFileName(
            incoming = false,
            phoneNumber = null,
            contactName = "",
            timestampMs = ts
        )
        assertEquals("Unknown $expectedDate $expectedTime.ogg", bare)
    }
}
