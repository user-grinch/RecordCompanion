/*
 * Copyright (c) 2026 jemcik
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.grinch.rivorecorder.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

interface OggSink {
    val packets: Long
    val durationSeconds: Double
    fun write(data: ByteArray, pts: Long)
    fun finish(): Boolean
}

class OpusOggWriter(
    fd: FileDescriptor,
    opusHead: ByteArray,
) : AutoCloseable, OggSink {

    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
    private val bufferInfo = MediaCodec.BufferInfo()
    private val track: Int
    private var started = false

    override var packets: Long = 0L
        private set

    init {
        try {
            val head = OpusHead.parse(opusHead)
            Log.i(TAG, "ogg: channels=${head.channels} preSkip=${head.preSkip} rate=${head.inputRate} delay=${head.codecDelayNs}ns")

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, head.channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(opusHead))
            format.setByteBuffer("csd-1", littleEndianLong(head.codecDelayNs))
            format.setByteBuffer("csd-2", littleEndianLong(SEEK_PRE_ROLL_NS))

            track = muxer.addTrack(format)
            muxer.start()
            started = true
        } catch (t: Throwable) {
            runCatching { muxer.release() }
            throw t
        }
    }

    override fun write(data: ByteArray, @Suppress("UNUSED_PARAMETER") pts: Long) {
        if (!started) return

        val ptsUs = packets * FRAME_US
        bufferInfo.set(0, data.size, ptsUs, 0)
        muxer.writeSampleData(track, ByteBuffer.wrap(data), bufferInfo)
        packets++
    }

    override val durationSeconds: Double
        get() = packets * FRAME_US / 1_000_000.0

    override fun close() {
        if (!finish()) throw java.io.IOException("Could not finalize Ogg recording")
    }

    override fun finish(): Boolean {
        if (!started) {
            runCatching { muxer.release() }
            return true
        }
        started = false
        return try {
            if (packets > 0) {
                muxer.stop()
            } else {
                Log.w(TAG, "ogg: no packets written, nothing to finalise")
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "ogg: could not finalise", t)
            false
        } finally {
            runCatching { muxer.release() }
        }
    }

    private companion object {
        const val TAG = "RivoRecorder"
        const val SAMPLE_RATE = 48_000
        const val SEEK_PRE_ROLL_NS = 80_000_000L
        const val FRAME_US = 20_000L

        fun littleEndianLong(value: Long): ByteBuffer =
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).apply { flip() }
    }
}
