package com.moqiu.monex.pulse.ui

import com.moqiu.monex.pulse.display.Change
import com.moqiu.monex.pulse.display.DisplayChange
import com.moqiu.monex.pulse.display.RefreshRateState
import com.moqiu.monex.pulse.domain.PixelSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayPresentationTest {
    private val rates = listOf(60f, 120f)

    @Test fun densityStaysWithItsUnit() {
        assertEquals("1440×3200 · 560\u00A0DPI", displayParameters(PixelSize(1440, 3200), 560))
        assertEquals("不可用 · DPI 不可用", displayParameters(null, null))
        assertEquals("420\u00A0DPI", pendingParameters(DisplayChange(dpi = Change.Set(420))))
    }

    @Test fun confirmedRateDoesNotRepeatTheReading() {
        val state = RefreshRateState(target = 120f, applied = true, message = "已锁定 120 Hz")
        assertNull(rateFeedback(state, 120f, rates))
        assertEquals("尚未达到 120 Hz", rateFeedback(state, 60f, rates))
    }

    @Test fun preserveFailuresAndUnconfirmedAdbPolicy() {
        val reason = "策略与写入凭据不符，未确认切换"
        val state = RefreshRateState(target = 120f, adb = true, hasReceipt = true, message = reason)
        assertEquals(reason, rateFeedback(state, 120f, rates))
        assertEquals(reason, rateFeedback(state.copy(failure = true, applied = true), 120f, rates))
        assertEquals("策略已回读，物理模式待确认", rateFeedback(state.copy(applied = true), 60f, rates))
    }
}
