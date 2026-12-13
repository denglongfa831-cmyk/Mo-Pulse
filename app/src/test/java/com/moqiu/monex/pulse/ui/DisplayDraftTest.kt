package com.moqiu.monex.pulse.ui

import android.view.Surface
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.OriginalDisplay
import com.moqiu.monex.pulse.device.Reported
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.domain.ScreenMode
import org.junit.Assert.*
import org.junit.Test

class DisplayDraftTest {
    private val size = PixelSize(1080, 2376)
    private val device = DisplaySnapshot(
        logicalSize = Reported(size), logicalDpi = Reported(420), physicalSize = Reported(size),
    )
    private val original = OriginalDisplay(Reported(size), Reported(420))

    @Test fun changingDensityDoesNotWriteDimensionsOrRefresh() {
        val draft = DisplayDraft().apply { manualDpi = 400 }
        val changed = draft.targets(device, original).change
        assertEquals(Change.Set(400), changed.dpi)
        assertEquals(Change.Unchanged, changed.size)
        assertEquals(listOf("-", "400", "-", "-"), changed.arguments())
    }

    @Test fun unchangedValuesAreSkippedInLandscape() {
        val rotated = device.copy(logicalSize = Reported(PixelSize(size.height, size.width)), rotation = Surface.ROTATION_90)
        val draft = DisplayDraft().apply {
            custom = size
            manualDpi = 420
        }
        assertTrue(draft.targets(rotated, original).change.isEmpty)
    }

    @Test fun automaticMatchExplicitlyAddsDensityAndManualDraftSurvivesSwitch() {
        val draft = DisplayDraft().apply {
            manualDpi = 400
            preset = SizePreset.P720
            autoDpi = true
        }
        val change = draft.targets(device, original).change
        assertEquals(Change.Set(PixelSize(720, 1584)), change.size)
        assertEquals(Change.Set(280), change.dpi)
        draft.autoDpi = false
        assertEquals(Change.Set(400), draft.targets(device, original).change.dpi)
    }

    @Test fun presentationGroupsRatesButKeepsActualFloat() {
        val rates = supportedRates(listOf(ScreenMode(size, 120.00001f), ScreenMode(size, 120.00002f), ScreenMode(size, 59.94f)))
        assertEquals(listOf(59.94f, 120.00001f), rates)
    }

    @Test fun densitySliderUsesTargetWidthAndDeviceReference() {
        val smaller = densitySliderRange(device, PixelSize(720, 1584), 280)!!
        val wider = densitySliderRange(device, size, 420)!!
        assertTrue(smaller.last < wider.last)
        assertTrue(smaller.first.validDensity() && wider.last.validDensity())
        assertTrue(280 in smaller)
    }
}
