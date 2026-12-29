package com.moqiu.monex.pulse.monitor

import org.junit.Assert.*
import org.junit.Test

class HudProfilesTest {
    @Test fun elevenPresetsHaveDistinctPracticalDefaults() {
        assertEquals(11, HudPreset.entries.size)
        val signatures = HudPreset.entries.map { it.defaults() }
            .map { listOf(it.layout, it.visible, it.charts, it.recordControl) }
        assertEquals(11, signatures.distinct().size)
        assertEquals(setOf(HudChart.Frames, HudChart.Power), HudPreset.Trends.defaults().charts)
        assertEquals(setOf(HudChart.FrameTime), HudPreset.Pacing.defaults().charts)
        assertTrue(HudPreset.Recorder.defaults().recordControl)
    }

    @Test fun invalidControlsCannotRemoveAllMetricsOrMakeUnlockedWindowUntouchable() {
        val repaired = normalized(HudPreset.Recorder, OverlayOptions(enabled = emptySet(), order = emptyList(),
            passThrough = true, locked = false, recordControl = false, width = Int.MAX_VALUE, landY = Float.NaN))
        assertEquals(listOf(OverlayMetric.Fps), repaired.visible)
        assertFalse(repaired.passThrough)
        assertTrue(repaired.recordControl)
        assertEquals(380, repaired.width)
        assertEquals(HudPreset.Recorder.defaults().landY, repaired.landY)
    }

    @Test fun placementUpdatesOnlyCurrentOrientationAndNormalizesSavedCoordinates() {
        val portrait = HudPreset.Numbers.defaults()
        val moved = normalized(HudPreset.Numbers, portrait.withPosition(true, 1.5f, -.3f))
        assertEquals(portrait.position(false), moved.position(false))
        assertEquals(1f to 0f, moved.position(true))
    }

    @Test fun combinedOpacityStaysUnderAndroidLimitThroughElevenOverlappingWindows() {
        for (count in 1..11) {
            val alpha = passThroughOpacity(.8f, count).toDouble()
            val combined = 1.0 - Math.pow(1.0 - alpha, count.toDouble())
            assertTrue("count=$count combined=$combined", combined < .8 && alpha > 0)
        }
    }

    @Test fun namesValuesAndUnitsCanBeControlledIndependently() {
        val state = MonitorState(frames = FramePulse(stats = FrameStats(liveFps = 57.2)))
        val options = HudPreset.Fps.defaults()
        assertEquals("" to "57.2 FPS", OverlayMetric.Fps.formatted(state, options.copy(names = false)))
        assertEquals("FPS" to "57.2", OverlayMetric.Fps.formatted(state, options.copy(units = false)))
        assertEquals("" to "FPS", OverlayMetric.Fps.formatted(state, options.copy(values = false, names = false)))
        assertEquals("FPS" to "—", OverlayMetric.Fps.formatted(MonitorState(), options))
    }
}
