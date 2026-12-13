package com.moqiu.monex.pulse.ui

import org.junit.Assert.*
import org.junit.Test

class SpatialBackTest {
    @Test fun leftAndRightAreMirroredAcrossFrameRates() {
        for (hz in listOf(60, 90, 120, 144)) {
            var last = 0f
            var dim = 1f
            for (frame in 0..hz) {
                val t = fingerTravel(frame.toFloat() / hz)
                val left = pagePose(t, false, true)
                val right = pagePose(t, true, true)
                val under = pagePose(t, true, false)
                assertEquals(left.copy(x = -left.x), right)
                assertTrue(left.x >= last && left.x <= .32f)
                assertTrue(left.scale in .90f..1f && left.radius in 0f..28f)
                assertTrue(under.scale >= 1f && under.dim <= dim)
                last = left.x
                dim = under.dim
            }
        }
    }

    @Test fun cancellationsKeepTheSameOwner() {
        val state = PageMotion("details")
        repeat(100) { n ->
            val token = state.start("records")!!
            state.track(token, if (n % 2 == 0) .5f else .999f, n % 2 == 0)
            assertEquals("details", state.front)
            assertTrue(state.release(token, false))
            assertFalse(state.finish(token))
            assertEquals("details", state.front)
            assertNull(state.behind)
            assertEquals(PagePose(0f, 1f, 0f, 0f), state.pose(true))
        }
    }

    @Test fun fastCommitAndNoProgressBackOnlyPopOnce() {
        val state = PageMotion("license")
        for ((index, target) in listOf("about", "settings", "home").withIndex()) {
            val token = state.start(target)!!
            if (index != 0) state.track(token, .95f, true)
            assertNull(state.start(target))
            assertTrue(state.release(token, true))
            assertFalse(state.release(token, true))
            assertNotEquals(target, state.front)
            assertTrue(state.finish(token))
            assertFalse(state.finish(token))
            assertEquals(target, state.front)
            assertNull(state.behind)
        }
        assertNull(state.start("home"))
    }

    @Test fun interruptedReturnIgnoresStaleCompletion() {
        val state = PageMotion("settings")
        val old = state.start("home")!!
        state.track(old, .7f, false)
        assertTrue(state.release(old, false))
        val next = state.start("home")!!
        assertFalse(state.finish(old))
        state.track(next, .3f, true)
        state.track(old, 1f, false)
        assertEquals(-.096f, state.pose(true).x, .0001f)
        assertTrue(state.release(next, true))
        assertTrue(state.finish(next))
    }

    @Test fun committedSheetClearsBothEdgesAndRestoresBackground() {
        for (right in listOf(true, false)) {
            val top = pagePose(1f, right, true)
            val back = pagePose(1f, right, false)
            assertTrue(kotlin.math.abs(top.x) - top.scale / 2f >= .5f)
            assertEquals(1f, back.scale, .0001f)
            assertEquals(0f, back.dim, .0001f)
        }
    }
}
