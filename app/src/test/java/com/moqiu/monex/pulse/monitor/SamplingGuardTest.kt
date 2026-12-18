package com.moqiu.monex.pulse.monitor

import org.junit.Assert.*
import org.junit.Test

class SamplingGuardTest {
    private fun state(title: String, vararg visible: String) =
        foregroundSnapshot("mCurrentFocus=Window{12 u0 $title}", visible.toList()).classify("app.game", "app.pulse")

    @Test fun externalEvidence() {
        for (title in listOf("NotificationShade", "ControlCenter", "GameSidebar", "sys.home/.Launcher",
            "app.chat/.Main", "sys.home/.RecentsActivity"))
            assertEquals(SamplingState.Interference, state(title))
        assertEquals(SamplingState.Interference, state("app.game/.Play", "Window{12 u0 app.chat/.Chat} freeform"))
        assertEquals(SamplingState.Clear, state("app.game/.Play", "Window{12 u0 app.pulse/.Hud} freeform"))
        assertEquals(SamplingState.Uncertain, state("app.pulse/.Hud"))
        assertEquals(SamplingState.Uncertain, state("null"))
    }

    @Test fun boundaryAndUnknown() {
        val t = SamplingTimeline()
        t.add(SamplingMark(1, SamplingState.Uncertain))
        t.add(SamplingMark(10, SamplingState.Interference))
        assertFalse(t.add(SamplingMark(15, SamplingState.Interference)))
        t.add(SamplingMark(20, SamplingState.Clear))
        assertEquals(0, t.mask(1, 10))
        assertEquals(1, t.mask(10, 20))
        assertEquals(2, t.mask(9, 11))
        assertEquals(2, t.mask(15, 22))
        assertEquals(2, t.mask(1, 30))
        assertEquals(0, t.mask(20, 30))
        assertEquals(10e-9, t.bands(1, 30)[1].to - t.bands(1, 30)[1].from, 1e-15)
    }

    @Test fun longStallAndMissingRead() {
        val frames = FrameAccumulator()
        frames.addWindow(listOf(1L, 3_000_000_001L))
        assertEquals(3000f, frames.tick().second.intervalsMs.single())
        assertNull(frames.tick().first.liveFps)
    }

    @Test fun secondaryDisplayIgnoresPrimaryOverlay() {
        val snapshot = foregroundSnapshot("""
            mTopFocusedDisplayId=2
            Display #0:
              mCurrentFocus=Window{1 u0 NotificationShade}
            Display #2:
              mCurrentFocus=Window{2 u0 app.game/.Play}
        """.trimIndent(), listOf("Window{3 u0 app.chat/.Chat} freeform"))
        assertEquals(SamplingState.Clear, snapshot.classify("app.game", "app.pulse"))
    }

    @Test fun visiblePanelAndAppAreDistinctFromPassiveHud() {
        assertEquals(SamplingState.Interference, state("app.game/.Play", "Window{1 u0 GameToolbox} onscreen=true"))
        assertEquals(SamplingState.Clear, state("app.game/.Play", "Window{1 u0 GameSidebarHandle}"))
        assertEquals(SamplingState.Interference, state("app.pulse/.MainActivity"))
        assertEquals(SamplingState.Uncertain, state("app.pulse/.Overlay"))
    }

    @Test fun latencyAnchorSurvivesLoading() {
        val ring = "16666666\n0 1000000000 0\n0 21000000000 0"
        val times = presentTimes(ring, 21_000_000_000L, 1_000_000_000L)
        assertEquals(listOf(1_000_000_000L, 21_000_000_000L), times)
    }

    @Test fun visibleWindowQueryHasNoCallerArguments() {
        val op = com.moqiu.monex.pulse.permissions.MonitorRead.VisibleWindows
        assertNull(op.arguments("app.game"))
        assertTrue(op.arguments("")!!.any { "window visible" in it })
    }
}
