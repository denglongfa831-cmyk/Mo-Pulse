package com.moqiu.monex.pulse.recording

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplayAudioTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun standbyAndPauseDoNotSpendTheAudioWait() {
        val startup = AudioStartup()
        startup.reset(true, 100)
        startup.pauseReplay()
        assertEquals(0L, startup.waitedMs(false, 3_600_000))
        assertEquals(0L, startup.waitedMs(true, 3_600_100))
        assertEquals(1999L, startup.waitedMs(true, 3_602_099))
        startup.pauseReplay()
        assertEquals(0L, startup.waitedMs(true, 7_200_000))
        assertEquals(3000L, startup.waitedMs(true, 7_203_000))
        assertTrue(startup.acceptsLateAudio())
        startup.reset(false, 100)
        startup.pauseReplay()
        assertEquals(2100L, startup.waitedMs(true, 2200))
        assertFalse(startup.acceptsLateAudio())
    }

    @Test fun latePacketsSurviveResumeAndOverlappingExportsWithoutCrossingGames() {
        for (game in 1..2) {
            val clock = TrackClock()
            val ring = ReplayRing(temp.root, 15, requireFocus = true)
            fun packet(time: Long, video: Boolean, key: Boolean = false) {
                val pts = clock.timestamp(time, video, key)
                if (pts >= 0) ring.append(ByteBuffer.wrap(byteArrayOf(game.toByte(), time.toByte())), pts, video, key)
            }
            clock.enable(100)
            packet(100, true, true)
            packet(2_500_100, true)
            packet(2_400_100, false)
            ring.focus(true)
            checkNotNull(ring.snapshot()).use { first ->
                packet(2_600_100, false)
                clock.rewindTo(ring.focus(false))
                clock.enable(90_000_000)
                packet(2_700_100, false)
                packet(90_000_000, true, true)
                packet(90_020_000, false)
                packet(90_040_000, true)
                ring.focus(true)
                checkNotNull(ring.snapshot()).use { second ->
                    ring.close()
                    for (clip in listOf(first, second)) {
                        assertTrue(clip.hasAudio)
                        val times = mutableListOf<Long>()
                        val data = ByteBuffer.allocateDirect(64)
                        clip.readSamples(data) { frame, offset ->
                            if (!frame.video) {
                                times.add(frame.pts - clip.origin)
                                assertEquals(game.toByte(), data.get(offset))
                            }
                        }
                        assertEquals(if (clip === first) listOf(2_400_000L)
                            else listOf(2_400_000L, 2_520_001L), times)
                    }
                }
            }
        }
    }
}
