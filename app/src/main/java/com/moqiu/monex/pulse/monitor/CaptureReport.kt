package com.moqiu.monex.pulse.monitor


import android.content.Context
import android.database.Cursor
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import com.moqiu.monex.pulse.device.panelRate
import kotlin.math.ceil
import kotlin.math.sqrt

internal val reportMigration = listOf(
    "ALTER TABLE captures ADD COLUMN device_model TEXT",
    "ALTER TABLE captures ADD COLUMN width_px INTEGER",
    "ALTER TABLE captures ADD COLUMN height_px INTEGER",
    "ALTER TABLE captures ADD COLUMN density_dpi INTEGER",
    "ALTER TABLE captures ADD COLUMN refresh_hz REAL",
    "ALTER TABLE captures ADD COLUMN title TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE captures ADD COLUMN notes TEXT NOT NULL DEFAULT ''",
    "ALTER TABLE captures ADD COLUMN favorite INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE readings ADD COLUMN current_ma REAL",
    "ALTER TABLE readings ADD COLUMN voltage_v REAL",
    "ALTER TABLE readings ADD COLUMN power_window_s INTEGER",
    "ALTER TABLE readings ADD COLUMN current_at_ns INTEGER",
    "ALTER TABLE readings ADD COLUMN voltage_at_ns INTEGER",
    "ALTER TABLE readings ADD COLUMN temperature_at_ns INTEGER",
    "ALTER TABLE readings ADD COLUMN power_at_ns INTEGER",
    "ALTER TABLE intervals ADD COLUMN presented_ns INTEGER",
    "ALTER TABLE intervals ADD COLUMN presented_elapsed_ns INTEGER",
)

internal data class CaptureEnvironment(
    val device: String?, val width: Int?, val height: Int?, val dpi: Int?, val hz: Double?,
) {
    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context): CaptureEnvironment {
            val model = listOf(Build.MANUFACTURER, Build.MODEL).filter { it.isNotBlank() && it != "unknown" }
                .distinct().joinToString(" ").ifBlank { null }
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val metrics = DisplayMetrics()
            display?.getRealMetrics(metrics)
            return CaptureEnvironment(model, metrics.widthPixels.takeIf { it > 0 },
                metrics.heightPixels.takeIf { it > 0 }, metrics.densityDpi.takeIf { it > 0 },
                display?.mode?.panelRate()?.toDouble())
        }
    }
}

internal data class ReportMetric(val label: String, val value: Double?, val unit: String, val precision: Int = 2) {
    fun text() = value.number(precision)?.let { if (unit.isBlank()) it else "$it $unit" } ?: "—"
}

internal data class CaptureReport(
    val capture: CaptureDetail, val environment: CaptureEnvironment, val frameCount: Long, val powerSeconds: Double,
    val score: SmoothScore? = null, val incidents: List<Incident> = emptyList(),
    val peakMemory: Double? = null,
    val bands: List<SamplingBand> = emptyList(), val isolated: Boolean = false,
    val frames: List<ReportMetric>, val power: List<ReportMetric>, val temperature: List<ReportMetric>,
) {
    val item get() = capture.item
    val sections get() = listOf("帧率" to frames, "电池侧放电功耗" to power, "电池温度" to temperature)
}

internal data class PowerSegment(val start: Long, val end: Long, val first: Double, val last: Double) {
    fun joules(from: Long = start, to: Long = end): Double {
        fun at(ns: Long) = first + (last - first) * (ns - start).toDouble() / (end - start)
        return (at(from) + at(to)) * .5 * ((to - from) / 1e9)
    }
}

internal fun dischargingSegment(
    start: Long, end: Long, first: Double?, last: Double?,
): PowerSegment? = if (first != null && last != null && end - start in 1..3_500_000_000L)
    PowerSegment(start, end, first, last) else null

internal fun percentileIndex(count: Long, percentile: Double): Long =
    (ceil(count * percentile).toLong() - 1).coerceAtLeast(0)

internal fun percentageDifference(base: Double?, comparison: Double?): Double? =
    if (base == null || base == 0.0 || comparison == null) null else (comparison - base) / kotlin.math.abs(base) * 100

internal fun CaptureStorage.report(id: String, plots: Boolean, raw: Boolean = false): CaptureReport? {
    val db = readableDatabase
    val args = arrayOf(id)
    val (env, started, isolated) = db.rawQuery("""
        SELECT device_model,width_px,height_px,density_dpi,refresh_hz,started_elapsed,isolated FROM captures WHERE id=?
    """.trimIndent(), args).use {
        if (!it.moveToFirst()) return null
        Triple(CaptureEnvironment(it.getString(0), it.intValue(1), it.intValue(2), it.intValue(3), it.value(4)),
            it.getLong(5) * 1_000_000, it.getInt(6) != 0)
    }
    // In new sessions raw mode only changes the target frame plot. Summaries always stay isolated.
    val legacyRaw = raw && !isolated
    val filter = frameFilter(legacyRaw)
    val fps = fpsColumn(legacyRaw)
    val info = detail(id, plots, legacyRaw, rawPlot = raw) ?: return null
    val timeline = SamplingTimeline()
    db.rawQuery("SELECT at_ns,state FROM sampling_marks WHERE capture=? ORDER BY at_ns", args).use {
        while (it.moveToNext()) timeline.add(SamplingMark(it.getLong(0), SamplingState.valueOf(it.getString(1))))
    }
    val total = db.rawQuery("""
        SELECT COUNT(*),AVG(span),SUM(span),SUM(span>=50),SUM(span>=100)
        FROM intervals WHERE $filter AND capture=?
    """.trimIndent(), args).use { row ->
        row.moveToFirst()
        FrameTotals(row.getLong(0), row.value(1), row.value(2), row.value(3), row.value(4))
    }
    fun percentile(p: Double) = if (total.count > 0) db.rawQuery(
        "SELECT span FROM intervals WHERE $filter AND capture=? ORDER BY span LIMIT 1 OFFSET ?",
        arrayOf(id, percentileIndex(total.count, p).toString()),
    ).use { if (it.moveToFirst()) it.getDouble(0) else null } else null
    fun low(ratio: Double, minimum: Long) = if (total.count >= minimum) db.rawQuery(
        "SELECT AVG(span) FROM (SELECT span FROM intervals WHERE $filter AND capture=? ORDER BY span DESC LIMIT ?)",
        arrayOf(id, ceil(total.count * ratio).toLong().toString()),
    ).use { it.moveToFirst(); it.value(0)?.takeIf { ms -> ms > 0 }?.let { ms -> 1000 / ms } } else null

    val variance = db.rawQuery("""
        SELECT AVG($fps),AVG(($fps)*($fps)),AVG(CASE WHEN direction='Discharging' THEN watts END),
            MAX(CASE WHEN direction='Discharging' THEN watts END),MIN(CASE WHEN direction='Discharging' THEN watts END),
            AVG(CASE WHEN direction='Discharging' THEN watts*watts END)
        FROM capture_stats WHERE capture=?
    """.trimIndent(), args).use { row ->
        row.moveToFirst(); List(6, row::value)
    }
    fun deviation(mean: Double?, squares: Double?) =
        if (mean == null || squares == null) null else sqrt((squares - mean * mean).coerceAtLeast(0.0))
    val fpsDeviation = deviation(variance[0], variance[1])
    val segments = db.rawQuery("""
        SELECT COALESCE(power_at_ns,sampled_at,elapsed),watts,direction,power_window_s,power_source FROM capture_stats
        WHERE capture=? AND power_attempt=1 ORDER BY 1
    """.trimIndent(), args).use { row ->
        buildList {
            var time = 0L
            var watts: Double? = null
            while (row.moveToNext()) {
                val next = row.getLong(0)
                val reading = row.value(1).takeIf { row.getString(2) == "Discharging" && row.isNull(3) &&
                    row.getString(4)?.contains("charge_counter", ignoreCase = true) != true }
                if (!isolated || timeline.mask(time, next + 1) == 0)
                    dischargingSegment(time, next, watts, reading)?.let(::add)
                time = next
                watts = reading
            }
        }
    }
    val end = started + info.item.durationMs * 1_000_000
    var energy = 0.0
    var powerSeconds = 0.0
    for (segment in segments) {
        val a = maxOf(started, segment.start)
        val b = minOf(end, segment.end)
        if (b > a) {
            energy += segment.joules(a, b)
            powerSeconds += (b - a) / 1e9
        }
    }
    val paired = if (segments.isEmpty()) null else db.rawQuery("""
        SELECT presented_elapsed_ns,span FROM intervals
        WHERE $filter AND capture=? AND presented_elapsed_ns IS NOT NULL ORDER BY presented_elapsed_ns
    """.trimIndent(), args).use { row ->
        val aligned = AlignedFrames(segments)
        while (row.moveToNext()) {
            val to = row.getLong(0)
            val from = to - (row.getDouble(1) * 1_000_000).toLong()
            if (from >= started && to <= end) aligned.accept(from,to)
        }
        aligned.result()
    }
    fun edge(latest: Boolean): Double? {
        val direction = if (latest) "DESC" else "ASC"
        return db.rawQuery("""
            SELECT temperature,COALESCE(temperature_at_ns,sampled_at,elapsed) FROM capture_stats
            WHERE capture=? AND temperature IS NOT NULL ORDER BY elapsed $direction LIMIT 1
        """.trimIndent(), args).use { row ->
            if (!row.moveToFirst()) null else row.getDouble(0).takeIf {
                kotlin.math.abs(row.getLong(1) - if (latest) end else started) <= 3_500_000_000L
            }
        }
    }
    val firstTemp = edge(false)
    val lastTemp = edge(true)
    val coveredFrameSeconds = total.millis?.div(1000.0)?.takeIf { it > 0 }
    val energyWh = energy.takeIf { powerSeconds > 0 }?.div(3600)
    val target = db.rawQuery("SELECT target_fps FROM captures WHERE id=?",args).use {
        if (it.moveToFirst()) it.intValue(0) else null
    }
    val lowOne = low(.01,100)
    val duration = info.item.durationMs/1000.0
    val covered = coveredFrameSeconds ?: 0.0
    val score = if (isolated && info.validTemperature >= 5 && info.validFps >= 15 && total.count >= 300)
        smoothScore(target,covered,covered/duration,info.item.averageFps,fpsDeviation,lowOne,total.stutters,info.temperaturePeak)
        else null
    return CaptureReport(info, env, total.count, powerSeconds, bands = timeline.bands(started, end), isolated = isolated,
        score = score, peakMemory = info.points.maxOfOrNull { it.hardware?.pss ?: 0.0 }?.takeIf { it > 0 },
        incidents = if (!raw) incidents(info.points,target,info.item.averageFps,variance[2]) else emptyList(),
        frames = listOf(
            ReportMetric("平均 FPS", info.item.averageFps, "FPS"),
            ReportMetric("最高 FPS", info.maxFps, "FPS"),
            ReportMetric("最低 FPS", info.minFps, "FPS"),
            ReportMetric("1% Low", lowOne, "FPS"),
            ReportMetric("0.1% Low", low(.001, 1000), "FPS"),
            ReportMetric("平均帧时间", total.average, "ms"),
            ReportMetric("P95 帧时间", percentile(.95), "ms"),
            ReportMetric("P99 帧时间", percentile(.99), "ms"),
            ReportMetric("FPS 标准差", fpsDeviation, "FPS"),
            ReportMetric("帧率波动率", variance[0]?.takeIf { it > 0 }?.let { avg -> fpsDeviation?.times(100)?.div(avg) }, "%"),
            ReportMetric("卡顿次数", total.stutters, "次", 0),
            ReportMetric("严重卡顿", total.severe, "次", 0),
            ReportMetric("每分钟卡顿", coveredFrameSeconds?.let { sec -> total.stutters?.times(60)?.div(sec) }, "次/min"),
        ), power = listOf(
            ReportMetric("平均功耗", variance[2], "W"),
            ReportMetric("峰值功耗", variance[3], "W"),
            ReportMetric("最低功耗", variance[4], "W"),
            ReportMetric("累计能耗", energyWh, "Wh", 4),
            ReportMetric("累计能耗", energyWh?.times(1000), "mWh"),
            ReportMetric("功耗标准差", deviation(variance[2], variance[5]), "W"),
            ReportMetric("平均每帧能耗", paired?.mj, "mJ/帧"),
            ReportMetric("整机每瓦帧率", paired?.fpsW, "FPS/W"),
        ), temperature = listOf(
            ReportMetric("开始温度", firstTemp, "℃", 1),
            ReportMetric("结束温度", lastTemp, "℃", 1),
            ReportMetric("平均温度", info.temperatureAvg, "℃", 1),
            ReportMetric("最高温度", info.temperaturePeak, "℃", 1),
            ReportMetric("最低温度", info.temperatureMin, "℃", 1),
            ReportMetric("测试温升", if (firstTemp != null && lastTemp != null) lastTemp - firstTemp else null, "℃", 1),
        ))
}

private data class FrameTotals(val count: Long, val average: Double?, val millis: Double?,
                               val stutters: Double?, val severe: Double?)
internal fun Cursor.value(index: Int) = if (isNull(index)) null else getDouble(index)
private fun Cursor.intValue(index: Int) = if (isNull(index)) null else getInt(index)
