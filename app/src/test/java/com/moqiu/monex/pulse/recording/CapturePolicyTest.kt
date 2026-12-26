package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Test

class CapturePolicyTest {
    @Test fun independentClocksRejectOldFramesAndWaitForSync() {
        val replay = TrackClock()
        val movie = TrackClock()
        replay.enable(100)
        assertEquals(-1L, replay.timestamp(99, true, true))
        assertEquals(-1L, replay.timestamp(110, false, false))
        assertEquals(0L, replay.timestamp(120, true, true))
        movie.enable(150)
        assertEquals(30L, replay.timestamp(150, true, true))
        assertEquals(0L, movie.timestamp(150, true, true))
        movie.disable()
        assertEquals(40L, replay.timestamp(160, false, false))
        assertEquals(-1L, movie.timestamp(160, true, true))
        movie.enable(900)
        assertEquals(-1L, movie.timestamp(901, true, false))
        assertEquals(1L, movie.timestamp(910, true, true))
        assertEquals(11L, movie.timestamp(920, false, false))
        replay.disable()
        assertEquals(21L, movie.timestamp(930, true, false))
    }

    @Test fun hotEscalatesImmediatelyAndCoolingRequiresTwoStableIntervals() {
        val policy = ThermalPolicy()
        assertEquals(0, policy.update(0, 900, 0))
        assertEquals(1, policy.update(0, 425, 1))
        assertEquals(2, policy.update(3, null, 2))
        assertEquals(2, policy.update(1, 390, 3))
        assertEquals(2, policy.update(1, 431, 59000))
        assertEquals(2, policy.update(0, 390, 60000))
        assertEquals(1, policy.update(0, 390, 120000))
        assertEquals(1, policy.update(0, 390, 120001))
        assertEquals(0, policy.update(0, 390, 180001))
    }

    @Test fun gateLimitsInputWithoutChangingTimestamps() {
        val gate = FrameGate()
        assertEquals(24, (0 until 120).count { gate.accept(it * 1_000_000_000L / 120, 24) })
    }

    @Test fun dualButtons() {
        assertEquals(NoticeButton.Pause to NoticeButton.Save, VideoState(Phase.Recording, replay = true).buttons)
        assertEquals(NoticeButton.Resume to NoticeButton.Save, VideoState(Phase.Paused, replay = true).buttons)
    }
}
