package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.ByteBuffer

class QualityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun presetsLeaveCustomAndDurationIntact() {
        val original = ScreenOptions(1, 120, 120, auto = false, mbps = 80)
        val targets = listOf(VideoTarget(4,30,0), VideoTarget(3,0,0), VideoTarget(2,60,16),
            VideoTarget(1,0,50), VideoTarget(1,120,80))
        var replay = original
        val normal = ScreenOptions(4, 30, 300)
        for (q in Quality.entries) {
            replay = replay.copy(preset = q)
            assertEquals(targets[q.ordinal], replay.target)
            assertEquals(120L, replay.seconds)
            assertEquals(VideoTarget(4,30,0), normal.target)
        }
        assertEquals(original, replay)
        assertEquals(0, original.copy(auto = true).target.mbps)
        assertEquals(2, original.copy(mbps = -1).target.mbps)
        assertEquals(80, original.copy(mbps = 100).target.mbps)
    }

    @Test fun onlyAutomaticRatesUseDynamicCap() {
        for (mbps in listOf(2,16,50,80)) {
            val settings = EncoderSettings(1440, 3168, 1, 120, true, mbps * 1_000_000)
            assertEquals(mbps * 1_000_000, settings.estimatedBps())
        }
        assertEquals(32_000_000, EncoderSettings(4320,7680,1,120,true).estimatedBps())
        assertEquals(123_379_200L, VideoBudget.estimate(16_000_000, 60, true))
        assertEquals(1_224_000_000L, VideoBudget.estimate(80_000_000, 120, false))
    }

    @Test fun twoMinuteBudgetSupportsBurstsAndConcurrentSnapshots() {
        val capacity = VideoBudget.capacity(80_000_000, 120, 2)
        assertTrue(capacity > 1_500_000_000L)
        assertTrue(capacity * 2 > Int.MAX_VALUE)
        ReplayRing(temp.root, 120, capacity, requireFocus = true).use { ring ->
            val data = ByteBuffer.allocate(8)
            for (i in 0..14640) {
                data.clear()
                ring.append(data, i * 1_000_000L / 120, true, i % 120 == 0)
                if (i <= 14400 && i % 120 == 0) ring.focus(true)
            }
            ring.snapshot()!!.use { first ->
                ring.snapshot()!!.use { second ->
                    ring.close()
                    assertEquals(120_000_000L, first.frames.last().pts - first.origin)
                    assertEquals(first.sizeBytes, second.sizeBytes)
                    second.frames.last().read(data)
                }
            }
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun lowSpaceFailsBeforeCacheAllocation() {
        ReplayRing(temp.root, 120, reserveExport = true, freeSpace = { VideoBudget.margin }).use {
            assertThrows(IOException::class.java) { it.append(ByteBuffer.allocate(10), 0, true, true) }
            assertNull(it.snapshot())
        }
    }

    @Test fun failedLaunchCanRetryAndDenialStopsChannelProbes() {
        val policy = ReplayPolicy()
        assertTrue(policy.request("game"))
        assertFalse(policy.request("game"))
        policy.retry("game")
        assertTrue(policy.request("game"))
        val retry = ChannelRetry()
        retry.failed(0)
        assertFalse(retry.ready(2999))
        assertTrue(retry.ready(3000))
        retry.failed(3000, true)
        assertFalse(retry.ready(Long.MAX_VALUE))
    }
}
