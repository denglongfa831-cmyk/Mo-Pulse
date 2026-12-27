package com.moqiu.monex.pulse.recording

import com.moqiu.monex.pulse.ui.controls
import org.junit.Assert.assertEquals
import org.junit.Test

class QuickVideoTest {
    @Test fun mainAndMoreCommandsCoverSingleAndSharedSessions() {
        fun check(state: VideoState, primary: List<String>, extra: List<String>) {
            assertEquals(primary, state.controls(false).map { it.command })
            assertEquals(primary + extra, state.controls(true).map { it.command })
        }
        check(VideoState(), listOf(START_VIDEO, START_REPLAY), emptyList())
        for (phase in listOf(Phase.Starting, Phase.Saving)) check(VideoState(phase), emptyList(), emptyList())
        val replay = listOf(SAVE_REPLAY, STOP_REPLAY)
        check(VideoState(Phase.Replay), replay, listOf(START_VIDEO))
        for ((phase, action) in listOf(Phase.Recording to PAUSE_VIDEO, Phase.Paused to RESUME_VIDEO)) {
            val movie = listOf(action, SAVE_VIDEO)
            check(VideoState(phase), movie, listOf(START_REPLAY, CANCEL_VIDEO))
            check(VideoState(phase, replay = true), movie + replay, listOf(CANCEL_VIDEO))
        }
    }
}
