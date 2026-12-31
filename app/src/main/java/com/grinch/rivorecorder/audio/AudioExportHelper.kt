/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Converts recorded Opus `.ogg` files into broadly shareable `.wav` (PCM) or `.m4a` (AAC) files
 * for iOS / desktop compatibility.
 */
object AudioExportHelper {

    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val MAX_EOS_TRY_AGAIN = 100
    private const val SILENCE_THRESHOLD = 450 // ~ -37 dBFS

    fun buildWavHeader(
        pcmDataSize: Int,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int = 16
    ): ByteArray {
        require(pcmDataSize in 0..(Int.MAX_VALUE - 36)) {
            "PCM data size out of valid WAV range: $pcmDataSize"
        }
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val chunkSize = 36 + pcmDataSize

        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmDataSize)
        }.array()
    }

    /**
     * Decodes any Android-supported audio file (such as `.ogg` Opus) into an uncompressed `.wav` file.
     */
    fun transcodeToWav(sourceFile: File, targetWav: File): Boolean {
        if (!sourceFile.isFile || sourceFile.length() == 0L) return false
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val tempPcm = File(targetWav.parentFile, "${targetWav.name}.pcm.tmp")
        try {
            extractor.setDataSource(sourceFile.absolutePath)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = trackFormat
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return false

            extractor.selectTrack(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            var totalPcmBytes = 0L
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var eosTryAgainCount = 0
            var scratch = ByteArray(16 * 1024)

            BufferedOutputStream(FileOutputStream(tempPcm), STREAM_BUFFER_BYTES).use { pcmOut ->
                while (!sawOutputEos) {
                    if (!sawInputEos) {
                        val inIdx = decoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    var outTimeoutUs = 10_000L
                    while (!sawOutputEos) {
                        val outIdx = decoder.dequeueOutputBuffer(info, outTimeoutUs)
                        outTimeoutUs = 0L
                        when {
                            outIdx >= 0 -> {
                                eosTryAgainCount = 0
                                val outBuf = decoder.getOutputBuffer(outIdx)
                                if (outBuf != null && info.size > 0) {
                                    if (info.size > scratch.size) {
                                        scratch = ByteArray(info.size)
                                    }
                                    outBuf.position(info.offset)
                                    outBuf.get(scratch, 0, info.size)
                                    pcmOut.write(scratch, 0, info.size)
                                    totalPcmBytes += info.size
                                }
                                decoder.releaseOutputBuffer(outIdx, false)
                                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    sawOutputEos = true
                                }
                            }
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                eosTryAgainCount = 0
                                val outFmt = decoder.outputFormat
                                if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                    sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                }
                                if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                }
                            }
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                if (sawInputEos && ++eosTryAgainCount >= MAX_EOS_TRY_AGAIN) {
                                    sawOutputEos = true
                                }
                                break
                            }
                            else -> break
                        }
                    }
                }
            }

            if (totalPcmBytes <= 0L || totalPcmBytes > (Int.MAX_VALUE - 36).toLong()) return false
            val header = buildWavHeader(totalPcmBytes.toInt(), sampleRate, channels)
            BufferedOutputStream(FileOutputStream(targetWav), STREAM_BUFFER_BYTES).use { out ->
                out.write(header)
                BufferedInputStream(FileInputStream(tempPcm), STREAM_BUFFER_BYTES).use { input ->
                    val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                    var n: Int
                    while (input.read(copyBuf).also { n = it } != -1) {
                        out.write(copyBuf, 0, n)
                    }
                }
            }
            return targetWav.isFile && targetWav.length() > 44L
        } catch (_: Throwable) {
            runCatching { targetWav.delete() }
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
            tempPcm.delete()
        }
    }

    /**
     * Pure-Kotlin PCM-16 post-processing: optional mono mixdown, gain boost in dB,
     * and leading/trailing silence trimming.
     */
    fun processPcm16(
        pcmBytes: ByteArray,
        channels: Int,
        gainDb: Float = 0f,
        trimSilence: Boolean = false,
        downmixToMono: Boolean = false
    ): Pair<ByteArray, Int> {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount == 0) return pcmBytes to channels
        val ch = channels.coerceIn(1, 2)
        val inSamples = ShortArray(sampleCount)
        ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(inSamples)

        val working = if (downmixToMono && ch == 2) {
            val frames = sampleCount / 2
            ShortArray(frames) { f ->
                ((inSamples[f * 2].toInt() + inSamples[f * 2 + 1].toInt()) / 2).toShort()
            }
        } else {
            inSamples
        }
        val outCh = if (downmixToMono && ch == 2) 1 else ch

        val gainFactor = if (gainDb != 0f) {
            Math.pow(10.0, gainDb.coerceIn(-12f, 18f) / 20.0).toFloat()
        } else 1f

        val gained = if (gainFactor != 1f) {
            ShortArray(working.size) { i ->
                (working[i] * gainFactor).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        } else {
            working
        }

        val finalSamples = if (trimSilence && gained.size > outCh * 16) {
            val threshold = 450 // ~ -37 dBFS
            val frames = gained.size / outCh
            var firstActive = 0
            while (firstActive < frames) {
                var active = false
                for (c in 0 until outCh) {
                    if (kotlin.math.abs(gained[firstActive * outCh + c].toInt()) >= threshold) {
                        active = true; break
                    }
                }
                if (active) break
                firstActive++
            }
            var lastActive = frames - 1
            while (lastActive > firstActive) {
                var active = false
                for (c in 0 until outCh) {
                    if (kotlin.math.abs(gained[lastActive * outCh + c].toInt()) >= threshold) {
                        active = true; break
                    }
                }
                if (active) break
                lastActive--
            }
            if (firstActive <= lastActive && (firstActive > 0 || lastActive < frames - 1)) {
                gained.copyOfRange(firstActive * outCh, (lastActive + 1) * outCh)
            } else {
                gained
            }
        } else {
            gained
        }

        val outBytes = ByteArray(finalSamples.size * 2)
        ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(finalSamples)
        return outBytes to outCh
    }

    /**
     * Streaming PCM-16 WAV post-processing in fixed 64 KB chunks (O(1) memory):
     * supports optional mono mixdown, gain boost in dB, and leading/trailing silence trimming.
     * Supports in-place processing when [sourceWav] == [targetWav].
     */
    fun processWavFile(
        sourceWav: File,
        targetWav: File,
        gainDb: Float = 0f,
        trimSilence: Boolean = false,
        downmixToMono: Boolean = false
    ): Boolean {
        if (!sourceWav.isFile || sourceWav.length() <= 44L) return false
        val inPlace = sourceWav.absoluteFile == targetWav.absoluteFile
        val outFile = if (inPlace) {
            File(targetWav.parentFile, "${targetWav.name}.proc.tmp")
        } else {
            targetWav
        }
        try {
            val headerBytes = ByteArray(44)
            FileInputStream(sourceWav).use { fis ->
                if (!readExact(fis, headerBytes, 44)) return false
            }
            val hdr = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            val inCh = hdr.getShort(22).toInt().coerceIn(1, 2)
            val sampleRate = hdr.getInt(24).coerceAtLeast(8_000)
            val inFrameBytes = inCh * 2
            val totalPcmBytes = (sourceWav.length() - 44L).coerceAtLeast(0L)
            val totalFrames = totalPcmBytes / inFrameBytes
            if (totalFrames <= 0L) return false

            val outCh = if (downmixToMono && inCh == 2) 1 else inCh
            val outFrameBytes = outCh * 2
            val gainFactor = if (gainDb != 0f) {
                Math.pow(10.0, gainDb.coerceIn(-12f, 18f) / 20.0).toFloat()
            } else 1f

            // Align chunk size to input frame boundary (~64 KB)
            val chunkBytes = (STREAM_BUFFER_BYTES / inFrameBytes) * inFrameBytes
            val inBuf = ByteArray(chunkBytes)

            var startFrame = 0L
            var endFrameExclusive = totalFrames

            if (trimSilence && totalFrames > 16L) {
                var firstActive = -1L
                var lastActive = -1L
                var frameIndex = 0L
                BufferedInputStream(FileInputStream(sourceWav), STREAM_BUFFER_BYTES).use { bis ->
                    skipFully(bis, 44L)
                    while (frameIndex < totalFrames) {
                        val remainingBytes = ((totalFrames - frameIndex) * inFrameBytes)
                            .coerceAtMost(chunkBytes.toLong()).toInt()
                        val read = readAligned(bis, inBuf, remainingBytes, inFrameBytes)
                        if (read <= 0) break
                        val framesInChunk = read / inFrameBytes
                        for (f in 0 until framesInChunk) {
                            val active = isFrameActive(inBuf, f * inFrameBytes, inCh, outCh, gainFactor)
                            if (active) {
                                if (firstActive < 0L) firstActive = frameIndex + f
                                lastActive = frameIndex + f
                            }
                        }
                        frameIndex += framesInChunk
                    }
                }
                if (firstActive in 0L..lastActive) {
                    startFrame = firstActive
                    endFrameExclusive = lastActive + 1L
                }
            }

            val outFrames = endFrameExclusive - startFrame
            val outPcmBytes = outFrames * outFrameBytes
            if (outPcmBytes <= 0L || outPcmBytes > (Int.MAX_VALUE - 36).toLong()) return false

            val outBuf = ByteArray((chunkBytes / inFrameBytes) * outFrameBytes)
            val newHeader = buildWavHeader(outPcmBytes.toInt(), sampleRate, outCh)

            BufferedInputStream(FileInputStream(sourceWav), STREAM_BUFFER_BYTES).use { bis ->
                skipFully(bis, 44L + startFrame * inFrameBytes)
                BufferedOutputStream(FileOutputStream(outFile), STREAM_BUFFER_BYTES).use { bos ->
                    bos.write(newHeader)
                    var framesLeft = outFrames
                    while (framesLeft > 0L) {
                        val toRead = (framesLeft * inFrameBytes)
                            .coerceAtMost(chunkBytes.toLong()).toInt()
                        val read = readAligned(bis, inBuf, toRead, inFrameBytes)
                        if (read <= 0) break
                        val framesInChunk = read / inFrameBytes
                        val outBytes = transformChunk(
                            inBuf = inBuf,
                            frames = framesInChunk,
                            inCh = inCh,
                            outCh = outCh,
                            gainFactor = gainFactor,
                            outBuf = outBuf,
                        )
                        bos.write(outBuf, 0, outBytes)
                        framesLeft -= framesInChunk
                    }
                }
            }

            if (inPlace) {
                if (!outFile.renameTo(targetWav)) {
                    targetWav.delete()
                    if (!outFile.renameTo(targetWav)) return false
                }
            }
            return targetWav.isFile && targetWav.length() > 44L
        } catch (_: Throwable) {
            if (inPlace) outFile.delete()
            return false
        }
    }

    private fun readExact(input: java.io.InputStream, dst: ByteArray, len: Int): Boolean {
        var offset = 0
        while (offset < len) {
            val n = input.read(dst, offset, len - offset)
            if (n < 0) return false
            offset += n
        }
        return true
    }

    private fun readAligned(input: java.io.InputStream, dst: ByteArray, maxBytes: Int, frameBytes: Int): Int {
        var offset = 0
        while (offset < maxBytes) {
            val n = input.read(dst, offset, maxBytes - offset)
            if (n < 0) break
            offset += n
        }
        return (offset / frameBytes) * frameBytes
    }

    private fun skipFully(input: java.io.InputStream, bytes: Long) {
        var left = bytes
        while (left > 0L) {
            val skipped = input.skip(left)
            if (skipped <= 0L) {
                if (input.read() < 0) break
                left--
            } else {
                left -= skipped
            }
        }
    }

    private fun readLittleEndianShort(buf: ByteArray, offset: Int): Int {
        val lo = buf[offset].toInt() and 0xFF
        val hi = buf[offset + 1].toInt()
        return (hi shl 8) or lo
    }

    private fun writeLittleEndianShort(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun applyGain(sample: Int, gainFactor: Float): Int =
        if (gainFactor != 1f) {
            (sample * gainFactor).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        } else {
            sample
        }

    private fun isFrameActive(buf: ByteArray, byteOffset: Int, inCh: Int, outCh: Int, gainFactor: Float): Boolean {
        if (inCh == 2 && outCh == 1) {
            val l = readLittleEndianShort(buf, byteOffset)
            val r = readLittleEndianShort(buf, byteOffset + 2)
            val mixed = applyGain((l + r) / 2, gainFactor)
            return kotlin.math.abs(mixed) >= SILENCE_THRESHOLD
        }
        for (c in 0 until inCh) {
            val s = applyGain(readLittleEndianShort(buf, byteOffset + c * 2), gainFactor)
            if (kotlin.math.abs(s) >= SILENCE_THRESHOLD) return true
        }
        return false
    }

    private fun transformChunk(
        inBuf: ByteArray,
        frames: Int,
        inCh: Int,
        outCh: Int,
        gainFactor: Float,
        outBuf: ByteArray,
    ): Int {
        var inOff = 0
        var outOff = 0
        if (inCh == 2 && outCh == 1) {
            for (f in 0 until frames) {
                val l = readLittleEndianShort(inBuf, inOff)
                val r = readLittleEndianShort(inBuf, inOff + 2)
                val mixed = applyGain((l + r) / 2, gainFactor)
                writeLittleEndianShort(outBuf, outOff, mixed)
                inOff += 4
                outOff += 2
            }
        } else {
            val totalSamples = frames * inCh
            for (i in 0 until totalSamples) {
                val s = applyGain(readLittleEndianShort(inBuf, inOff), gainFactor)
                writeLittleEndianShort(outBuf, outOff, s)
                inOff += 2
                outOff += 2
            }
        }
        return outOff
    }

    /**
     * Transcodes an audio file into an AAC `.m4a` container for compact universal sharing,
     * streaming PCM directly from disk into MediaCodec input buffers.
     */
    fun transcodeToM4a(
        sourceFile: File,
        targetM4a: File,
        bitRate: Int = 96_000,
        gainDb: Float = 0f,
        trimSilence: Boolean = false,
        downmixToMono: Boolean = false
    ): Boolean {
        val tempWav = File(targetM4a.parentFile, "${targetM4a.name}.wav.tmp")
        val tempProcessedWav = File(targetM4a.parentFile, "${targetM4a.name}.proc.wav.tmp")
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            if (!transcodeToWav(sourceFile, tempWav)) return false
            val pcmWav = if (gainDb != 0f || trimSilence || downmixToMono) {
                if (processWavFile(tempWav, tempProcessedWav, gainDb, trimSilence, downmixToMono)) {
                    tempProcessedWav
                } else {
                    tempWav
                }
            } else {
                tempWav
            }
            if (!pcmWav.isFile || pcmWav.length() <= 44L) return false

            BufferedInputStream(FileInputStream(pcmWav), STREAM_BUFFER_BYTES).use { pcmIn ->
                val headerBytes = ByteArray(44)
                if (!readExact(pcmIn, headerBytes, 44)) return false

                val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
                val channels = header.getShort(22).toInt().coerceIn(1, 2)
                val sampleRate = header.getInt(24).coerceAtLeast(8_000)

                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
                }
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                muxer = MediaMuxer(targetM4a.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                var trackIndex = -1
                var muxerStarted = false
                var ptsUs = 0L
                val bytesPerFrame = channels * 2
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var eosTryAgainCount = 0
                var readScratch = ByteArray(16 * 1024)

                while (!sawOutputEos) {
                    if (!sawInputEos) {
                        val inIdx = encoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = encoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val maxToRead = (inBuf.capacity() / bytesPerFrame) * bytesPerFrame
                                if (maxToRead > readScratch.size) {
                                    readScratch = ByteArray(maxToRead)
                                }
                                val readBytes = if (maxToRead > 0) {
                                    readAligned(pcmIn, readScratch, maxToRead, bytesPerFrame)
                                } else 0
                                if (readBytes <= 0) {
                                    encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    inBuf.put(readScratch, 0, readBytes)
                                    encoder.queueInputBuffer(inIdx, 0, readBytes, ptsUs, 0)
                                    ptsUs += (readBytes.toLong() / bytesPerFrame) * 1_000_000L / sampleRate
                                }
                            }
                        }
                    }

                    var outTimeoutUs = 10_000L
                    while (!sawOutputEos) {
                        val outIdx = encoder.dequeueOutputBuffer(info, outTimeoutUs)
                        outTimeoutUs = 0L
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                eosTryAgainCount = 0
                                if (!muxerStarted) {
                                    trackIndex = muxer.addTrack(encoder.outputFormat)
                                    muxer.start()
                                    muxerStarted = true
                                }
                            }
                            outIdx >= 0 -> {
                                eosTryAgainCount = 0
                                val outBuf = encoder.getOutputBuffer(outIdx)
                                if (outBuf != null && muxerStarted && info.size > 0 &&
                                    (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                                ) {
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    muxer.writeSampleData(trackIndex, outBuf, info)
                                }
                                encoder.releaseOutputBuffer(outIdx, false)
                                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    sawOutputEos = true
                                }
                            }
                            outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                                if (sawInputEos && ++eosTryAgainCount >= MAX_EOS_TRY_AGAIN) {
                                    sawOutputEos = true
                                }
                                break
                            }
                            else -> break
                        }
                    }
                }
                if (muxerStarted) {
                    muxer.stop()
                }
            }
            return targetM4a.isFile && targetM4a.length() > 0L
        } catch (_: Throwable) {
            runCatching { targetM4a.delete() }
            return false
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.release() }
            tempWav.delete()
            tempProcessedWav.delete()
        }
    }
}
