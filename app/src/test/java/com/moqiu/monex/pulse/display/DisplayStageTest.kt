package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.device.DefaultPanel
import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.domain.ScreenMode
import com.moqiu.monex.pulse.permissions.GuardCommand
import com.moqiu.monex.pulse.permissions.GuardOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayStageTest {
    @Test fun portraitAndLandscapePreserveNaturalAspect() {
        assertEquals(PixelSize(720, 1584), SizePreset.P720.size(PixelSize(1080, 2376)))
        assertEquals(PixelSize(1584, 720), SizePreset.P720.size(PixelSize(2376, 1080)))
        assertEquals(PixelSize(1620, 1080), SizePreset.P1080.size(PixelSize(2400, 1600)))
        assertEquals(PixelSize(2160, 4752), SizePreset.K4.size(PixelSize(1080, 2376)))
    }

    @Test fun densityUsesShortEdgeInEitherOrientation() {
        val base = PixelSize(1080, 2376)
        assertEquals(280, matchedDpi(420, base, PixelSize(720, 1584)))
        assertEquals(280, matchedDpi(420, base, PixelSize(1584, 720)))
        assertFalse(aspectChanged(base, PixelSize(720, 1584)))
    }

    @Test fun ratesRespectPhysicalResolutionAndNumericalDuplicates() {
        val a = PixelSize(1080, 2376)
        val b = PixelSize(1440, 3168)
        val modes = listOf(ScreenMode(a, 60f), ScreenMode(a, 60.000004f), ScreenMode(a, 100f),
            ScreenMode(b, 75f), ScreenMode(b, 180f), ScreenMode(b, Float.NaN))
        assertEquals(listOf(60f, 100f), supportedRates(modes, a))
        assertEquals(supportedRates(modes, a), eligibleRates(DefaultPanel(a, 60f, modes)))
        assertEquals(supportedRates(modes, b), eligibleRates(DefaultPanel(b, 75f, modes)))
        assertEquals(emptyList<Float>(), eligibleRates(DefaultPanel(null, null, modes)))
        assertEquals(listOf(75f, 180f), supportedRates(modes, b))
        assertEquals(listOf(60f, 75f, 100f, 180f), supportedRates(modes))
    }

    @Test fun guardAllowsTypedChangesAndRejectsMalformedTargets() {
        val token = "a".repeat(32)
        val change = DisplayChange(Change.Set(PixelSize(720, 1584)), Change.Reset)
        assertEquals(listOf("720x1584", "reset", "-", "-"), change.arguments())
        assertNotNull(GuardCommand(GuardOperation.Prepare, token, change.arguments()).checkedArguments())
        assertNull(GuardCommand(GuardOperation.Prepare, token, listOf("720x1584;id", "280", "-", "-")).checkedArguments())
        assertNull(GuardCommand(GuardOperation.Prepare, token, listOf("-","71","-","-")).checkedArguments())
        assertNull(GuardCommand(GuardOperation.Prepare, token, listOf("-","280","120","60")).checkedArguments())
        assertNull(GuardCommand(GuardOperation.Prepare, token, listOf("-", "280", "120", "120")).checkedArguments())
        assertNull(GuardCommand(GuardOperation.Prepare, "unsafe/../../token", change.arguments()).checkedArguments())
    }
}
