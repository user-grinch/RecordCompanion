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

package com.grinch.rivorecorder.system

import android.os.Build
import androidx.annotation.StringRes
import com.grinch.rivorecorder.R

enum class DeviceSkin(
    /** Where the phone's settings list the developer options. */
    @param:StringRes val developerOptionsHintRes: Int,
) {
    SAMSUNG(R.string.setup_dev_options_in_main_list),
    XIAOMI(R.string.setup_dev_options_under_additional),
    OPLUS(R.string.setup_dev_options_under_additional),
    HONOR(R.string.setup_dev_options_under_system_updates),
    HUAWEI(R.string.setup_dev_options_under_system_updates),
    STOCK(R.string.setup_dev_options_under_system),
    UNKNOWN(R.string.setup_dev_options_under_system);

    companion object {
        private val CUSTOM_ROMS = listOf(
            "lineage", "aosp", "calyx", "graphene", "omni", "crdroid", "havoc",
            "evolution", "pixelexperience", "resurrection", "arrow", "derpfest",
            "paranoid", "aokp", "microg", "iode", "divest", "e-os", "e_os",
        )

        fun current(): DeviceSkin = of(
            Build.MANUFACTURER,
            Build.BRAND,
            listOf(Build.DISPLAY, Build.PRODUCT, Build.ID, Build.FINGERPRINT)
                .joinToString(" "),
        )

        internal fun of(
            manufacturer: String?,
            brand: String?,
            rom: String? = null,
        ): DeviceSkin {
            val id = "$manufacturer $brand".lowercase()
            val build = rom.orEmpty().lowercase()
            if (CUSTOM_ROMS.any { build.contains(it) }) return STOCK
            return when {
                id.contains("samsung") -> SAMSUNG
                id.contains("xiaomi") || id.contains("redmi") || id.contains("poco") -> XIAOMI
                id.contains("oppo") || id.contains("oneplus") || id.contains("realme") -> OPLUS
                id.contains("honor") -> HONOR
                id.contains("huawei") -> HUAWEI
                id.contains("google") || id.contains("pixel") || id.contains("sony") ||
                    id.contains("motorola") || id.contains("nothing") || id.contains("vivo") ||
                    id.contains("iqoo") || id.contains("lenovo") || id.contains("asus") ||
                    id.contains("zte") || id.contains("nubia") || id.contains("tecno") ||
                    id.contains("infinix") || id.contains("itel") -> STOCK
                else -> UNKNOWN
            }
        }
    }
}
