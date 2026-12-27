package com.moqiu.monex.pulse.monitor

import org.junit.Assert.*
import org.junit.Test

class AdaptiveMonitorTest {
    @Test fun firstOutputRequiresNewIntervalsAndCannotRepeatOnAnUnchangedRing() {
        val frames = FrameAccumulator()
        val ring = (0..12).map { 1_000_000_000L + it * 10_000_000L }
        frames.seed(ring.take(6))
        frames.addRing(ring.take(12))
        assertFalse(frames.readyForFirst)
        frames.addRing(ring)
        assertTrue(frames.readyForFirst)
        val (stats, batch) = frames.tick()
        assertEquals(100.0, stats.liveFps!!, 0.0)
        assertEquals(6, batch.intervalsMs.size)
        frames.addRing(ring)
        assertFalse(frames.readyForFirst)
        assertNull(frames.tick().first.liveFps)
    }

    @Test fun burstExpiresEvenWithoutFramesAndRestartsAfterUnlock() {
        val plan = SampleSchedule()
        plan.accelerate(1000)
        assertEquals(135L, plan.readDelay(1001))
        assertEquals(330L, plan.readDelay(2500))
        assertEquals(3000L, plan.layerDelay(2500))
        plan.accelerate(9000)
        assertEquals(350L, plan.layerDelay(9001))
        assertFalse(plan.fast(11000))
    }

    @Test fun switchRebuildLockAndReturnCannotResurrectPreviousFps() {
        val cache = MonitorContinuity()
        val a = ForegroundApp("game.a", "Game", 1)
        val b = a.copy(packageName = "game.b")
        val live = FramePulse(a, layer = "surface1", stats = FrameStats(liveFps = 90.0))
        for (next in listOf(FramePulse(b), FramePulse(a, layer = "surface2"), FramePulse())) {
            cache.frames(live, 10)
            cache.frames(next, 20)
            assertNull(cache.visible(21).first.stats.liveFps)
            cache.frames(FramePulse(a, layer = "surface1"), 30)
            assertNull(cache.visible(31).first.stats.liveFps)
        }
    }

    @Test fun missedRingDoesNotCreateStutterButObservedStallDoes() {
        val frames = FrameAccumulator()
        frames.seed(listOf(1L))
        frames.addRing(listOf(2_000_000_000L, 2_010_000_000L, 2_010_000_000L, Long.MAX_VALUE))
        val (stats, gap) = frames.tick()
        assertTrue(gap.gap)
        assertEquals(0L, stats.stutters)
        assertEquals(100.0, stats.avgFps!!, 0.0)
        frames.addRing(listOf(2_010_000_000L, 2_100_000_000L))
        val (after, batch) = frames.tick()
        assertEquals(20.0, after.avgFps!!, 0.0)
        assertEquals(1L, after.stutters)
        assertEquals(90f, batch.stutters.single().frameMs)
        assertTrue(presentTimes("16666666\n0 1001 0", 1000).isEmpty())
    }

    @Test fun slowestPercentMatchesFullSortAcrossMultipleWrapsAndTies() {
        val data = List(36001) { ((it * 79) % 317 + 1) / 3f }
        val history = FrameHistory()
        val boundaries = setOf(98, 99, 100, 11999, 12000, 36000)
        for (i in data.indices) {
            history.append(data[i])
            if (i % 719 != 0 && i !in boundaries) continue
            val sorted = data.subList(maxOf(0, i - 11999), i + 1).sortedDescending()
            val n = (sorted.size + 99) / 100
            if (i < 99) assertNull(history.slowestPercent())
            else assertEquals(1000.0 / sorted.take(n).average(), history.slowestPercent()!!, 1e-10)
        }
    }

    @Test fun malformedAndReorderedLatencyRowsCannotInflateFps() {
        val raw = "16666666\n0 2000 1\n0 1200 1\n0 1200 1\n0 3000 1 extra\n0 99999999999999999999 1\n0 -1 1"
        assertEquals(listOf(1200L, 2000L), presentTimes(raw, 4000))
    }

    @Test fun slowCadenceStillUsesTheReportDefinitionOfStutter() {
        val frames = FrameAccumulator()
        frames.addWindow(listOf(1L, 40_000_001L, 80_000_001L))
        frames.tick()
        frames.addRing(listOf(80_000_001L, 130_000_001L))
        assertEquals(1L, frames.tick().first.stutters)
    }

    @Test fun powerUsesOneBoundedWindowAndDoesNotRefreshExpiredFields() {
        val stamp = nodeMidpoint(1_000_000_000, 1_100_000_000)
        assertEquals(1_050_000_000L, stamp)
        assertNull(nodeMidpoint(800_000_000, 1_800_000_000))
        assertNull(nodeMidpoint(9, 8))
        assertFalse(recentBatteryField(stamp, 4_100_000_000L))
        val cache = MonitorContinuity()
        cache.battery(PowerReading(voltageV = 4.0, voltageAtNs = stamp), 2_000_000_000)
        assertNull(cache.visible(4_100_000_000).second.voltageV)
    }

    @Test fun packVoltageIsUsedOnceAndConflictingStatusBreaksTheSeries() {
        val nodes = "battery|type|Battery\nbattery|status|Discharging\nbattery|current_now_ma|-800\n" +
            "battery|voltage_now_mv|8100\noplus-gauge|voltage_now_mv|4050\nbattery|temp|325"
        val sample = resolveBattery(null, 4050, 301, PowerDirection.Unknown, nodes, true)
        assertEquals(6.48, sample.watts!!, 1e-6)
        assertEquals(32.5, sample.temperatureC!!, 0.0)
        assertEquals(PowerDirection.Discharging, sample.direction)
        assertNull(resolveBattery(null, 4050, null, PowerDirection.Charging, nodes, true).watts)
    }
}
