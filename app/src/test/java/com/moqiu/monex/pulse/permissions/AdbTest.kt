package com.moqiu.monex.pulse.permissions

import org.junit.Assert.*
import org.junit.Test

class AdbTest {
    @Test fun identitiesAreNotInterchangeable() {
        assertTrue(CommandResult(0, "2000\n").isShellIdentity())
        for (out in listOf("0", "", "20000", "warning\n2000", "uid=2000"))
            assertFalse(CommandResult(0, out).isShellIdentity())
        assertFalse(CommandResult(1, "2000").isShellIdentity())
        val shell = PermissionState(adbVerified = true)
        assertTrue(shell.verified(WorkMode.Adb))
        assertFalse(shell.verified(WorkMode.Root))
        assertFalse(shell.verified(WorkMode.Normal))
        assertFalse(PermissionState(rootVerified = true).verified(WorkMode.Adb))
    }

    @Test fun guardUsesExplicitTransportAndRejectsInjection() {
        val change = GuardCommand(GuardOperation.Prepare, "a".repeat(32), listOf("720x1280", "320", "-", "-"))
        val adb = requireNotNull(DisplayGuardTransport.arguments(change, true))
        assertTrue(adb.last().startsWith("MP_ADB=1;"))
        assertFalse(requireNotNull(DisplayGuardTransport.arguments(change)).last().startsWith("MP_ADB=1;"))
        assertNull(DisplayGuardTransport.arguments(change.copy(targets = listOf("reset; id", "-", "-", "-")), true))
        assertNull(MonitorRead.Layers.arguments("pkg.name; id"))
        assertNull(MonitorRead.Present.arguments("bad\nname"))
    }

    @Test fun restorePreservesExternalPolicyChanges() {
        val values = com.moqiu.monex.pulse.display.restoreAdbFields(
            listOf("null", "90"), listOf("60.0", "75"), "120.0", "60.0")
        assertEquals(listOf("null", "75"), values)
    }

    @Test fun rawShellPreservesUnicodeQuotingAndExitCode() {
        val marker = "MP" + "a".repeat(32)
        val layer = "游戏 ' 图层; echo unsafe"
        val payload = shellRequest(listOf("sh", "-c", "printf '%s' \"$1\"; exit 7", "test", layer), marker)
        val process = ProcessBuilder("sh", "-s").start()
        process.outputStream.use { it.write(payload) }
        assertEquals("$layer\n${marker}7\n", process.inputStream.bufferedReader().readText())
        assertEquals(0, process.waitFor())
    }
}
