package com.grinch.rivorecorder.daemon

import org.junit.Assert.assertEquals
import org.junit.Test

class DaemonClientExtendedProtocolTest {

    @Test
    fun parseLevelReply_clampsAndParsesValidAndMalformedLines() {
        assertEquals(0, DaemonClient.parseLevelReply(null))
        assertEquals(0, DaemonClient.parseLevelReply("OK"))
        assertEquals(420, DaemonClient.parseLevelReply("LEVEL 420"))
        assertEquals(1000, DaemonClient.parseLevelReply("LEVEL 9999"))
        assertEquals(0, DaemonClient.parseLevelReply("LEVEL -10"))
    }

    @Test
    fun parseGreetingAndTakeSizes_parsesBytesSafely() {
        assertEquals(0L, DaemonClient.parseGreetingSizeReply(null))
        assertEquals(65536L, DaemonClient.parseGreetingSizeReply("GREETING 65536"))
        assertEquals(0L, DaemonClient.parseTakeSizeReply("TAKE busy"))
        assertEquals(32768L, DaemonClient.parseTakeSizeReply("TAKE 32768"))
    }

    @Test
    fun formatAnswerSettingsWire_clampsBoundsAndValidatesRoute() {
        assertEquals("1,60,music", DaemonClient.formatAnswerSettingsWire(true, 60, "music"))
        assertEquals("0,0,screening", DaemonClient.formatAnswerSettingsWire(false, 0, "screening"))
        assertEquals("1,10,music", DaemonClient.formatAnswerSettingsWire(true, 3, "invalid"))
        assertEquals("1,600,music", DaemonClient.formatAnswerSettingsWire(true, 1200, "music"))
    }

    @Test
    fun formatVoipList_filtersInvalidPackagesAndDeduplicates() {
        val csv = DaemonClient.formatVoipList(
            listOf("com.whatsapp", "com.whatsapp", " bad pkg! ", "org.telegram.messenger")
        )
        assertEquals("com.whatsapp,org.telegram.messenger", csv)
    }
}
