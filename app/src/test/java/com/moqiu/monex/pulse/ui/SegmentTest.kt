package com.moqiu.monex.pulse.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentTest {
    @Test fun releaseUsesNearestAvailableStop() {
        assertTrue(nearestStop(1.49f, 4) { true } == 1)
        assertTrue(nearestStop(1.51f, 4) { true } == 2)
        assertTrue(nearestStop(2.1f, 4) { it != 2 } == 3)
        assertTrue(nearestStop(2.9f, 4) { it == 0 } == 0)
        assertTrue(nearestStop(0f, 4) { false } == null)
    }

    @Test fun readOnlyRejectsEveryChoice() {
        repeat(5) { assertFalse(canSubmitSegment(it, 5, false) { true }) }
    }

    @Test fun defaultRemainsAvailableForRestore() {
        assertTrue(canSubmitSegment(0, 4, true) { it == 0 })
        assertFalse(canSubmitSegment(1, 4, true) { it == 0 })
    }

    @Test fun missingAndStaleIndicesAreRejectedBeforeLookup() {
        for (index in listOf(-1, 4, 5)) {
            assertFalse(canSubmitSegment(index, 4, true) { error("unexpected lookup") })
        }
    }

    @Test fun nativeStopsKeepTheirIndices() {
        repeat(5) { expected ->
            assertTrue(canSubmitSegment(expected, 5, true) { it == expected })
        }
    }

    @Test fun emptyListCannotSubmit() {
        assertFalse(canSubmitSegment(0, 0, true) { true })
    }
}
