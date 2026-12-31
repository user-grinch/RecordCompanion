package com.grinch.rivorecorder.service

import com.grinch.rivorecorder.audio.AudioStream
import com.grinch.rivorecorder.audio.OggSink
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.Socket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingCollectorTest {

    private class FakeOggSink(
        private val out: ByteArrayOutputStream,
        private val finalizeSucceeds: Boolean = true,
    ) : OggSink {
        override var packets: Long = 0L
            private set
        var finishCalled: Boolean = false
            private set

        override val durationSeconds: Double
            get() = packets * 0.02

        override fun write(data: ByteArray, pts: Long) {
            out.write(data)
            packets++
        }

        override fun finish(): Boolean {
            finishCalled = true
            return finalizeSucceeds
        }
    }

    private fun buildOpusStreamBytes(packetPayloads: List<ByteArray>): ByteArray {
        val flagConfig = 1L shl 62
        val baos = ByteArrayOutputStream()
        baos.write("opus".toByteArray(Charsets.US_ASCII))
        DataOutputStream(baos).apply {
            // Config packet (OpusHead placeholder)
            val head = byteArrayOf(0x4f, 0x70, 0x75, 0x73)
            writeLong(flagConfig)
            writeInt(head.size)
            write(head)
            // Audio packets
            packetPayloads.forEachIndexed { idx, payload ->
                writeLong(idx * 20_000L)
                writeInt(payload.size)
                write(payload)
            }
        }
        return baos.toByteArray()
    }

    private fun fakeSocket(bytes: ByteArray): Socket = object : Socket() {
        override fun getInputStream() = bytes.inputStream()
    }

    @Test
    fun interruptedTransferPreservesSourceAndRetryMatchesSource() {
        val payloads = List(5) { idx -> ByteArray(64) { (idx * 17 + it).toByte() } }
        val expectedAudio = payloads.reduce { acc, b -> acc + b }
        val fullStream = buildOpusStreamBytes(payloads)

        var daemonSourcePresent = true
        var publishedBytes: ByteArray? = null

        // Attempt 1: interrupt mid-way through packet 4 (after several packets were written)
        val truncated = fullStream.copyOf(fullStream.size - 20)
        val firstBuf = ByteArrayOutputStream()
        var firstSink: FakeOggSink? = null
        assertThrows(EOFException::class.java) {
            AudioStream(fakeSocket(truncated)).use { stream ->
                RecordingCollector.muxAudioStream(stream) {
                    FakeOggSink(firstBuf).also { firstSink = it }
                }
            }
        }
        assertTrue("Sink must be released on failure", firstSink!!.finishCalled)
        assertTrue("Daemon source must survive interrupted transfer", daemonSourcePresent)
        assertEquals(null, publishedBytes)

        // Attempt 2: retry full transfer
        val retryBuf = ByteArrayOutputStream()
        val result = AudioStream(fakeSocket(fullStream)).use { stream ->
            RecordingCollector.muxAudioStream(stream) { FakeOggSink(retryBuf) }
        }
        publishedBytes = retryBuf.toByteArray()
        daemonSourcePresent = false

        assertEquals(payloads.size.toLong(), result.packetsWritten)
        assertFalse(daemonSourcePresent)
        assertArrayEquals(expectedAudio, publishedBytes)
    }

    @Test
    fun finalizationFailurePropagatesAndPreservesSourceUntilRetry() {
        val payloads = List(3) { idx -> ByteArray(32) { (idx + it).toByte() } }
        val expectedAudio = payloads.reduce { acc, b -> acc + b }
        val fullStream = buildOpusStreamBytes(payloads)

        var daemonSourcePresent = true

        // Attempt 1: muxer.stop() / finish() fails
        val firstBuf = ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            AudioStream(fakeSocket(fullStream)).use { stream ->
                RecordingCollector.muxAudioStream(stream) {
                    FakeOggSink(firstBuf, finalizeSucceeds = false)
                }
            }
        }
        assertTrue("Daemon source must survive finalization failure", daemonSourcePresent)

        // Attempt 2: retry with succeeding finalization
        val retryBuf = ByteArrayOutputStream()
        val result = AudioStream(fakeSocket(fullStream)).use { stream ->
            RecordingCollector.muxAudioStream(stream) {
                FakeOggSink(retryBuf, finalizeSucceeds = true)
            }
        }
        daemonSourcePresent = false

        assertEquals(payloads.size.toLong(), result.packetsWritten)
        assertFalse(daemonSourcePresent)
        assertArrayEquals(expectedAudio, retryBuf.toByteArray())
    }
}
