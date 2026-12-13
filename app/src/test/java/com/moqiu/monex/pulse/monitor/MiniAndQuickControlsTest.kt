package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.permissions.ProfessionalChecks
import org.junit.Assert.*
import org.junit.Test

class MiniAndQuickControlsTest {
    @Test fun miniatureHasOnlyItsSupportedIndicatorsAndKeepsTextOnlyDefaults() {
        val d = HudPreset.Mini.defaults()
        assertEquals(9, d.font)
        assertEquals(0, d.opacity)
        assertEquals(-1, d.textColor)
        assertTrue(d.locked && d.passThrough)
        assertEquals(MiniAnchor.Center, d.miniPortrait.anchor)
        assertEquals(MiniAnchor.Center, d.miniLandscape.anchor)
        val repaired = normalized(HudPreset.Mini, d.copy(font = 100, locked = false, charts = setOf(HudChart.Power),
            recordControl = true, enabled = setOf(OverlayMetric.FrameTime, OverlayMetric.RefreshRate)))
        assertEquals(14, repaired.font)
        assertEquals(listOf(OverlayMetric.RefreshRate), repaired.visible)
        assertFalse(repaired.recordControl)
        assertFalse(repaired.passThrough)
        assertTrue(repaired.charts.isEmpty())
    }

    @Test fun miniOffsetsRespectSafeBoundsAndAreIndependentInEachOrientation() {
        val d = HudPreset.Mini.defaults()
        val moved = normalized(HudPreset.Mini, d.withMiniPosition(true, MiniPosition(MiniAnchor.Right, -20, 8)))
        assertEquals(MiniPosition(), moved.miniPortrait)
        assertEquals(180 to 16, miniCoordinates(moved.miniLandscape, 220, 30, 2f))
        assertEquals(0 to 20, miniCoordinates(MiniPosition(MiniAnchor.Left, -50, 99), 200, 20, 1f))
        assertEquals(100 to 0, miniCoordinates(d.miniPortrait, 200, 100, 1f))
    }

    @Test fun actualRefreshAndFpsStaySeparateAndMissingDataRemainsMissing() {
        val d = HudPreset.Mini.defaults()
        val live = MonitorState(refreshHz = 90f, frames = FramePulse(stats = FrameStats(liveFps = 45.5)))
        assertEquals("刷新" to "90 Hz", OverlayMetric.RefreshRate.formatted(live, d))
        assertEquals("FPS" to "45.5", OverlayMetric.Fps.formatted(live, d))
        assertTrue(OverlayMetric.RefreshRate.formatted(MonitorState(), d).second.startsWith("—"))
        val idle = quickNotice(MonitorState(), CaptureState())
        assertEquals("MoPulse", idle.title)
        assertTrue(idle.text.contains("快捷控制"))
        val capture = quickNotice(live.copy(id = "session"), CaptureState(session = "record", seconds = 65))
        assertTrue(capture.recording)
        assertTrue(capture.text.contains("记录中 · 01:05"))
        assertFalse(capture.text.contains("FPS"))
        assertFalse(quickNotice(live, CaptureState()).recording)
    }

    @Test fun trueSystemFailuresCannotBeOverriddenByManualVendorConfirmation() {
        val ready = ProfessionalChecks(overlay = true, notifications = true, channelBlocked = false,
            batteryExempt = true, vendorReviewRequired = true, vendorReviewed = true, confirmed = true)
        assertTrue(ready.allows(rootVerified = true))
        assertFalse(ready.allows(rootVerified = false))
        assertFalse(ready.copy(overlay = false).allows(true))
        assertFalse(ready.copy(channelBlocked = true).allows(true))
        assertFalse(ready.copy(notifications = false).allows(true))
        assertFalse(ready.copy(batteryExempt = false).allows(true))
        assertFalse(ready.copy(confirmed = false).allows(true))
        assertFalse(ready.copy(vendorReviewed = false).allows(true))
        assertTrue(ready.copy(vendorReviewRequired = false, vendorReviewed = false).allows(true))
        assertTrue(ready.copy(backgroundRestricted = true).allows(true))
    }

}
