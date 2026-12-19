package com.moqiu.monex.pulse.ui

import androidx.compose.runtime.*
import org.junit.Assert.*
import org.junit.Test

class GlassActivityTest {
    @Test fun flingAndReportOverlapCancellationAndCommit() {
        val activity = GlassActivity()
        var fling by mutableStateOf(true)
        val page = PageMotion("details")
        val report = PageMotion("owner")
        activity.attach { fling || page.moving }
        val detach = activity.attach { report.moving }
        assertTrue(activity.busy)
        val entry = report.beginEntry("report")!!
        fling = false
        assertTrue(activity.busy)
        report.finish(entry)
        assertFalse(activity.busy)
        repeat(100) {
            val back = report.start("owner")!!
            assertTrue(activity.busy)
            report.track(back, .7f, false)
            report.release(back, false)
            assertTrue(activity.busy)
            report.finish(back)
            assertFalse(activity.busy)
        }
        val pop = page.start("records")!!
        page.release(pop, true)
        detach()
        assertTrue(activity.busy)
        page.finish(pop)
        assertFalse(activity.busy)
    }

    @Test fun staleEntryCannotRestoreNewTransition() {
        val motion = PageMotion("home")
        val activity = GlassActivity()
        val detach = activity.attach { motion.moving }
        var previous = motion.beginEntry("display")!!
        for (tab in listOf("monitor", "records", "home", "display")) {
            val next = motion.beginEntry(tab)!!
            motion.finish(previous)
            assertTrue(activity.busy)
            previous = next
        }
        detach()
        assertFalse(activity.busy)
    }
}
