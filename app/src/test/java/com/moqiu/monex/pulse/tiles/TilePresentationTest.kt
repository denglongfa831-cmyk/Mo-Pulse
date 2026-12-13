package com.moqiu.monex.pulse.tiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TilePresentationTest {
    @Test
    fun staleRecordingOrWindowCannotActivateStoppedService() {
        val state = tilePresentation(false, true, false, true, false, null)
        assertFalse(state.active)
        assertEquals("已关闭", state.subtitle)
    }

    @Test
    fun startupAndSafetyDoNotAdvertiseActive() {
        assertEquals(TilePresentation(false, "正在验证 Root"), tilePresentation(false, false, true, true, false, null))
        assertEquals(TilePresentation(false, "等待显示确认"), tilePresentation(true, false, false, true, true, null))
    }

    @Test
    fun realStateAndFailureAreExposed() {
        assertTrue(tilePresentation(true, true, false, true, false, null).active)
        assertEquals("需配置专业模式", tilePresentation(false, false, false, false, false, null).subtitle)
        assertEquals("无法建立 Root 连接", tilePresentation(false, false, false, true, false, "无法建立 Root 连接").subtitle)
    }
}
