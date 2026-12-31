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

import java.io.DataInputStream
import java.net.Socket

class AudioStream(private val socket: Socket) : AutoCloseable {

    private val input: DataInputStream = DataInputStream(socket.getInputStream().buffered())

    val codecId: String = ByteArray(4)
        .also { input.readFully(it) }
        .toString(Charsets.US_ASCII)
        .trim { it <= ' ' || it == ' ' }

    data class Packet(
        val pts: Long,
        val isConfig: Boolean,
        val isKeyFrame: Boolean,
        val data: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Packet && pts == other.pts && data.contentEquals(other.data))

        override fun hashCode(): Int = 31 * pts.hashCode() + data.contentHashCode()
    }

    fun readPacket(): Packet? {
        // EOF is an end marker only at a packet boundary. Once a byte has
        // arrived, a short header or payload must abort collection.
        val first = input.read()
        if (first == -1) return null
        var raw = first.toLong()
        repeat(7) { raw = (raw shl 8) or input.readUnsignedByte().toLong() }
        val length = input.readInt()
        if (length < 0 || length > MAX_PACKET) {
            error("implausible packet length $length; the stream is out of sync")
        }
        val data = ByteArray(length)
        input.readFully(data)
        return Packet(
            pts = raw and PTS_MASK,
            isConfig = raw and FLAG_CONFIG != 0L,
            isKeyFrame = raw and FLAG_KEY_FRAME != 0L,
            data = data,
        )
    }

    override fun close() {
        runCatching { input.close() }
        runCatching { socket.close() }
    }

    private companion object {
        const val FLAG_SESSION = 1L shl 63
        const val FLAG_CONFIG = 1L shl 62
        const val FLAG_KEY_FRAME = 1L shl 61
        const val PTS_MASK = (FLAG_SESSION or FLAG_CONFIG or FLAG_KEY_FRAME).inv()
        const val MAX_PACKET = 1 shl 20
    }
}
