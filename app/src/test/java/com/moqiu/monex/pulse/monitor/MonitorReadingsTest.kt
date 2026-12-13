package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.permissions.MonitorRead
import org.junit.Assert.*
import org.junit.Test

class MonitorReadingsTest {
    private val target = ForegroundApp("com.example.game", "com.example.game.Game", 17)

    @Test fun resolvesUniqueForegroundActivityAndTask() {
        assertEquals(target, readForeground("topResumedActivity=ActivityRecord{aa u0 com.example.game/.Game} t17}"))
        assertEquals(target, readForeground("mResumedActivity: ActivityRecord{a u0 com.example.game/.Game t17}"))
        assertNull(readForeground("""
            mResumedActivity: ActivityRecord{a u0 com.example.game/.Game t17}
            mResumedActivity: ActivityRecord{a u0 com.other.app/.Game t18}
        """.trimIndent()))
    }

    @Test fun prioritizesExactActivitySurfaceAndExcludesContainersAndOtherPackages() {
        val groups = renderLayerGroups("""
            Background for - SurfaceView[com.example.game/.Game](BLAST)#2
            SurfaceView[com.example.game/.Game](BLAST)#3
            SurfaceView[com.example.game/.Other](BLAST)#7
            com.example.game/com.example.game.Game#6
            SurfaceView[com.example.game2/.Game](BLAST)#4
            Splash Screen com.example.game/.Game#9
            com.example.game/com.example.game.GamePause#10
        """.trimIndent(), target)
        assertEquals(listOf(listOf("SurfaceView[com.example.game/.Game](BLAST)#3"),
            listOf("com.example.game/com.example.game.Game#6")), groups)
    }

    @Test fun onlyActualPresentTimeIsReadAndSentinelsAndDuplicatesAreDiscarded() {
        val sample = "16666666\n2000000000 3000000000 4000000000\n2000000010 3000000000 4000000010\n2200000000 3100000000 4150000000\n0 0 0\n0 9223372036854775807 0"
        assertEquals(listOf(3000000000L, 3100000000L), presentTimes(sample, 4_000_000_000))
        assertTrue(presentTimes("16666666", 4_000_000_000).isEmpty())
        assertTrue(presentTimes("Permission Denial\n0 3000000000 0", 4_000_000_000).isEmpty())
    }

    @Test fun lowPercentileUsesSlowestRealIntervalsAndShortRunsRemainUnavailable() {
        val tally = FrameAccumulator()
        val start = 1_000_000_000
        tally.seed(listOf(start.toLong()))
        tally.add((1..50).map { start + it * 16_000_000L })
        val first = tally.tick().first
        assertNull(first.lowFps)
        assertEquals(62.5, first.liveFps!!, .00001)
        var now = start + 50 * 16_000_000L
        val intervals = (1..60).map { index -> now += if (index > 58) 80_000_000L else 16_000_000L; now }
        tally.add(intervals)
        tally.add(intervals)
        val (later, batch) = tally.tick()
        assertEquals(60, batch.intervalsMs.size)
        assertEquals(12.5, later.lowFps!!, .00001)
        assertEquals(2L, later.stutters)
        assertEquals(2, batch.stutters.size)
        assertEquals(80f, later.liveMs!!, 0f)
    }

    @Test fun lossCutsIntervalsAndDoesNotGenerateZeroFps() {
        val tally = FrameAccumulator()
        tally.seed(listOf(1_000_000_000))
        tally.add(listOf(1_010_000_000, 1_020_000_000))
        tally.tick()
        tally.disconnect()
        tally.add(listOf(7_000_000_000, 7_010_000_000))
        val (stats, batch) = tally.tick()
        assertNull(stats.liveFps)
        assertTrue(batch.gap)
        assertEquals(0L, stats.stutters)
    }

    @Test fun batteryTakesMeasuredUnitsAndSeparatesChargeDirections() {
        fun batteryPower(current: Int?, voltage: Int?, temperature: Int?, status: PowerDirection) =
            resolveBattery(current, voltage, temperature, status, "", true)
        val discharge = batteryPower(-920000, 4030, 315, PowerDirection.Discharging)
        assertEquals(3.7076, discharge.watts!!, .00001)
        assertEquals(-920.0, discharge.currentMa!!, .00001)
        assertEquals(4.03, discharge.voltageV!!, .00001)
        assertEquals(31.5, discharge.temperatureC!!, .00001)
        assertEquals(3.7076, batteryPower(920000, 4030, 315, PowerDirection.Charging).watts!!, .00001)
        assertNull(batteryPower(920000, 4030, null, PowerDirection.Discharging).watts)
        assertNull(batteryPower(Int.MIN_VALUE, 4030, null, PowerDirection.Discharging).watts)
        assertNull(batteryPower(-920000, null, null, PowerDirection.Discharging).watts)
        assertNull(batteryPower(0, 4030, null, PowerDirection.Discharging).watts)
    }

    @Test fun rootMonitorUsesOnlyValidatedReadOnlyArguments() {
        assertNull(MonitorRead.Layers.arguments("com.some.app\nfoo"))
        assertNull(MonitorRead.Present.arguments("--help"))
        assertNull(MonitorRead.Foreground.arguments("anything"))
        val name = "SurfaceView[com.example.game/.Game](BLAST)#3"
        assertEquals(name, MonitorRead.Present.arguments(name)?.last())
    }
}
