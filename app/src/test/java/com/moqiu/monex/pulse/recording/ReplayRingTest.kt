package com.moqiu.monex.pulse.recording

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer

class ReplayRingTest {
    @get:Rule val temp = TemporaryFolder()

    private fun ReplayRing.add(ms: Long, key: Boolean = false, video: Boolean = true) {
        append(ByteBuffer.wrap(byteArrayOf(ms.toByte())), ms * 1000, video, key)
    }

    @Test fun waitsForDecodableVideoThenTrimsAudioOnSameClock() {
        ReplayRing(temp.root, 15).use { ring ->
            ring.add(0)
            ring.add(100)
            assertNull(ring.snapshot())
            ring.add(240, video = false)
            ring.add(300, video = false)
            ring.add(250, true)
            assertNull(ring.snapshot())
            ring.add(400)
            ring.add(450, video = false)
            checkNotNull(ring.snapshot()).use { clip ->
                assertEquals(250000L, clip.origin)
                assertEquals(listOf(0L, 50000L, 150000L), clip.frames.map { it.pts - clip.origin })
                assertTrue(clip.frames.first().key)
            }
        }
    }

    @Test fun windowStartsAtNextKeyFrameAndNeverExceedsLimit() {
        for (seconds in ScreenOptions.windows) {
            ReplayRing(temp.root, seconds).use { ring ->
                ring.add(0, true)
                ring.add(100)
                ring.add(1000, true)
                ring.add(seconds * 1000 + 50)
                checkNotNull(ring.snapshot()).use {
                    assertEquals(1000000L, it.origin)
                    assertEquals(2, it.frames.size)
                }
            }
        }
    }

    @Test fun overlappingSavesSurviveCapacityEvictionAndShutdown() {
        val ring = ReplayRing(temp.root, 60, capacity = 4, blockSize = 2)
        for (i in 1L..4) ring.add(i, true)
        checkNotNull(ring.snapshot()).use { first ->
            ring.add(5, true)
            checkNotNull(ring.snapshot()).use { second ->
                for (i in 6L..100) ring.add(i, true)
                ring.close()
                fun contents(clip: ReplayRing.Clip) = clip.frames.map {
                    val buffer = ByteBuffer.allocate(1)
                    it.read(buffer)
                    buffer.get().toInt()
                }
                assertEquals(listOf(1, 2, 3, 4), contents(first))
                assertEquals(listOf(2, 3, 4, 5), contents(second))
            }
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun shadeAndExitKeepOnlyConfirmedFramesAcrossMultipleSaves() {
        ReplayRing(temp.root, 15, requireFocus = true).use { ring ->
            ring.add(0, true)
            ring.add(100)
            assertNull(ring.snapshot())
            ring.focus(true)
            ring.add(200, video = false)
            ring.add(250)
            repeat(2) {
                checkNotNull(ring.snapshot()).use { assertEquals(100000L, it.frames.last().pts) }
            }
            assertEquals(100000L, ring.focus(false))
            ring.add(101, true)
            ring.add(140)
            ring.focus(true)
            checkNotNull(ring.snapshot()).use {
                assertEquals(listOf(0L, 100000L, 101000L, 140000L), it.frames.map { frame -> frame.pts })
            }
        }
    }

    @Test fun replayDoesNotOfferNormalPauseOrTimer() {
        val state = VideoState(Phase.Replay)
        assertFalse(state.active)
        assertEquals("高能回放待命中", state.subtitle)
    }
}
