package com.grinch.rivorecorder.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioExportHelperTest {

    @Test
    fun buildWavHeaderEncodesRiffPcmMetadataCorrectly() {
        val header = AudioExportHelper.buildWavHeader(
            pcmDataSize = 16000,
            sampleRate = 16000,
            channels = 1,
            bitsPerSample = 16
        )
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 16000, buf.getInt(4))
        assertEquals(1.toShort(), buf.getShort(22))
        assertEquals(16000, buf.getInt(24))
        assertEquals(16000, buf.getInt(40))
    }

    @Test
    fun processPcm16AppliesGainBoostMonoDownmixAndSilenceTrim() {
        // 40 stereo frames: 10 silent, 20 active (L=1000, R=3000), 10 silent
        val frames = 40
        val shorts = ShortArray(frames * 2)
        for (f in 10 until 30) {
            shorts[f * 2] = 1000
            shorts[f * 2 + 1] = 3000
        }
        val raw = ByteArray(shorts.size * 2)
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts)

        val (processed, outCh) = AudioExportHelper.processPcm16(
            pcmBytes = raw,
            channels = 2,
            gainDb = 6.0f,
            trimSilence = true,
            downmixToMono = true
        )
        assertEquals(1, outCh)
        val outShorts = ShortArray(processed.size / 2)
        ByteBuffer.wrap(processed).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(outShorts)
        assertEquals(20, outShorts.size)
        // Average of 1000 & 3000 is 2000; +6 dB roughly doubles to ~3990
        assertTrue(outShorts[0] in 3800..4200)
    }
}
