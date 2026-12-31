package com.grinch.rivorecorder.system

import com.grinch.rivorecorder.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoStartMappingTest {
    @Test
    fun knownManagersMapToLocalizedLabels() {
        assertEquals(R.string.autostart_label_huawei, AutoStart.labelResFor("com.huawei.systemmanager"))
        assertEquals(R.string.autostart_label_huawei, AutoStart.labelResFor("com.hihonor.systemmanager"))
        assertEquals(R.string.oem_autostart_title, AutoStart.labelResFor("com.miui.securitycenter"))
        assertEquals(R.string.oem_battery_title, AutoStart.labelResFor("com.samsung.android.lool"))
        assertNull(AutoStart.labelResFor("com.example.unknown"))
        assertNull(AutoStart.labelResFor(null))
    }

    @Test
    fun protectActivityWinsOverPackageRule() {
        assertEquals(
            R.string.autostart_instr_protect,
            AutoStart.instructionResFor("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        )
        assertEquals(R.string.autostart_instr_huawei, AutoStart.instructionResFor("com.huawei.systemmanager", "x.StartupNormalAppListActivity"))
        assertEquals(R.string.autostart_instr_switch, AutoStart.instructionResFor("com.oppo.safe", null))
        assertEquals(R.string.autostart_instr_samsung, AutoStart.instructionResFor("com.samsung.android.lool", null))
        assertEquals(R.string.autostart_instr_generic, AutoStart.instructionResFor(null, null))
    }
}
