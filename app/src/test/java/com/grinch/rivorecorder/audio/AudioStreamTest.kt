package com.grinch.rivorecorder.audio

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class AudioStreamTest {
    @Test fun eofIsOnlyValidBetweenPackets() {
        val frame = ByteArrayOutputStream().apply {
            DataOutputStream(this).apply { writeLong(42); writeInt(2); write(byteArrayOf(3, 4)) }
        }.toByteArray()
        for (length in 0..frame.size) {
            val bytes = "opus".toByteArray() + frame.copyOf(length)
            AudioStream(object : Socket() { override fun getInputStream() = bytes.inputStream() }).use {
                when (length) {
                    0 -> assertNull(it.readPacket())
                    frame.size -> {
                        assertEquals(42L, it.readPacket()!!.pts)
                        assertNull(it.readPacket())
                    }
                    else -> assertThrows(EOFException::class.java) { it.readPacket() }
                }
            }
        }
    }
}
