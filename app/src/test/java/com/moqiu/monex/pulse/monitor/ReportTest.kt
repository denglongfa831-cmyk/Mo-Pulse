package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.ui.PlotLink
import com.moqiu.monex.pulse.ui.PlotPoint
import com.moqiu.monex.pulse.ui.reducedPlot
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    @Test fun nearestRankPercentilesAreZeroBased() {
        assertEquals(94L, percentileIndex(100, .95))
        assertEquals(98L, percentileIndex(100, .99))
        assertEquals(0L, percentileIndex(1, .99))
    }

    @Test fun energyUsesTimeAndRejectsLongOrInvalidPairs() {
        val slice = dischargingSegment(1_000_000_000, 3_000_000_000, 2.0, 6.0)!!
        assertEquals(8.0, slice.joules(), 1e-10)
        assertEquals(5.0, slice.joules(2_000_000_000, 3_000_000_000), 1e-10)
        assertNull(dischargingSegment(1, 4_000_000_000L, 2.0, 6.0))
        assertNull(dischargingSegment(1, 2, 2.0, null))
    }

    @Test fun absentAndZeroBaselinesDoNotProducePercentages() {
        assertEquals(12.0, percentageDifference(100.0, 112.0)!!, 1e-10)
        assertEquals(-25.0, percentageDifference(4.0, 3.0)!!, 1e-10)
        assertNull(percentageDifference(0.0, 112.0))
        assertNull(percentageDifference(null, 112.0))
        assertNull(percentageDifference(1.0, null))
    }

    @Test fun reductionPreservesExtremaAndSeparatesLongMissingIntervals() {
        val points = (0..3_600).filter { it !in 2_000..2_030 }.map { t ->
            PlotPoint(t.toDouble(), when (t) { 17 -> 120.0; 2520 -> 9.0; 26 -> null; else -> 60.0 }, "layer")
        }
        val output = reducedPlot(points, 0.0, 3600.0, 320)
        assertTrue(output.size < 1000)
        assertTrue(output.any { it.first.value == 120.0 })
        assertTrue(output.any { it.first.value == 9.0 })
        assertTrue(output.any { it.first.seconds == 27.0 && it.second == PlotLink.Bridged })
        assertTrue(output.any { it.first.seconds == 2031.0 && it.second == PlotLink.None })
        assertEquals(3_600.0, output.last().first.seconds, 0.0)
    }

    @Test fun csvQuotesSpecialTextAndKeepsNegativeNumbersNumeric() {
        assertEquals("\"note,\"\"test\"\"\"", csvField("note,\"test\""))
        assertEquals("\"-1.25\"", csvField(-1.25))
        assertEquals("\"'=SUM(A3)\"", csvField("=SUM(A3)"))
        assertEquals("\"\"", csvField(null))
    }
}
