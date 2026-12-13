package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.permissions.MonitorRead
import org.junit.Assert.*
import org.junit.Test

class FpsRefitTest {
    private val game = ForegroundApp("com.example.game", "com.example.game.Game", 7)
    private val native = "SurfaceView[com.example.game/.Game](BLAST)#91"

    @Test fun vendorLayerDescriptionAndGenericNativeLayerSurviveExactWindowMatching() {
        val generic = "SurfaceView - com.example.game (BLAST)#91"
        assertEquals(native, seriaLayerName("RequestedLayerState{$native parentId=34 z=1}"))
        assertEquals(generic, seriaLayerName("RequestedLayerState{$generic}"))
        assertEquals(listOf(generic, "com.example.game/.Game#3"), renderLayerGroups("""
            RequestedLayerState{com.example.game/.Game#3 parentId=1}
            RequestedLayerState{$generic parentId=3 relativeParentId=4}
            ActivityRecord{com.example.game/.Game#2}
            SurfaceView[com.example.game/.Previous](BLAST)#31
            SurfaceView[com.example.game.extra/.Game](BLAST)#22
        """.trimIndent(), game).flatten())
    }

    @Test fun focusFollowsTheFocusedDisplay() {
        assertEquals(game.copy(task = null), readWindowFocus("""
            mTopFocusedDisplayId=2
            Display #0:
              mCurrentFocus=Window{11 u0 com.other.app/.Home}
            Display #2:
              mCurrentFocus=Window{12 u0 com.example.game/.Game}
        """.trimIndent()))
    }

    @Test fun independentLatencyBatchStatusesAndExactPositionalArguments() {
        val other = "SurfaceView[com.example.game/.Game](BLAST)#2 'quoted'"
        val args = MonitorRead.PresentBatch.arguments("$native\n$other")
        assertEquals(listOf(native, other), args!!.takeLast(2))
        assertNull(MonitorRead.PresentBatch.arguments("$native\n--help"))
        assertNull(MonitorRead.PresentBatch.arguments("$native\n\n$other"))
        assertEquals(listOf(0, 124), latencyBatch("""
            8333333
            0 990000000 0
            PULSE_LAYER_END=0
            dump timeout
            PULSE_LAYER_END=124
            incomplete
        """.trimIndent(), 3).map { it.code })
    }

    @Test fun ringOverlapPreservesObservedIntervalsAndRingReplacementNeverBridgesTheGap() {
        val tally = FrameAccumulator()
        val start = 1_000_000_000L
        tally.seed(listOf(start))
        val first = (0..46).map { start + it * 11_111_111L }
        tally.addRing(first)
        tally.addRing(first)
        val (stats, batch) = tally.tick()
        assertEquals(90.0, stats.liveFps!!, .01)
        assertEquals(45, batch.intervalsMs.size)
        val shifted = start + 2_000_000_000
        tally.addRing(listOf(shifted, shifted + 16_666_667))
        val next = tally.tick()
        assertEquals(60.0, next.first.liveFps!!, .01)
        assertEquals(1, next.second.intervalsMs.size)
        assertTrue(next.second.gap)
    }

    @Test fun timeStatsCountsTheSameLayerAcrossLtpoBucketsAndIgnoresGlobalAndOtherApps() {
        fun dump(count: Int, additional: String) = parseTimeStats("""
            statsStart = 700
            totalFrames = 331122
            averageFPS = 120.0
            displayRefreshRate = 120 fps
            renderRate = 120 fps
            uid = 11002
            layerName = $native
            packageName = com.example.game
            totalFrames = $count
            layerName = com.example.game.extra/.Home#22
            packageName = com.example.game.extra
            totalFrames = 857
            $additional
        """.trimIndent())
        val old = dump(100, "")
        val fresh = dump(125, """
            displayRefreshRate = 60 fps
            renderRate = 60 fps
            uid = 11002
            layerName = $native
            totalFrames = 20
        """.trimIndent())
        val change = timeStatsDeltas(old, fresh, 1_500_000_000L, game).single()
        assertEquals(45, change.count)
        assertEquals(30.0, change.fps, .001)
        assertTrue(timeStatsDeltas(old, fresh.copy(start = 703), 1_500_000_000L, game).isEmpty())
        assertTrue(timeStatsDeltas(old, dump(99, ""), 1_500_000_000L, game).isEmpty())
        assertTrue(timeStatsDeltas(old, fresh, 10_000_000L, game).isEmpty())
    }

    @Test fun onlyRealFpsStatsAreProducedFromCountersAndAverageIsWeightedByWindow() {
        val accumulator = CounterFrameStats()
        accumulator.add(CountedFrames(native, 30, 500_000_000))
        accumulator.tick()
        accumulator.add(CountedFrames(native, 30, 1_000_000_000))
        val stats = accumulator.tick()
        assertEquals(30.0, stats.liveFps!!, .001)
        assertEquals(40.0, stats.avgFps!!, .001)
        assertEquals(60.0, stats.maxFps!!, .001)
        assertEquals(30.0, stats.minFps!!, .001)
        assertNull(stats.lowFps)
        assertNull(stats.stutters)
        assertNull(stats.liveMs)
        assertNull(stats.avgMs)
        assertNull(accumulator.tick().liveFps)
    }
}
