package com.grinch.rivorecorder.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderQuotaAndProtectionTest {

    @Test
    fun quotaPrunerDeletesOldestUnprotectedRecordingsAndPreservesStarred() {
        val items = listOf(
            RecordingItem("1", "oldest_protected.ogg", 500L, 1000L),
            RecordingItem("2", "old_normal.ogg", 400L, 2000L),
            RecordingItem("3", "mid_normal.ogg", 400L, 3000L),
            RecordingItem("4", "newest.ogg", 300L, 4000L)
        )
        // Total = 1600 bytes; quota = 1000 bytes -> must remove 600+ bytes from oldest unprotected
        val toPrune = RecorderSettings.selectItemsToPruneForQuota(
            items = items,
            maxBytes = 1000L,
            protectedNames = setOf("oldest_protected.ogg")
        )
        assertEquals(2, toPrune.size)
        assertEquals("old_normal.ogg", toPrune[0].name)
        assertEquals("mid_normal.ogg", toPrune[1].name)
        assertTrue(toPrune.none { it.name == "oldest_protected.ogg" })
    }
}
