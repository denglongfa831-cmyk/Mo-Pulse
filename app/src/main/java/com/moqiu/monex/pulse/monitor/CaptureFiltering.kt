package com.moqiu.monex.pulse.monitor

internal const val MASK_WATTS = 1
internal const val MASK_CURRENT = 2
internal const val MASK_VOLTAGE = 4
internal const val MASK_TEMPERATURE = 8
internal const val MASK_OBSERVATION = 16

internal data class CaptureFilter(
    val intervals: IntArray,
    val frameMask: Int,
    val batteryMask: Int,
    val validFps: Double?,
    val rawFps: Double?,
    val stutters: Int,
)

internal fun SamplingTimeline.filterSample(target: String?, sample: MonitorSample): CaptureFilter {
    val owned = target != null && sample.target?.packageName == target
    val at = sample.elapsedNs
    fun eligible(from: Long) = owned && from <= at && mask(from, at + 1) == 0
    val masks = IntArray(sample.frameIntervalsMs.size) { i ->
        if (!owned) return@IntArray 3
        val offset = sample.frameElapsedOffsetNs ?: return@IntArray 2
        val end = (sample.frameTimestampsNs.getOrNull(i) ?: return@IntArray 2) + offset
        if (end > at) return@IntArray 2
        mask(end - (sample.frameIntervalsMs[i] * 1_000_000.0).toLong(), end)
    }
    val counter = sample.countedWindowNs
    val start = sample.frameWindowStartNs
    val frameMask = when {
        !sample.frameAttempt -> 0
        !owned -> 3
        masks.isNotEmpty() -> masks.maxOrNull()!!
        counter != null && start != null && start + counter <= at -> mask(start, start + counter)
        sample.fps != null -> 2 // No verifiable observation window.
        else -> mask(at, at + 1)
    }
    fun rate(limit: Int): Double? {
        if (masks.isEmpty()) return sample.fps.takeIf { frameMask <= limit }
        var count = 0
        var ms = 0.0
        for (i in masks.indices) if (masks[i] <= limit) {
            count++
            ms += sample.frameIntervalsMs[i]
        }
        return if (count == 0) null else 1000.0 * count / ms
    }
    val stutters = sample.stutters.count {
        val index = sample.frameTimestampsNs.binarySearch(it.presentedAtMonotonicNs)
        masks.getOrNull(index) == 0
    }

    var battery = if (eligible(at)) 0 else MASK_OBSERVATION
    if (sample.powerAttempt) {
        val powerAt = sample.powerAtNs ?: at
        val from = sample.powerStartNs ?: (powerAt - (sample.averagedPowerSeconds ?: 0) * 1_000_000_000L)
        val currentAt = sample.currentAtNs ?: powerAt
        val voltageAt = sample.voltageAtNs ?: powerAt
        if (!eligible(minOf(from, currentAt)) || currentAt > at) battery = battery or MASK_CURRENT
        if (!eligible(voltageAt)) battery = battery or MASK_VOLTAGE
        if (!eligible(sample.temperatureAtNs ?: at)) battery = battery or MASK_TEMPERATURE
        val direct = sample.powerSource?.contains("/power_now") == true
        if (!eligible(from) || !eligible(powerAt) || (!direct && battery and (MASK_CURRENT or MASK_VOLTAGE) != 0))
            battery = battery or MASK_WATTS
    }
    val valid = rate(0)
    return CaptureFilter(masks, frameMask, battery, valid, if (frameMask == 0) valid else rate(1), stutters)
}
