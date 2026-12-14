package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.permissions.WorkMode
import org.junit.Assert.*
import org.junit.Test

class LegacyRateReleaseTest {
    @Test fun autoRestoresTheOriginalPolicyWithoutOverwritingExternalChanges() {
        val original = LegacyRateSnapshot("none", "0.0", "90.0")
        val applied = LegacyRateSnapshot("1080,2400,120", "120", "120")
        val reported = LegacyRateSnapshot("1080,2400,120.0", "120.0", "120.0")
        assertTrue(applied.matches(reported))
        assertEquals(original, reported.release(applied, original))
        assertEquals(original.copy(peak = "60.0"), reported.copy(peak = "60.0").release(applied, original))
        assertEquals(original.copy(mode = "1080,2400,60"), reported.copy(mode = "1080,2400,60").release(applied, original))
    }

    @Test fun policyTransportRejectsUncheckedArgumentsAndOnlyKnownModesLoad() {
        val before = LegacyRateSnapshot("none", "null", "90")
        val desired = LegacyRateSnapshot("1080,2400,120", "120", "120")
        assertNotNull(LegacyRateReleaseCommand(before, desired).arguments())
        assertNull(LegacyRateReleaseCommand(before, desired.copy(mode = "1080,2400,120; id")).arguments())
        assertNull(LegacyRateSnapshot.parse("none|NaN|120"))
        assertEquals(listOf("Root", "Adb", "Normal"), WorkMode.entries.map { it.name })
    }
}
