package com.moqiu.monex.pulse.monitor

import org.junit.Assert.*
import org.junit.Test

class CaptureIsolationTest {
    private val own = "com.moqiu.monex.pulse"
    private val game = "com.tencent.tmgp.dfm"
    private val other = "com.tencent.tmgp.sgame"
    private val chat = "com.tencent.mm"
    private val home = "vendor.home"
    private val second = 1_000_000_000L

    private fun view(pkg: String, activity: String = ".Main", windows: List<String> = emptyList()) =
        foregroundSnapshot("mCurrentFocus=Window{a u0 $pkg/$activity}", windows)

    private fun sample(pkg: String, at: Long, watts: Double = 4.0) = MonitorSample(
        "monitor", at, view(pkg).focused, pkg, "$pkg/.Main", "test",
        50.0, listOf(20f), emptyList(), false, "", watts, PowerDirection.Discharging, 35.0, "test", "",
        frameTimestampsNs = listOf(at), frameElapsedOffsetNs = 0, powerAtNs = at,
    )

    @Test fun liveFollowsThreeAppsWhileCaptureNeverRepins() {
        var pin: ForegroundApp? = null
        val timeline = SamplingTimeline()
        val live = MonitorContinuity()
        val accepted = mutableListOf<Double>()
        val packages = listOf(game, other, chat, game)
        for ((i, pkg) in packages.withIndex()) {
            val view = view(pkg, if (i == 3) ".Rebuilt" else ".Main")
            val decision = view.decide(pin, own, home, true)
            pin = decision.pinned
            assertEquals(game, pin?.packageName)
            assertEquals(if (pkg == game) SamplingState.Clear else SamplingState.Interference, decision.state)
            val at = second * (i + 1)
            timeline.add(SamplingMark(at, decision.state))
            val app = view.live(own)
            val fps = listOf(60.0, 120.0, 30.0, 48.0)[i]
            live.frames(FramePulse(target = app), at)
            assertNull(live.visible(at).first.stats.liveFps)
            live.frames(FramePulse(target = app, stats = FrameStats(liveFps = fps)), at + 1)
            assertEquals(pkg, live.visible(at + 1).first.target?.packageName)
            assertEquals(fps, live.visible(at + 1).first.stats.liveFps!!, 0.0)
            val reading = sample(pkg, at + second / 2, if (pkg == game) 4.0 else 12.0)
                .copy(frameIntervalsMs = listOf((1000 / fps).toFloat()))
            val result = timeline.filterSample(pin?.packageName, reading)
            if (result.batteryMask and MASK_WATTS == 0) assertEquals(4.0, reading.watts!!, 0.0)
            assertEquals(pkg == game, result.batteryMask and MASK_WATTS == 0)
            result.validFps?.let(accepted::add)
            if (pkg != game) assertNull(result.rawFps)
        }
        assertArrayEquals(doubleArrayOf(60.0, 48.0), accepted.toDoubleArray(), .001)
        val bands = timeline.bands(second, 5 * second)
        assertEquals(2.0, bands.filter { it.state == SamplingState.Clear }.sumOf { it.to - it.from }, .0001)
        assertEquals(2.0, bands.filter { it.state == SamplingState.Interference }.sumOf { it.to - it.from }, .0001)
    }

    @Test fun startupUsesActivityBehindShadeAndWaitsForExternalFocusInApp() {
        val shade = foregroundSnapshot("""
            mCurrentFocus=Window{1 u0 com.android.systemui/.NotificationShade}
            mFocusedApp=ActivityRecord{2 u0 $game/.Play t2}
        """.trimIndent(), emptyList())
        assertEquals(game, shade.live(own)?.packageName)
        assertEquals(game, shade.candidate(own, home, true)?.packageName)
        assertNull(shade.candidate(own, home, false))
        assertEquals(SamplingState.Interference, shade.classify(game, own))
        for (pkg in listOf(own, home, "com.android.launcher3", "com.android.systemui", "android")) {
            assertNull(view(pkg, ".MainActivity").decide(null, own, home, false).pinned)
        }
        val quick = foregroundSnapshot("mCurrentFocus=Window{1 u0 MoPulse Quick}\nmFocusedApp=ActivityRecord{2 u0 $game/.Play t2}", emptyList())
        assertEquals(game, quick.candidate(own, home, true)?.packageName)
        assertEquals(SamplingState.Clear, quick.classify(game, own))
        for (title in listOf("MoPulse Quick", "MoPulse · Mini")) {
            assertEquals(SamplingState.Clear, view(game, windows = listOf("Window{1 u0 $title} freeform")).classify(game, own))
        }
        assertNull(view(game).copy(focusKnown = false).candidate(own, home, false))
    }

    @Test fun visibleWindowsAndMissingEvidenceAreIndependentOfFrameRate() {
        val overlay = view(game, windows = listOf("Window{1 u0 $chat/.Main} freeform"))
        assertEquals(SamplingState.Interference, overlay.classify(game, own))
        assertEquals(SamplingState.Interference, view(other).classify(game, own))
        assertEquals(SamplingState.Interference, view(game, windows = listOf("Window{1 u0 ControlCenter} onscreen=true")).classify(game, own))
        assertEquals(SamplingState.Uncertain, view(game).copy(windowsKnown = false).classify(game, own))
        assertEquals(SamplingState.Clear, view(game, windows = listOf("Window{1 u0 $own/.Hud} freeform")).classify(game, own))
    }

    @Test fun longStallSurvivesButBoundariesAndForeignDataCannotEnterAnyAverage() {
        val t = SamplingTimeline()
        t.add(SamplingMark(0, SamplingState.Uncertain))
        t.add(SamplingMark(second, SamplingState.Clear))
        t.add(SamplingMark(5 * second, SamplingState.Interference))
        t.add(SamplingMark(6 * second, SamplingState.Clear))
        val batch = sample(game, 7 * second).copy(
            frameIntervalsMs = listOf(3000f, 2200f, 20f),
            frameTimestampsNs = listOf(4 * second, 6 * second + 200_000_000L, 7 * second),
            stutters = listOf(StutterEvent(4 * second, 3000f, 50f), StutterEvent(6 * second + 200_000_000L, 2200f, 50f)),
        )
        val result = t.filterSample(game, batch)
        assertArrayEquals(intArrayOf(0, 2, 0), result.intervals)
        assertEquals(2000.0 / 3020, result.validFps!!, 1e-9)
        assertEquals(1, result.stutters)
        val counted = batch.copy(frameIntervalsMs = emptyList(), frameTimestampsNs = emptyList(),
            frameWindowStartNs = 4 * second, countedWindowNs = 3 * second)
        assertNull(t.filterSample(game, counted).validFps)
        assertNull(t.filterSample(game, sample(chat, 7 * second)).validFps)
        for (s in listOf(sample(other, 7 * second), sample(game, second / 2), sample(game, 5 * second),
            batch.copy(powerStartNs = 4 * second), batch.copy(voltageAtNs = 5 * second),
            batch.copy(currentAtNs = 5 * second), batch.copy(powerAtNs = 5 * second))) {
            assertTrue(t.filterSample(game, s).batteryMask and MASK_WATTS != 0)
        }
    }

    @Test fun lateSwitchClosesAtLastConfirmedInstantAndStopNeverConfirmsTail() {
        val gate = CaptureGate(0)
        val t = SamplingTimeline()
        t.add(SamplingMark(0, SamplingState.Uncertain))
        fun check(at: Long, state: SamplingState) = gate.observe(at, state).forEach { t.add(it) }
        check(second, SamplingState.Clear)
        check(2 * second, SamplingState.Clear)
        check(3 * second, SamplingState.Interference)
        check(4 * second, SamplingState.Clear)
        check(5 * second, SamplingState.Clear)
        t.add(gate.close()!!)
        assertEquals(0, t.mask(second, 2 * second))
        assertEquals(1, t.mask(2 * second + 1, 3 * second))
        assertEquals(2, t.mask(2 * second, 5 * second))
        assertEquals(1, t.mask(5 * second + 1, 6 * second))
    }

    @Test fun rebuiltLayersRequireUnambiguousOwnership() {
        val app = view(game).focused!!
        val good = "SurfaceView[$game/.Main](BLAST)#42"
        val foreign = "SurfaceView[$other/.Main] $game (BLAST)#43"
        assertEquals(listOf(good), renderLayerGroups("$foreign\n$good", app).flatten())
        val layer = "SurfaceView[unnamed]"
        fun dump(pkg: String, frames: Long) = parseTimeStats("layerName = $layer\npackageName = $pkg\ntotalFrames = $frames")
        assertTrue(timeStatsDeltas(dump(other, 10), dump(game, 30), second, app).isEmpty())
    }

    @Test fun noBatteryInterpolationAcrossShortPausesOrReconnects() {
        val gate = CaptureGate(0)
        val timeline = SamplingTimeline()
        fun observe(at: Long, state: SamplingState) = gate.observe(at, state).forEach { timeline.add(it) }
        observe(second, SamplingState.Clear)
        observe(second * 2, SamplingState.Clear)
        observe(second * 2 + 10, SamplingState.Interference)
        observe(second * 2 + 20, SamplingState.Clear)
        observe(second * 3, SamplingState.Clear)
        assertEquals(2, timeline.mask(2 * second, 3 * second))
        observe(second * 9, SamplingState.Clear)
        assertEquals(1, timeline.mask(4 * second, 8 * second))
        assertEquals(0, timeline.mask(9 * second, 9 * second + 1))
    }

    @Test fun hwuiAnchorKeepsAnObservedLongFrame() {
        val start = second
        val end = 22 * second
        val times = uiPresentTimes("Window: $game/.Main\nFlags,DisplayPresentTime\n0,$start\n0,$end",
            view(game).focused!!, end, start)
        assertEquals(listOf(start, end), times)
    }

    @Test fun preStartFramesAndPowerWindowsDoNotEnterReport() {
        val start = 15 * second
        val timeline = SamplingTimeline()
        timeline.add(SamplingMark(start, SamplingState.Uncertain))
        timeline.add(SamplingMark(start + 1, SamplingState.Clear))
        val mixed = sample(game, start + second).copy(
            frameIntervalsMs = listOf(200f, 20f),
            frameTimestampsNs = listOf(start + second / 10, start + second),
            powerStartNs = start - second,
        )
        val result = timeline.filterSample(game, mixed)
        assertArrayEquals(intArrayOf(2, 0), result.intervals)
        assertEquals(50.0, result.validFps!!, .001)
        assertTrue(result.batteryMask and MASK_WATTS != 0)
    }
}
