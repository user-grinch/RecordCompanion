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

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class OpusHead private constructor(
    val channels: Int,
    val preSkip: Int,
    val inputRate: Int,
) {
    val codecDelayNs: Long
        get() = preSkip.toLong() * 1_000_000_000L / OPUS_RATE

    companion object {
        const val MIN_SIZE = 19
        private const val OPUS_RATE = 48_000

        fun parse(bytes: ByteArray): OpusHead {
            require(bytes.size >= MIN_SIZE && String(bytes, 0, 8, Charsets.US_ASCII) == "OpusHead") {
                "not an OpusHead: ${bytes.size} bytes"
            }
            val head = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return OpusHead(
                channels = head.get(9).toInt() and 0xff,
                preSkip = head.getShort(10).toInt() and 0xffff,
                inputRate = head.getInt(12),
            )
        }
    }
}
