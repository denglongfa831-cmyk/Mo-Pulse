package com.moqiu.monex.pulse.monitor

import kotlin.math.*
import org.json.JSONObject

internal fun Hardware.encode() = JSONObject().apply {
    put("at",at)
    put("cpu",cpu)
    put("loads",JSONObject(loads.mapKeys { it.key.toString() }))
    put("clocks",JSONObject(clocks.mapKeys { it.key.toString() }))
    put("online",online?.joinToString(","))
    put("cpuC",cpuC)
    put("gpu",gpu)
    put("gpuMHz",gpuMHz)
    put("gpuMax",gpuMax)
    put("gpuC",gpuC)
    put("model",model)
    put("total",total)
    put("available",available)
    put("pss",pss)
    put("self",self)
}.toString()

internal fun decodeHardware(text: String?) = text?.let {
    runCatching {
        val j = JSONObject(it)
        fun value(k: String) = j.optDouble(k).takeIf(Double::isFinite)
        fun map(k: String) = j.getJSONObject(k).run { keys().asSequence().associate { it.toInt() to getDouble(it) } }
        Hardware(j.getLong("at"), value("cpu"),map("loads"),map("clocks"),
            j.optString("online").takeIf(String::isNotEmpty)?.split(',')?.map(String::toInt)?.toSet(),
            value("cpuC"),value("gpu"),value("gpuMHz"),value("gpuMax"),value("gpuC"),
            j.optString("model").ifEmpty { null },value("total"),value("available"),value("pss"),value("self"))
    }.getOrNull()
}

internal data class Efficiency(val frames: Long, val joules: Double, val seconds: Double) {
    val fpsW get() = frames / joules
    val mj get() = joules * 1000 / frames
    val watts get() = joules / seconds
}

// Only integrate complete presentation intervals. Reject duplicate frames, clock resets and gaps.
internal class AlignedFrames(private val segments: List<PowerSegment>) {
    private var last = 0L
    private var index = 0
    private var count = 0L
    private var duration = 0L
    private var energy = 0.0
    fun accept(from: Long, to: Long) {
        if (from <= 0 || to <= last || from < last - 500 || to-from !in 1..3_500_000_000L) return
        last = to
        while (index < segments.size && segments[index].end <= from) index++
        var cursor = from
        var part = index
        var joules = 0.0
        while (cursor < to && part < segments.size) {
            val s = segments[part++]
            if (s.start > cursor || s.end <= cursor || s.first !in .03..80.0 || s.last !in .03..80.0) return
            val end = min(to,s.end)
            joules += s.joules(cursor,end)
            cursor = end
        }
        if (cursor != to) return
        energy += joules
        count++
        duration += to-from
    }
    fun result() = if (count >= 30 && duration >= 1_000_000_000L && energy > 0)
        Efficiency(count,energy,duration/1e9) else null
}

private fun MonitorSample.directWatts() = watts?.takeIf {
    direction == PowerDirection.Discharging && averagedPowerSeconds == null &&
        powerSource?.contains("charge_counter",true) != true && it in .03..80.0
}

internal fun liveEfficiency(samples: List<MonitorSample>, at: Long, pkg: String?): Efficiency? {
    if (pkg == null || samples.lastOrNull { it.powerAttempt }?.directWatts() == null) return null
    val start = samples.indexOfLast { it.elapsedNs < at - 12_000_000_000L || it.target?.packageName != pkg } + 1
    val segments = ArrayList<PowerSegment>(15)
    var previous: MonitorSample? = null
    for (i in start until samples.size) {
        val s = samples[i]
        if (!s.powerAttempt) continue
        val prior = previous
        if (prior != null) dischargingSegment(prior.powerAtNs ?: prior.elapsedNs, s.powerAtNs ?: s.elapsedNs,
            prior.directWatts(),s.directWatts())?.let(segments::add)
        previous = s
    }
    if (segments.isEmpty()) return null
    val paired = AlignedFrames(segments)
    var last = 0L
    for (i in start until samples.size) {
        val s = samples[i]
        val offset = s.frameElapsedOffsetNs ?: continue
        for (n in 0 until min(s.frameIntervalsMs.size,s.frameTimestampsNs.size)) {
            val to = s.frameTimestampsNs[n]+offset
            if (to > s.elapsedNs) continue
            paired.accept(to-(s.frameIntervalsMs[n]*1e6).toLong(),to)
            last = to
        }
    }
    return paired.result()?.takeIf { at-last in 0..3_500_000_000L }
}

internal fun forecast(samples: List<MonitorSample>, remainingNwh: Long?, now: Long): Double? {
    if (remainingNwh == null || remainingNwh !in 1_000_000..60_000_000_000L) return null
    val target = samples.lastOrNull()?.target?.packageName ?: return null
    var seconds = 0.0
    var joules = 0.0
    var squares = 0.0
    var end = now
    var last: Double? = null
    for (i in samples.indices.reversed()) {
        val s = samples[i]
        if (s.target?.packageName != target) break
        if (!s.powerAttempt) continue
        val watts = s.directWatts() ?: break
        val time = s.powerAtNs ?: s.elapsedNs
        if (end-time !in 0..3_500_000_000L) break
        if (last != null) {
            val dt = (end-time)/1e9
            joules += (last+watts)*.5*dt
            squares += (last*last+watts*watts)*.5*dt
            seconds += dt
        }
        end = time
        last = watts
        if (seconds >= 90) break
    }
    if (seconds < 60) return null
    val mean = joules/seconds
    if (mean < .2 || squares/seconds > 1.16*mean*mean) return null
    return (remainingNwh / 1e9 / mean).takeIf { it in .001..100.0 }
}

internal data class SmoothScore(val target: Int, val parts: Map<String,Double>) {
    val points = parts.values.sum().roundToInt()
    val grade = grade(points)
}
internal fun grade(score: Int) = when {
    score >= 95 -> "S+"
    score >= 90 -> "S"
    score >= 80 -> "A"
    score >= 70 -> "B"
    score >= 60 -> "C"
    else -> "D"
}

internal fun smoothScore(target: Int?, seconds: Double, coverage: Double, mean: Double?, deviation: Double?,
                        low: Double?, stalls: Double?, peakC: Double?): SmoothScore? {
    if (target == null || target !in 15..480 || seconds < 30 || coverage !in .7..1.02 ||
        mean == null || mean !in .1..500.0 || deviation == null || deviation !in 0.0..500.0 ||
        low == null || low !in 0.0..500.0 || stalls == null || stalls < 0 || !stalls.isFinite() ||
        peakC == null || peakC !in -20.0..85.0) return null
    fun points(ratio: Double, weight: Int) = ratio.coerceIn(0.0,1.0)*weight
    return SmoothScore(target,linkedMapOf(
        "达成率 / 30" to points(mean/target,30),
        "稳定性 / 25" to points(1-deviation/mean/.3,25),
        "1% Low / 20" to points(low/target,20),
        "卡顿 / 15" to points(1-stalls*60/seconds/30,15),
        "电池温度 / 10" to points((48-peakC)/10,10)))
}

internal data class Incident(val at: Double, val title: String, val detail: String)
internal fun incidents(points: List<CapturePoint>, target: Int?, avgFps: Double?, watts: Double?): List<Incident> {
    val events = mutableListOf<Incident>()
    var hardware: Hardware? = null
    var before: Hardware? = null
    var sampled = -10.0
    var stall = -10.0
    val base = target?.toDouble() ?: avgFps
    for (p in points) {
        if (p.hardware != null) {
            before = hardware.takeIf { p.seconds-sampled <= 3.5 }
            hardware = p.hardware
            sampled = p.seconds
        }
        val longFrame = (p.frameMax ?: 0.0) >= 50
        val repeated = longFrame && p.seconds-stall <= 2
        if (longFrame) stall = p.seconds
        val title = when {
            repeated -> "连续卡顿"
            !p.breakFrames && base != null && (p.fps ?: base) < base*.75 -> "明显掉帧"
            watts != null && p.direction == "Discharging" && (p.watts ?: 0.0) > max(watts*1.6,watts+2) -> "放电功耗突增"
            else -> continue
        }
        if (events.lastOrNull()?.let { p.seconds-it.at < 3 && it.title == title } == true) continue
        val h = hardware?.takeIf { p.seconds-sampled <= 2.5 }
        val clues = buildList {
            if ((h?.cpu ?: 0.0) >= 90) add("整机 CPU 高负载")
            if ((h?.gpu ?: 0.0) >= 90) add("GPU 高负载")
            if ((h?.used ?: 0.0) >= 90) add("可用内存低于 10%")
            if ((h?.cpuC ?: 0.0) >= 80 || (h?.gpuC ?: 0.0) >= 80) add("芯片温度 ≥ 80 ℃")
            if ((h?.fastest ?: Double.MAX_VALUE) < (before?.fastest ?: 0.0)*.75) add("CPU 频率下降")
            if ((h?.gpuMHz ?: Double.MAX_VALUE) < (before?.gpuMHz ?: 0.0)*.75) add("GPU 频率下降")
        }
        events += Incident(p.seconds,title,clues.joinToString(" · "))
        if (events.size >= 40) break
    }
    return events
}
