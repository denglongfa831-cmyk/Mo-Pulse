package com.moqiu.monex.pulse.monitor

import java.io.ByteArrayOutputStream
import com.moqiu.monex.pulse.permissions.CommandResult
import org.junit.Assert.*
import org.junit.Test

class MonitorCompatibilityTest {
    private val game = ForegroundApp("com.example.game", "com.example.game.MainActivity", 9)

    @Test fun recoversWindowFocusAndVariantLayerNames() {
        assertEquals(game.copy(task = null), readForeground("mCurrentFocus=Window{c38b9 u0 com.example.game/.MainActivity}"))
        assertEquals(game, readForeground("""
            topResumedActivity=null
            mResumedActivity=ActivityRecord{a3 u0 com.example.game/.MainActivity t9}
        """.trimIndent()))
        val vendor = "SurfaceView - com.example.game (BLAST)#31"
        assertEquals(listOf(listOf(vendor)), renderLayerGroups("""
            $vendor
            SurfaceView - com.example.game.extra (BLAST)#32
            Background for - $vendor
        """.trimIndent(), game))
    }

    @Test fun usesOnlyActualSurfaceFlingerOrHwuiPresentation() {
        val now = 2_000_000_000L
        assertEquals(listOf(1_990_000_000L), presentTimes("\n0\n0 1990000000 0", now))
        val window = "Window: com.example.game/com.example.game.MainActivity"
        assertEquals(listOf(1_970_000_000L, 1_980_000_000L),
            uiPresentTimes("$window\nFlags,FrameCompleted,DisplayPresentTime\n0,9,1970000000\n0,9,1980000000\n1,9,1990000000", game, now))
        assertTrue(uiPresentTimes("$window\nFlags,FrameCompleted\n0,1970000000\n0,1980000000", game, now).isEmpty())
        assertTrue(uiPresentTimes("Window: com.other/.Main\nFlags,DisplayPresentTime\n0,1970000000\n0,1980000000", game, now).isEmpty())
    }

    @Test fun perfettoUsesPairedActualDisplayEndsRatherThanSurfaceEndOrVsync() {
        val targetLayer = "SurfaceView[com.example.game/.MainActivity](BLAST)#9"
        val frameTime = 1_000_000_000L
        val trace = packet(frameTime, 2, number(1, 1) + number(2, 9) + number(4, 1)) +
            packet(frameTime + 10_000_000, 5, number(1, 1)) +
            packet(frameTime + 1, 4, surface(2, 9, targetLayer, 3)) +
            packet(frameTime + 5_000_000, 5, number(1, 2)) +
            packet(frameTime + 1, 4, surface(3, 9, targetLayer, 4)) +
            packet(frameTime + 2, 5, number(1, 3)) +
            packet(frameTime + 1, 4, surface(4, 9, "SurfaceView[com.other/.Main](BLAST)", 1)) +
            packet(frameTime + 3, 5, number(1, 4)) +
            packet(frameTime + 1, 3, surface(5, 9, targetLayer, 1)) +
            packet(frameTime + 3, 5, number(1, 5))
        val result = parseFrameTrace(trace, game, emptySet(), frameTime + 20_000_000)
        assertNull(result.failure)
        assertEquals(3, result.surfaces)
        assertEquals(1, result.matchingSurfaces)
        assertEquals(mapOf(targetLayer to listOf(frameTime + 10_000_000)), result.layers)
        assertNotNull(parseFrameTrace(trace.copyOf(trace.size - 1), game, emptySet(), frameTime + 20_000_000).failure)
    }

    @Test fun separateTraceWindowsNeverCreateInventedGapIntervals() {
        val tally = FrameAccumulator()
        tally.addWindow(listOf(1_000_000_000, 1_020_000_000, 1_040_000_000))
        tally.addWindow(listOf(2_000_000_000, 2_020_000_000, 2_040_000_000))
        val (stats, batch) = tally.tick()
        assertEquals(50.0, stats.liveFps!!, .001)
        assertEquals(listOf(20f, 20f, 20f, 20f), batch.intervalsMs)
        assertEquals(0L, stats.stutters)
    }

    @Test fun readsExplicitGaugeUnitsAndNormalizesOnlyVerifiedDirection() {
        val nodes = """
            usb|type|USB
            usb|current_now|3645000
            battery|type|Battery
            battery|status|Discharging
            battery|current_now|1000
            battery|voltage_now|4050000
            battery|temp|315
            bms|type|BMS
            bms|current_now_ma|920
        """.trimIndent()
        val sample = resolveBattery(-1000, 4050, null, PowerDirection.Discharging, nodes, true)
        assertEquals(-920.0, sample.currentMa!!, .001)
        assertEquals(3.726, sample.watts!!, .001)
        assertEquals(31.5, sample.temperatureC!!, .001)
        assertTrue(sample.source!!.contains("/bms/current_now_ma"))
        val conflicted = resolveBattery(-1000, 4050, null, PowerDirection.Discharging,
            nodes.replace("bms|type|BMS", "bms|type|BMS\nbms|status|Charging"), true)
        assertNull(conflicted.currentMa)
        assertNull(conflicted.watts)
        assertTrue(conflicted.reason.contains("-1000 µA"))
    }

    @Test fun validatedChargeCounterIsLabeledAsMeasuredAverageAndResetsOnReverse() {
        val counter = ChargeCounterAverage()
        val power = PowerReading(voltageV = 4.0, direction = PowerDirection.Discharging)
        fun sample(at: Long, value: Long) = counter.sample(at, ChargeCounter(value, "pack"), power)
        assertNull(sample(0, 1_000_000).watts)
        assertNull(sample(4000, 999_000).watts)
        val mean = sample(8000, 998_000)
        assertEquals(-900.0, mean.currentMa!!, .001)
        assertEquals(3.6, mean.watts!!, .001)
        assertEquals(8, mean.averagedSeconds)
        assertNull(sample(9000, 999_000).watts)
    }

    @Test fun trailingBatteryTimeoutDoesNotDiscardCompletedMeasurements() {
        val rows = "battery|type|Battery\nbattery|status|Charging\nbattery|current_now|900000\nbattery|voltage_now|5000000"
        val valid = batteryNodeOutput(CommandResult(124, rows, "timeout reading trailing node"))
        assertEquals(4.5, resolveBattery(null, null, null, PowerDirection.Unknown, valid, null).watts!!, .001)
        assertEquals("", batteryNodeOutput(CommandResult(1, rows, "permission denied")))
    }

    @Test fun tracePayloadMustMatchCaptureSizeEvenIfTheShellTimesOutAfterOutput() {
        val valid = CommandResult(137, "PULSE_TRACE_BYTES=4\nAQIDBA==", "cleanup interrupted")
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decodeTracePayload(valid))
        assertNull(decodeTracePayload(valid.copy(output = "PULSE_TRACE_BYTES=4\nAQID")))
        assertNull(decodeTracePayload(valid.copy(exitCode = 1)))
    }

    private fun packet(time: Long, kind: Int, message: ByteArray) =
        field(1, number(8, time) + number(58, 6) + field(76, field(kind, message)))
    private fun surface(cookie: Long, display: Long, layer: String, present: Long) =
        number(1, cookie) + number(3, display) + field(5, layer.toByteArray()) + number(6, present) + number(11, 1)
    private fun number(field: Int, value: Long) = varint(field.toLong() shl 3) + varint(value)
    private fun field(field: Int, value: ByteArray) = varint((field.toLong() shl 3) or 2) + varint(value.size.toLong()) + value
    private fun varint(value: Long): ByteArray {
        val bytes = ByteArrayOutputStream()
        var remaining = value
        while (remaining >= 128) {
            bytes.write((remaining and 127).toInt() or 128)
            remaining = remaining ushr 7
        }
        bytes.write(remaining.toInt())
        return bytes.toByteArray()
    }
}
