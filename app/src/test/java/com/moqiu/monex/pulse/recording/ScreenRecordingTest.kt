package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Test

class ScreenRecordingTest {
    @Test fun defaultAndNotificationStates() {
        assertEquals(ScreenOptions(3, 60, 0L), ScreenOptions())
        assertEquals("", VideoState().subtitle)
        assertEquals("01:05", VideoState(Phase.Recording, 65).subtitle)
        assertEquals("01:05", VideoState(Phase.Paused, 65).subtitle)
        assertEquals("暂停录制", VideoState(Phase.Recording).action)
        assertEquals("继续录制", VideoState(Phase.Paused).action)
    }

    @Test fun notificationTextAndActionsStayInSync() {
        fun checkNotice(phase: Phase, text: String, left: Pair<String, String?>, right: Pair<String, String?>) {
            assertEquals(text, VideoState(phase, 5).noticeText)
            assertEquals(listOf(left, right), phase.noticeButtons.toList().map { it.label to it.command })
        }
        for (phase in listOf(Phase.Idle, Phase.Starting, Phase.Saving)) {
            checkNotice(phase, "", "录屏" to null, "高能回放" to START_REPLAY)
        }
        checkNotice(Phase.Recording, "已录制 00:05", "暂停录制" to PAUSE_VIDEO, "取消录制" to CANCEL_VIDEO)
        checkNotice(Phase.Paused, "已暂停 · 00:05", "继续录制" to RESUME_VIDEO, "取消录制" to CANCEL_VIDEO)
        checkNotice(Phase.Replay, "", "保存回放" to SAVE_REPLAY, "关闭回放" to STOP_REPLAY)
    }

    @Test fun bothTracksExcludePausesIncludingDelayedSamples() {
        val pauses = listOf(RecordingSession.PauseInterval(100, 300), RecordingSession.PauseInterval(500, 700))
        fun time(us: Long) = RecordingSession.adjustedTime(us, pauses, 900)
        assertEquals(80L, time(80))
        assertEquals(100L, time(240))
        assertEquals(200L, time(400))
        assertEquals(300L, time(700))
        assertEquals(500L, time(910))
        assertEquals(500L, time(4000))
    }

    @Test fun orientationAlignmentAndNoUpscaling() {
        fun dims(w: Int, h: Int, tier: Int) =
            EncoderSettings(w, h, tier, 60, true).getResolutionDimensions(tier, 2, 2)
        assertArrayEquals(intArrayOf(1080, 2400), dims(1440, 3200, 3))
        assertArrayEquals(intArrayOf(2400, 1080), dims(3200, 1440, 3))
        assertArrayEquals(intArrayOf(720, 1600), dims(720, 1600, 2))
        assertArrayEquals(intArrayOf(1440, 3200), dims(1440, 3200, 1))
        assertArrayEquals(intArrayOf(720, 1600), dims(1440, 3200, 4))
    }

    @Test fun bitrateAndPlaybackErrorBounds() {
        fun rate(fps: Int) = RecordingSession.computeDynamicBitrate(1920, 1080, fps, "video/hevc")
        assertTrue(rate(30) < rate(60))
        assertTrue(rate(60) in 4_000_000..8_000_000)
        assertFalse(RecordingSession.isFatalAudioReadError(-6, 2))
        assertTrue(RecordingSession.isFatalAudioReadError(-6, 3))
    }
}
