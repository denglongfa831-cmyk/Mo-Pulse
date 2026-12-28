package com.moqiu.monex.pulse.tiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.moqiu.monex.pulse.recording.Phase
import com.moqiu.monex.pulse.recording.VideoState

class TilePresentationTest {
    @Test
    fun staleRecordingOrWindowCannotActivateStoppedService() {
        val state = tilePresentation(false, true, false, true, false, null)
        assertFalse(state.active)
        assertEquals("已关闭", state.subtitle)
    }

    @Test
    fun startupAndSafetyDoNotAdvertiseActive() {
        assertEquals(TilePresentation(false, "正在验证权限"), tilePresentation(false, false, true, true, false, null))
        assertEquals(TilePresentation(false, "等待显示确认"), tilePresentation(true, false, false, true, true, null))
    }

    @Test
    fun realStateAndFailureAreExposed() {
        assertTrue(tilePresentation(true, true, false, true, false, null).active)
        assertEquals("需配置专业模式", tilePresentation(false, false, false, false, false, null).subtitle)
        assertEquals("无法建立 Root 连接", tilePresentation(false, false, false, true, false, "无法建立 Root 连接").subtitle)
    }
}

class VideoTileActionTest {
    @Test fun coldStartAndSessionRouting() {
        fun action(phase: Phase, replay: Boolean = true, usage: Boolean = false) =
            tileAction(replay, VideoState(phase), usage)
        assertEquals(TileAction.Ask, action(Phase.Idle))
        assertEquals(TileAction.Save, action(Phase.Replay))
        for (phase in listOf(Phase.Paused, Phase.Recording)) {
            assertEquals(TileAction.Attach, action(phase))
            assertEquals(TileAction.Ask, action(phase, usage = true))
            assertEquals(TileAction.Save, tileAction(true, VideoState(phase, replay = true), true))
        }
        for (phase in Phase.entries) {
            if (phase in listOf(Phase.Saving, Phase.Starting)) assertEquals(TileAction.Ignore, action(phase))
            else assertEquals(TileAction.OpenControls, action(phase, false))
        }
    }
}
