package com.moqiu.monex.pulse.display

import org.junit.Assert.*
import org.junit.Test

class RateRequestsTest {
    private val requests = RateRequests(RefreshRateState(target = 120f, hasReceipt = true))
    private val state get() = requests.state.value

    @Test fun onlyLatestPendingChoiceRunsAndStaleReadsCannotPublish() {
        val version = requests.revision
        requests.observe(version, 120f)
        val first = requests.submit(60f)!!
        assertEquals(60f, state.target)
        assertFalse(state.applied)
        assertNull(requests.submit(90f))
        assertNull(requests.submit(120f))
        assertTrue(state.writing)
        assertEquals(120f, state.target)
        val last = requests.finish(first, true, null)!!
        assertEquals(RateChoice(120f), last)
        assertEquals(RateChoice(60f), state.confirmed)
        assertEquals(120f, state.target)
        assertTrue(state.writing)
        assertNull(state.message)
        assertNull(requests.finish(last, true, null))
        requests.observe(version, 60f)
        assertTrue(state.applied)
        assertFalse(state.writing)
        assertEquals(RateChoice(120f), state.confirmed)
    }

    @Test fun failureRollsBackToVerifiedIntermediateChoice() {
        val first = requests.submit(60f)!!
        requests.submit(90f)
        val next = requests.finish(first, true, null)!!
        requests.finish(next, true, "未确认")
        assertEquals(60f, state.target)
        assertFalse(state.applied)
        assertTrue(state.failure)
        assertEquals("未确认", state.message)
    }

    @Test fun restoreIsARealPendingRequestAndSupersededErrorsStayHidden() {
        val first = requests.submit(90f)!!
        requests.submit(null)
        val restore = requests.finish(first, true, "旧请求失败")!!
        assertEquals(RateChoice(null), restore)
        assertFalse(state.failure)
        assertTrue(state.writing)
        requests.finish(restore, false, null)
        assertFalse(state.hasReceipt)
        assertEquals(RateChoice(null), state.confirmed)
    }

    @Test fun repeatedChoiceDoesNotRestartVerifiedWrite() {
        val first = requests.submit(60f)!!
        assertNull(requests.submit(60f))
        requests.submit(null)
        requests.submit(60f)
        assertNull(requests.finish(first, true, null))
        assertFalse(state.writing)
        assertEquals(60f, state.target)
    }

    @Test fun firstFailureKeepsRestoreAvailableWithoutClaimingSuccess() {
        val fresh = RateRequests(RefreshRateState())
        fresh.finish(fresh.submit(90f)!!, true, "未确认")
        val result = fresh.state.value
        assertTrue(result.hasReceipt)
        assertEquals(RateChoice(null), result.confirmed)
        assertTrue(result.failure)
        assertFalse(result.applied)
    }
}
