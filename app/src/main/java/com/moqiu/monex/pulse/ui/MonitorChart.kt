package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moqiu.monex.pulse.monitor.*
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal enum class ChartMetric(val label: String, val unit: String) {
    Fps("FPS", "FPS"), Time("帧时间","ms"),
    Cpu("CPU 总负载","%"), Clock("CPU 频率","MHz"), CpuTemp("CPU 温度","℃"),
    Gpu("GPU 负载","%"), GpuClock("GPU 频率","MHz"), GpuTemp("GPU 温度","℃"),
    Pss("游戏内存","MiB"), Memory("内存使用率","%"),
    Efficiency("整机能效","FPS/W"), Watts("功耗", "W"), Temperature("电池温度", "℃"),
    Current("电流", "mA"), Voltage("电压", "V")
}

internal fun ChartMetric.read(h: Hardware?) = when (this) {
    ChartMetric.Cpu -> h?.cpu
    ChartMetric.Clock -> h?.fastest
    ChartMetric.CpuTemp -> h?.cpuC
    ChartMetric.Gpu -> h?.gpu
    ChartMetric.GpuClock -> h?.gpuMHz
    ChartMetric.GpuTemp -> h?.gpuC
    ChartMetric.Pss -> h?.pss
    ChartMetric.Memory -> h?.used
    else -> null
}

internal data class PlotPoint(
    val seconds: Double, val value: Double?, val series: String?,
    val gap: Boolean = false, val minimum: Double? = null, val maximum: Double? = null,
)

internal enum class PlotLink { None, Real, Bridged }

internal fun plotLink(previous: PlotPoint?, point: PlotPoint, missing: Boolean): PlotLink {
    if (previous?.value == null || point.value == null || previous.series != point.series) return PlotLink.None
    val span = point.seconds - previous.seconds
    return when {
        span <= 0 || span > (if (point.series?.startsWith("Pss") == true) 12.0 else 3.5) -> PlotLink.None
        missing || point.gap || span > 1.6 -> PlotLink.Bridged
        else -> PlotLink.Real
    }
}

internal fun capturePlot(points: List<CapturePoint>, metric: ChartMetric) =
    points.asSequence().filter { point ->
        if (metric == ChartMetric.Fps || metric == ChartMetric.Time) point.frameAttempt else point.powerAttempt
    }.map { p ->
        when (metric) {
            ChartMetric.Fps -> PlotPoint(p.seconds, p.fps, p.layer, p.breakFrames)
            ChartMetric.Watts -> PlotPoint(p.wattSeconds ?: p.seconds, p.watts, p.direction)
            ChartMetric.Time -> PlotPoint(p.seconds, p.frameMs, p.layer, p.breakFrames, p.frameMin, p.frameMax)
            ChartMetric.Temperature -> PlotPoint(p.temperatureSeconds ?: p.seconds, p.temperature, "temperature")
            ChartMetric.Current -> PlotPoint(p.currentSeconds ?: p.seconds, p.current, "current")
            ChartMetric.Voltage -> PlotPoint(p.voltageSeconds ?: p.seconds, p.voltage, "voltage")
            else -> PlotPoint(p.seconds,metric.read(p.hardware),metric.name)
        }
    }.sortedBy(PlotPoint::seconds).toList()

@Composable
internal fun MonitorChart(openFull: (() -> Unit)? = null) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var rangeIndex by rememberSaveable { mutableIntStateOf(1) }
    val ranges = listOf(15, 30, 60, 120)
    val sources by DeviceAbilities.sources.pageState()
    val metrics = if (openFull == null) ChartMetric.entries.filter { metric ->
        val source = Source.entries.find { it.name == metric.name }
        source == null || sources.second[source] in listOf(Support.Yes,Support.Missing)
    } else listOf(ChartMetric.Fps, ChartMetric.Watts)
    val metric = metrics.getOrElse(selected) { metrics.first() }
    val span = ranges[rangeIndex]
    if (openFull != null) {
        Panel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt("实时曲线", Type.Section)
                    Caption("最近 $span 秒")
                }
                ReportIconButton(Glyph.Expand, "查看全部指标与时间范围", onClick = openFull)
            }
            DisplaySegmentedTrack(metrics.map(ChartMetric::label), selected, true) { selected = it }
            LivePlot(metric, span, compact = true)
        }
    } else {
        DisplaySegmentedTrack(metrics.map(ChartMetric::label), selected, true) { selected = it }
        Panel { LivePlot(metric, span, compact = false) }
        DisplaySegmentedTrack(ranges.map { "${it}s" }, rangeIndex, true) { rangeIndex = it }
    }
}

@Composable
internal fun LivePlot(metric: ChartMetric, span: Int, compact: Boolean, core: Int? = null) {
    val samples by MonitorRuntime.chart.pageState()
    val clock = MonitorRuntime.state.pageState()
    val startedAt = clock.field { it.startedAt }
    val seconds = clock.field { it.seconds }
    val endpoint = maxOf(seconds.toDouble(), samples.lastOrNull()?.let { it.elapsedNs / 1e9 - startedAt / 1e3 } ?: 0.0)
    val points = remember(samples, metric, startedAt, core) {
        samples.asSequence().filter { if (metric == ChartMetric.Fps || metric == ChartMetric.Time) it.frameAttempt else it.powerAttempt }.map { s ->
            val timestamp = when (metric) {
                ChartMetric.Temperature -> s.temperatureAtNs
                ChartMetric.Current -> s.currentAtNs
                ChartMetric.Voltage -> s.voltageAtNs
                ChartMetric.Watts -> s.powerAtNs
                else -> null
            }
            val at = (timestamp ?: s.elapsedNs) / 1e9 - startedAt / 1e3
            val frameSeries = if (metric == ChartMetric.Fps || metric == ChartMetric.Time) {
                s.target?.let { "${it.packageName}/${it.activity}:${s.layer.orEmpty()}" }
            } else null
            when (metric) {
                ChartMetric.Fps -> PlotPoint(at, s.fps, frameSeries, s.frameGap)
                ChartMetric.Watts -> PlotPoint(at, s.watts, s.direction.name)
                ChartMetric.Time -> PlotPoint(at, s.frameIntervalsMs.lastOrNull()?.toDouble(), frameSeries,
                    s.frameGap, s.frameIntervalsMs.minOrNull()?.toDouble(), s.frameIntervalsMs.maxOrNull()?.toDouble())
                ChartMetric.Temperature -> PlotPoint(at, s.temperatureC, "temperature")
                ChartMetric.Current -> PlotPoint(at, s.currentMa, "current")
                ChartMetric.Voltage -> PlotPoint(at, s.voltageV, "voltage")
                ChartMetric.Efficiency -> PlotPoint(at, s.perWatt, s.target?.packageName)
                else -> {
                    val h = s.hardware
                    val value = when {
                        core == null -> metric.read(h)
                        h?.online?.contains(core) == false -> null
                        metric == ChartMetric.Clock -> h?.clocks?.get(core)
                        else -> h?.loads?.get(core)
                    }
                    PlotPoint((h?.at ?: s.elapsedNs)/1e9 - startedAt/1e3, value,
                        if (metric == ChartMetric.Pss) "Pss/${h?.pkg}" else metric.name)
                }
            }
        }.sortedBy(PlotPoint::seconds).toList()
    }
    if (!compact) {
        val latest = points.lastOrNull()?.takeIf { it.seconds >= endpoint - span }
        val charging = metric == ChartMetric.Watts && latest?.series == PowerDirection.Charging.name
        SectionTitle(if (charging) "充电功率" else metric.label, if (clock.field { it.running }) "最近 $span 秒" else "已停止")
        InstrumentValue(displayedNumber(latest?.value, metric).number(if (metric == ChartMetric.Watts || metric == ChartMetric.Voltage) 2 else 1),
            metric.unit, 34, true)
    }
    PerformancePlot(points, metric, endpoint - span, endpoint, live = true, compact = compact)
}

@Composable
private fun ChartLegend(metric: ChartMetric) {
    Caption(if (metric == ChartMetric.Watts) "虚线为短暂缺测 · 灰色为充电功率" else "虚线为短暂缺测")
}

@Composable
private fun PerformancePlot(
    points: List<PlotPoint>, metric: ChartMetric, start: Double, end: Double, cursor: Double? = null,
    modifier: Modifier = Modifier, live: Boolean = false, compact: Boolean = false,
) {
    val page = remember(points, start, end) {
        points.filter { it.seconds >= start - 3.5 && it.seconds <= end + 3.5 }
    }
    val values = page.filter { it.seconds in start..end && it.value != null }
    val hasData = values.isNotEmpty()
    if (!hasData) {
        StatusLine(Glyph.Pulse, "当前区间暂无样本")
        return
    }
    val colors = palette
    val measurer = rememberTextMeasurer()
    val label = TextStyle(color = colors.muted, fontSize = 11.sp, fontFeatureSettings = "tnum")
    val lower = minOf(0.0, values.minOfOrNull { it.minimum ?: it.value ?: 0.0 } ?: 0.0)
    val topValue = values.maxOfOrNull { it.maximum ?: it.value ?: 0.0 } ?: 0.0
    val step = axisStep(topValue - lower)
    val axisMin = floor(lower / step) * step
    val upper = maxOf(axisMin + step * 4, topValue)
    val span = (end - start).coerceAtLeast(.001)

    Canvas(Modifier.fillMaxWidth().height(if (live && !compact) 230.dp else 185.dp).then(modifier).semantics {
        contentDescription = "${metric.label} 曲线，${if (hasData) "单位 ${metric.unit}" else "当前区间暂无采样"}"
    }) {
        val left = maxOf(46.dp.toPx(), 42.sp.toPx())
        val right = (size.width - 8.dp.toPx()).coerceAtLeast(left + 1)
        val floorY = size.height - maxOf(26.dp.toPx(), 23.sp.toPx())
        val ceiling = 12.sp.toPx()
        fun x(t: Double) = left + ((t - start) / span).toFloat() * (right - left)
        fun y(v: Double) = floorY - ((v - axisMin) / (upper - axisMin)).toFloat() * (floorY - ceiling)
        for (i in 0..4 step 2) {
            val tick = axisMin + (upper - axisMin) * i / 4
            val row = y(tick)
            drawLine(colors.stroke.copy(alpha = .65f), Offset(left, row), Offset(right, row))
            if (hasData) drawText(measurer, tick.number(if (step < 1) 2 else if (step % 1.0 != 0.0) 1 else 0).orEmpty(),
                topLeft = Offset(0f, row - 6.sp.toPx()), style = label)
        }
        clipRect(left, ceiling - 1.dp.toPx(), right, floorY + 1.dp.toPx()) {
            var previous: PlotPoint? = null
            var missing = false
            val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
            for (point in page) {
                val v = point.value
                if (v == null) {
                    if (previous != null && point.series != previous.series) previous = null
                    missing = true
                    continue
                }
                val dot = Offset(x(point.seconds), y(v))
                val ink = if (metric == ChartMetric.Watts && point.series == PowerDirection.Charging.name) colors.muted else colors.accent
                val p = previous
                val link = plotLink(p, point, missing)
                val old = p?.value
                if (link != PlotLink.None && p != null && old != null) {
                    drawLine(ink, Offset(x(p.seconds), y(old)), dot, 1.8.dp.toPx(), StrokeCap.Round,
                        pathEffect = dash.takeIf { link == PlotLink.Bridged })
                } else drawCircle(ink, 1.5.dp.toPx(), dot)
                if (point.minimum != null && point.maximum != null && point.maximum > point.minimum) {
                    drawLine(ink.copy(alpha = .45f), Offset(dot.x, y(point.minimum)), Offset(dot.x, y(point.maximum)), 1.dp.toPx())
                }
                previous = point
                missing = false
            }
            cursor?.takeIf { it in start..end }?.let {
                drawLine(colors.muted, Offset(x(it), ceiling), Offset(x(it), floorY), 1.dp.toPx())
            }
        }
        for (i in 0..2) {
            if (i == 1 && right - left < 150.sp.toPx()) continue
            val t = start + span * i / 2
            val text = if (live && i == 2) "现在" else if (live) "−${(end - t).toInt()}s"
                else if (span < 12) "${t.number(1)}s" else elapsedLabel(t.toLong())
            val result = measurer.measure(text, label)
            val offset = (x(t) - result.size.width / 2f).coerceIn(left, maxOf(left, right - result.size.width))
            drawText(result, topLeft = Offset(offset, floorY + 6.dp.toPx()))
        }
    }
    ChartLegend(metric)
}

private fun axisStep(max: Double): Double {
    if (max <= 0) return 1.0
    val raw = max / 4
    val magnitude = 10.0.pow(floor(log10(raw)))
    return listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * magnitude >= raw } * magnitude
}
