package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.monitor.ownsTimeStats
import com.moqiu.monex.pulse.permissions.*
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    private val initial = listOf("null", "0", "-1", "90.5", "60", "3@1080x2400@90.00")
    private val first = List(5) { "120.0" } + "5@1080x2400@120.00"
    private val next = List(5) { "60.0" } + "1@1080x2400@60.00"

    @Test fun verifiedTransportAndUidAreIndependent() {
        fun verify(channel: Transport, value: String) = ExecutionIdentity.verify(channel, CommandResult(0, value))
        assertEquals(ExecutionIdentity.ShizukuRoot, verify(Transport.Shizuku, "0\n"))
        assertEquals(ExecutionIdentity.ShizukuShell, verify(Transport.Shizuku, "2000"))
        assertEquals(ExecutionIdentity.Su, verify(Transport.Su, "0"))
        assertEquals(ExecutionIdentity.Wireless, verify(Transport.Wireless, "2000"))
        assertNull(verify(Transport.Wireless, "0"))
        assertNull(verify(Transport.Su, "2000"))
        for (bad in listOf("warning\n0", "uid=0", "00", "1000", "")) assertNull(verify(Transport.Shizuku, bad))
        assertNull(ExecutionIdentity.verify(Transport.Shizuku, CommandResult(1, "0")))
        assertFalse(Link(probing = true).verified)
        assertFalse(Link(ExecutionIdentity.ShizukuShell).identity!!.root)
        assertTrue(Link(ExecutionIdentity.ShizukuRoot).identity!!.root)
    }

    @Test fun scriptsCannotCrossPrivilegeBoundary() {
        for (owner in listOf(ExecutionIdentity.Wireless, ExecutionIdentity.ShizukuShell)) {
            assertNull(rateArguments(owner, listOf("apply") + initial + first))
            val script = requireNotNull(rateArguments(owner, listOf("read"))).single { it.startsWith("#!") }
            assertFalse(script.contains("1035"))
            assertFalse(script.contains("put secure"))
        }
        assertNull(rateArguments(ExecutionIdentity.ShizukuRoot, listOf("write", "0", "1", "2", "3")))
        val command = GuardCommand(GuardOperation.Inspect, owner = ExecutionIdentity.ShizukuRoot)
        assertNull(DisplayGuardTransport.arguments(command))
        assertTrue(DisplayGuardTransport.arguments(command, true)!!.any { "MP_OWNER=ShizukuRoot; MP_UID=0" in it })
    }

    @Test fun rejectsIncompleteSnapshotsAndSeparatesMissingFromNumericDefaults() {
        val policy = "policy|null|0|-1|90.5|60"
        val modes = "\nmode|3|1080x2400|90.00\nmode|5|1080x2400|120.00\nactive|3|1080x2400|90.00"
        val reading = requireNotNull(RateReading.parse(policy + modes, true))
        assertEquals(initial, reading.fields)
        assertEquals(first.last(), reading.mode(120f))
        assertNull(RateReading.parse(policy, true))
        assertNull(RateReading.parse(policy.replace("null", "") + modes, true))
        assertNull(RateReading.parse("policy|null|0" + modes, true))
        assertNull(RateReading.parse(policy + modes, false))
        assertEquals(listOf("null", "0"), RateReading.parse("policy|null|0", false)?.fields)
        assertFalse(RateReceipt(initial, first, next.dropLast(1)).valid(6))
    }

    @Test fun switchesAndInterruptedWritesRetainFirstSnapshot() {
        val applied = RateReceipt(initial, first)
        assertTrue(applied.canChange(first))
        val interrupted = applied.copy(pending = next)
        val partial = next.take(3) + first.drop(3)
        assertFalse(interrupted.canChange(partial))
        assertEquals(initial, interrupted.restore(partial))
        assertEquals(initial, applied.copy(applied = next).restore(next))
        val external = partial.toMutableList().apply { set(1, "75"); set(5, "7@1080x2400@144.00") }
        assertEquals(initial.toMutableList().apply { set(1, external[1]); set(5, external[5]) },
            interrupted.restore(external))
        assertFalse(applied.canChange(external))
    }

    @Test fun confirmedSizeAndDensityKeepSeparateFirstOverrides() {
        val size = DisplayReceipt.confirmed(null, "1080x2400", "900x2000", "720x1600")!!
        val dpi = DisplayReceipt.confirmed(null, "420", "reset", "310")!!
        assertEquals(size, DisplayReceipt.parse(size.encode()))
        val moved = DisplayReceipt.confirmed(size, size.base, size.applied, "800x1800")!!
        assertEquals("900x2000", moved.original)
        assertFalse(moved.matches(size.base, "710x1560"))
        assertFalse(dpi.matches("420", "375"))
        assertEquals("reset", dpi.original)
        assertNull(DisplayReceipt.confirmed(dpi, "420", "310", "reset"))
        assertEquals("375", DisplayReceipt.confirmed(dpi, "420", "375", "320")!!.original)
    }

    @Test fun partialRestoreRetiresCompletedAndExternalKeys() {
        val record = RateReceipt(initial, first)
        val partial = initial.take(2) + "75" + first.drop(3)
        val remaining = record.remaining(partial)
        assertEquals(first.take(3) + initial.drop(3), remaining.restore(first))
        assertEquals(initial.drop(3), remaining.restore(partial).drop(3))
    }

    @Test fun timeStatsOnlyStopsAnEpochWeStarted() {
        assertFalse(ownsTimeStats(10, 10, 10))
        assertFalse(ownsTimeStats(0, 0, 0))
        assertFalse(ownsTimeStats(0, 10, 11))
        assertTrue(ownsTimeStats(0, 10, 10))
        assertTrue(ownsTimeStats(9, 10, 10))
        assertNull(MonitorRead.TimeStatsStop.arguments(""))
        assertNull(MonitorRead.TimeStatsStop.arguments("1;id"))
        assertNotNull(MonitorRead.TimeStatsStop.arguments("123456"))
    }
}
