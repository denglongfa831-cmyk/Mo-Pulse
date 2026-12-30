package com.moqiu.monex.pulse.ui

import com.moqiu.monex.pulse.monitor.*
import org.junit.Assert.*
import org.junit.Test

class HardwarePanelTest {
    @Test fun adbWithoutGpuExpandsCpu() {
        val adb = mapOf(Source.Cpu to Support.Yes, Source.Clock to Support.Yes,
            Source.Gpu to Support.No, Source.GpuClock to Support.Checking, Source.GpuTemp to Support.No)
        assertFalse(adb.showGpu())
        assertTrue((adb + (Source.GpuClock to Support.Yes)).showGpu())
        assertTrue((adb + (Source.GpuClock to Support.Missing)).showGpu())
    }

    @Test fun rootMissingAndRevokedAreDifferent() {
        for (source in listOf(Source.Gpu, Source.GpuClock, Source.GpuTemp)) {
            assertTrue(mapOf(source to Support.Missing).showGpu())
            assertFalse(mapOf(source to Support.Lost).showGpu())
        }
        assertFalse(mapOf(Source.CpuTemp to Support.No).available(Source.CpuTemp))
    }
}
