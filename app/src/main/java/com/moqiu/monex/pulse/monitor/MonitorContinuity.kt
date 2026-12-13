package com.moqiu.monex.pulse.monitor

internal const val SAMPLE_HOLD_NS = 3_000_000_000L

internal data class MetricValue<T>(val value: T?, val observedNs: Long?, val valid: Boolean, val held: Boolean)

internal class MetricSlot<T : Any> {
    private var observed: T? = null
    private var stamped: Long? = null
    private var missing = false

    fun accept(value: T?, atNs: Long) {
        if (stamped?.let { atNs < it } == true) return
        missing = value == null
        if (value != null) {
            observed = value
            stamped = atNs
        }
    }

    fun current(nowNs: Long): MetricValue<T> {
        val time = stamped
        val valid = time != null && nowNs - time in 0..SAMPLE_HOLD_NS
        return MetricValue(observed.takeIf { valid }, time, valid, valid && missing)
    }
}

/** Display-only cache. Recorder and charts receive the raw source observations separately. */
internal class MonitorContinuity {
    private var frame: FramePulse = FramePulse()
    private var power: PowerReading = PowerReading()
    private var fps = MetricSlot<Double>()
    private var frameMs = MetricSlot<Float>()
    private var average = MetricSlot<Double>()
    private var low = MetricSlot<Double>()
    private var peak = MetricSlot<Double>()
    private var minimum = MetricSlot<Double>()
    private var averageMs = MetricSlot<Double>()
    private var stutters = MetricSlot<Long>()
    private var watts = MetricSlot<Double>()
    private var current = MetricSlot<Double>()
    private var voltage = MetricSlot<Double>()
    private var temperature = MetricSlot<Double>()

    fun frames(reading: FramePulse, atNs: Long) {
        if (reading.target != frame.target) {
            fps = MetricSlot()
            frameMs = MetricSlot()
            average = MetricSlot()
            low = MetricSlot()
            peak = MetricSlot()
            minimum = MetricSlot()
            averageMs = MetricSlot()
            stutters = MetricSlot()
        }
        fps.accept(reading.stats.liveFps, atNs)
        frameMs.accept(reading.stats.liveMs, atNs)
        val measured = reading.stats.liveFps != null || reading.batch.intervalsMs.isNotEmpty()
        average.accept(reading.stats.avgFps.takeIf { measured }, atNs)
        low.accept(reading.stats.lowFps.takeIf { measured }, atNs)
        peak.accept(reading.stats.maxFps.takeIf { measured }, atNs)
        minimum.accept(reading.stats.minFps.takeIf { measured }, atNs)
        averageMs.accept(reading.stats.avgMs.takeIf { measured }, atNs)
        stutters.accept(reading.stats.stutters.takeIf { measured }, atNs)
        frame = reading.copy(batch = FrameBatch(emptyList(), emptyList(), false))
    }

    fun battery(reading: PowerReading, atNs: Long) {
        if (reading.direction != power.direction && reading.direction != PowerDirection.Unknown) {
            watts = MetricSlot()
            current = MetricSlot()
        }
        watts.accept(reading.watts, atNs)
        current.accept(reading.currentMa, atNs)
        voltage.accept(reading.voltageV, atNs)
        temperature.accept(reading.temperatureC, atNs)
        power = reading.copy(
            direction = if (reading.direction == PowerDirection.Unknown) power.direction else reading.direction,
            avgWatts = reading.avgWatts ?: power.avgWatts.takeIf { reading.direction == power.direction },
            peakWatts = reading.peakWatts ?: power.peakWatts.takeIf { reading.direction == power.direction },
            averagedSeconds = reading.averagedSeconds ?: power.averagedSeconds.takeIf { reading.watts == null },
        )
    }

    fun visible(nowNs: Long): Pair<FramePulse, PowerReading> =
        frame.copy(stats = FrameStats(liveFps = fps.current(nowNs).value, liveMs = frameMs.current(nowNs).value,
            avgFps = average.current(nowNs).value, lowFps = low.current(nowNs).value, maxFps = peak.current(nowNs).value,
            minFps = minimum.current(nowNs).value, avgMs = averageMs.current(nowNs).value, stutters = stutters.current(nowNs).value)) to
            power.copy(watts = watts.current(nowNs).value, currentMa = current.current(nowNs).value,
                voltageV = voltage.current(nowNs).value, temperatureC = temperature.current(nowNs).value)
}
