package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Test

class ClipRangeTest {
    @Test fun selectionNeverCrossesOrExceedsBounds() {
        val clip = ClipRange(120_000).move(false, 3723).move(true, 2500)
        assertEquals(1223, clip.length)
        assertEquals(250, clip.move(true, 5000).length)
        assertEquals(250, clip.move(false, 0).length)
        assertEquals(0, clip.move(true, -10).start)
        assertEquals(120000, clip.move(false, 130000).end)
        assertEquals(ClipRange(96), ClipRange(96).move(true, 10).move(false, 20))
    }

    @Test fun syncBoundaryAllowsOnlyMillisecondRounding() {
        val clip = ClipRange(5000, 1000, 3000)
        assertTrue(clip.canCopy(1_000_001))
        assertTrue(clip.canCopy(999_999))
        assertFalse(clip.canCopy(999_000))
        assertFalse(clip.canCopy(1_008_333))
        assertFalse(clip.canCopy(-1))
        assertFalse(clip.canCopy(clip.endUs))
    }

    @Test fun highRatePacketTimesUseOneOrigin() {
        val clip = ClipRange(120_000, 34567, 111111)
        val first = (0L..14400).first { it * 1000000 / 120 >= clip.startUs } * 1000000 / 120
        val timeline = ClipTimeline(first, clip.endUs)
        assertTrue(first - clip.startUs in 0..8333)
        assertEquals(0, timeline.video(timeline.sourceTime(100L)))
        assertEquals(0L, timeline.offset(first))
        val audio = (first / 21333 + 1) * 21333
        assertEquals(audio - first, timeline.offset(audio))
        for (i in 1..9000) {
            val elapsed = i * 1000000L / 120
            val pts = timeline.sourceTime(100L + elapsed)
            assertEquals(elapsed, timeline.offset(pts))
            assertTrue(timeline.video(pts) in 0..99)
        }
        assertThrows(IllegalStateException::class.java) { timeline.video(first) }
        assertThrows(IllegalArgumentException::class.java) { timeline.offset(clip.endUs) }
        assertEquals("01:16.544", clipTime(clip.length))
        assertEquals("00:00.010", clipTime(10))
        assertEquals("02:00.000", clipTime(clip.duration))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyRange() { ClipRange(4000, 2500, 2500) }

    @Test fun preservesReplayIdentityAndExcludesOtherFiles() {
        assertEquals(1700000000000L to "org.game", replayIdentity("MoPulse_Replay_1700000000000_org.game.mp4"))
        assertEquals(1700000000000L to null, replayIdentity("MoPulse_Replay_1700000000000.mp4"))
        assertNull(replayIdentity("MoPulse_1700000000000.mp4"))
    }
}
