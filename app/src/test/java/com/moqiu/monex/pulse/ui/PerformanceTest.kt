package com.moqiu.monex.pulse.ui

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class PerformanceTest {
    @Test fun burstPublishesLatestAndRetainsFinalReading() = runBlocking {
        val source = MutableStateFlow(0)
        val shown = mutableListOf<Int>()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            source.collectNumbers(0) {
                shown.add(it)
                if (shown.size == 1) first.complete(Unit) else second.complete(Unit)
            }
        }
        try {
            for (i in 1..500) source.value = i
            assertTrue(shown.isEmpty())
            withTimeout(5000) { first.await() }
            assertEquals(listOf(500), shown)
            val start = System.nanoTime()
            for (i in 501..1000) source.value = i
            withTimeout(5000) { second.await() }
            assertEquals(listOf(500, 1000), shown)
            assertEquals(250L, NUMBER_INTERVAL_MS)
            assertTrue(System.nanoTime() - start >= 240_000_000)
        } finally {
            collector.cancelAndJoin()
        }
    }

    @Test fun longChartKeepsOrderedExtremaTiesGapsAndSources() {
        val points = List(100_000) { i ->
            PlotPoint(i / 10.0, if (i == 88) null else 60.0, if (i < 100) "a" else "b",
                minimum = if (i == 29 || i == 30) 1.0 else 20.0,
                maximum = if (i == 12 || i == 13) 125.0 else 80.0)
        }
        val result = reducedPlot(points, 0.0, 10_000.0, 1)
        assertEquals(listOf(0, 12, 29, 87, 89, 99, 100, 99_999).map { points[it] }, result.map { it.first })
        assertEquals(PlotLink.Bridged, result[4].second)
        assertEquals(PlotLink.None, result[6].second)
        assertEquals(100_000, points.size)
    }
}
