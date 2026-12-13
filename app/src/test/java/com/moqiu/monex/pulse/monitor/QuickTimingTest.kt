package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.ui.quickDuration
import org.junit.Assert.*
import org.junit.Test

class QuickTimingTest {
    @Test fun customDurationRejectsZeroAndInvalidFields() {
        assertNull(quickDuration("", ""))
        assertNull(quickDuration("0", "00"))
        assertNull(quickDuration("1", "60"))
        assertNull(quickDuration("-1", "3"))
        assertNull(quickDuration("10000", "00"))
        assertEquals(1L, quickDuration("", "01"))
        assertEquals(300L, quickDuration("5", ""))
        assertEquals(599999L, quickDuration("9999", "59"))
    }

    @Test fun deadlineIsExclusiveAndLateStopsAreClamped() {
        val timed = CaptureState(session = "capture", startedAt = 2000L, limitSeconds = 5L)
        assertEquals(0L, timed.durationAt(1980))
        assertFalse(timed.expired(6999))
        assertTrue(timed.expired(7000))
        assertEquals(4999L, timed.durationAt(6999))
        assertEquals(5000L, timed.durationAt(80000))
        val unlimited = timed.copy(limitSeconds = null)
        assertFalse(unlimited.expired(80000))
        assertEquals(78000L, unlimited.durationAt(80000))
    }
}
