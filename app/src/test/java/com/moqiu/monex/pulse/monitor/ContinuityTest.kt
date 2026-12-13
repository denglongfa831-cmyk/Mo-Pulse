package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.ui.PlotLink
import com.moqiu.monex.pulse.ui.PlotPoint
import com.moqiu.monex.pulse.ui.plotLink
import org.junit.Assert.*
import org.junit.Test

class ContinuityTest {
    @Test fun cacheExpiresFromLastRealObservation() {
        val v = MetricSlot<Double>()
        assertFalse(v.current(0).valid)
        v.accept(45.0, 500)
        v.accept(null, 2_500_000_000)
        assertEquals(45.0, v.current(2_900_000_000).value!!, 0.0)
        assertTrue(v.current(2_900_000_000).held)
        assertEquals(500L, v.current(3_100_000_000).observedNs)
        assertNull(v.current(3_100_000_000).value)
        v.accept(52.0, 3_200_000_000)
        assertEquals(52.0, v.current(3_200_000_000).value!!, 0.0)
    }

    @Test fun targetSwitchClearsFramesWithoutDiscardingTemperatureOrPower() {
        val cache = MonitorContinuity()
        val at = 10_000_000_000L
        val a = ForegroundApp("com.example.a", "Game", 1)
        cache.frames(FramePulse(target = a, stats = FrameStats(liveFps = 61.0, liveMs = 17f)), at)
        cache.battery(PowerReading(watts = 5.4, temperatureC = 35.0, direction = PowerDirection.Discharging), at)
        cache.battery(PowerReading(temperatureC = 35.2, direction = PowerDirection.Discharging), at + 1)
        assertEquals(5.4, cache.visible(at + 2).second.watts!!, .001)
        val switched = a.copy(packageName = "com.example.b")
        cache.frames(FramePulse(target = switched), at + 3)
        val (fps, battery) = cache.visible(at + 4)
        assertNull(fps.stats.liveFps)
        assertNull(fps.stats.liveMs)
        assertEquals(35.2, battery.temperatureC!!, .001)
        assertEquals(5.4, battery.watts!!, .001)
    }

    @Test fun curvesBridgeOnlyShortGapsAndPreserveIndependentRecordingOrigin() {
        val initial = PlotPoint(1.0, 60.0, "A")
        assertEquals(PlotLink.Real, plotLink(initial, PlotPoint(2.0, 55.0, "A"), false))
        assertEquals(PlotLink.Bridged, plotLink(initial, PlotPoint(3.0, 59.0, "A"), true))
        assertEquals(PlotLink.None, plotLink(initial, PlotPoint(5.0, 50.0, "A"), true))
        assertEquals(PlotLink.None, plotLink(initial, PlotPoint(2.0, 54.0, "B"), false))
        assertEquals(99.8, relativeCaptureSeconds(104_800_000_000L, 5000L, 100_000L)!!, .001)
        assertNull(relativeCaptureSeconds(105_500_000_000L, 5000L, 100_000L))
    }
}
