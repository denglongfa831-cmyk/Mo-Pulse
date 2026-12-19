package com.moqiu.monex.pulse.ui

import androidx.compose.ui.draw.drawWithCache
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.draw.drawBehind
import com.moqiu.monex.pulse.monitor.CaptureReport
import com.moqiu.monex.pulse.monitor.SamplingBand
import com.moqiu.monex.pulse.monitor.SamplingState
import com.moqiu.monex.pulse.monitor.PowerDirection
import com.moqiu.monex.pulse.monitor.number
import kotlin.math.abs
import kotlin.math.floor

internal class ReportAxis(val duration: Double) {
    var start by mutableDoubleStateOf(0.0)
        private set
    var span by mutableDoubleStateOf(duration)
        private set
    var cursor by mutableStateOf<Double?>(null)

    fun move(nextSpan: Double, anchor: Double = .5, shift: Double = 0.0) {
        val size = nextSpan.coerceIn(minOf(1.0, duration), duration)
        start = (start + (span - size) * anchor - shift).coerceIn(0.0, duration - size)
        span = size
    }

    fun reset() { span = duration; start = 0.0; cursor = null }
}

private val reportAxisSaver = listSaver<ReportAxis, Double>(
    save = { axis -> listOf(axis.duration, axis.start, axis.span, axis.cursor ?: -1.0) },
    restore = { saved ->
        ReportAxis(saved[0]).apply {
            move(saved[2], anchor = 0.0, shift = -saved[1])
            cursor = saved[3].takeIf { it >= 0.0 }
        }
    },
)

@Composable
internal fun rememberReportAxis(duration: Double, scope: Any): ReportAxis =
    rememberSaveable(duration, scope, saver = reportAxisSaver) { ReportAxis(duration) }

@Composable
internal fun reportMetricAxes(duration: Double, scope: Any, metrics: List<ChartMetric>): Map<ChartMetric, ReportAxis> =
    metrics.associateWith { metric ->
        androidx.compose.runtime.key(metric) { rememberReportAxis(duration, scope) }
    }


internal data class PlotSeries(val title: String, val points: List<PlotPoint>, val style: Int = 0, val bands: List<SamplingBand> = emptyList())

internal val chartColors = listOf(Color(0xff007AFF), Color(0xff8958D6), Color(0xffd99357), Color(0xffad79cc))

internal fun reportPlot(report: CaptureReport, metric: ChartMetric): List<PlotPoint> {
    val points = capturePlot(report.capture.points, metric)
    if (!report.isolated && metric != ChartMetric.Fps && metric != ChartMetric.Time) return points
    val cuts = report.bands.filter { it.state == SamplingState.Interference || report.isolated && it.state == SamplingState.Uncertain }.flatMap { listOf(it.from, it.to) }
    if (cuts.isEmpty()) return points
    // Segment before downsampling so that even a short interruption cannot become a dashed bridge.
    var section = 0
    return points.map { point ->
        while (section < cuts.size && cuts[section] <= point.seconds) section++
        point.copy(series = "${point.series}:$section")
    }
}

internal fun List<PlotPoint>.lowerBound(time: Double): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].seconds < time) low = mid + 1 else high = mid
    }
    return low
}

internal fun List<PlotPoint>.nearest(time: Double): PlotPoint? {
    val at = lowerBound(time)
    return (maxOf(0, at - 4)..minOf(lastIndex, at + 4)).asSequence().map { this[it] }
        .filter { it.value != null && abs(it.seconds - time) <= .65 }
        .minByOrNull { abs(it.seconds - time) }
}

/** Groups only contiguous observations. Keeps original extrema, visible gaps and stable stroke positions. */
internal fun reducedPlot(points: List<PlotPoint>, start: Double, span: Double, bins: Int): List<Pair<PlotPoint, PlotLink>> {
    val result = ArrayList<Pair<PlotPoint, PlotLink>>()
    // Real links have strictly increasing timestamps. Retain the indices
    // of the same four extrema, including the first occurrence of ties.
    var first = -1
    var low = -1
    var high = -1
    var last = -1
    var previous: PlotPoint? = null
    var missing = false
    var group = Int.MIN_VALUE
    var incoming = PlotLink.None
    fun flush() {
        if (first < 0) return
        result.add(points[first] to incoming)
        val earlier = minOf(low, high)
        val later = maxOf(low, high)
        if (earlier > first && earlier < last) result.add(points[earlier] to PlotLink.Real)
        if (later != earlier && later > first && later < last) result.add(points[later] to PlotLink.Real)
        if (last != first) result.add(points[last] to PlotLink.Real)
        first = -1
    }
    val from = (points.lowerBound(start) - 1).coerceAtLeast(0)
    val until = (points.lowerBound(start + span) + 1).coerceAtMost(points.size)
    for (index in from until until) {
        val point = points[index]
        if (point.value == null) {
            if (previous != null && previous.series != point.series) previous = null
            missing = true
            continue
        }
        val link = plotLink(previous, point, missing)
        val bin = floor((point.seconds - start) / span * bins).toInt()
        if (link != PlotLink.Real || bin != group) {
            flush()
            incoming = link
            group = bin
        }
        if (first < 0) {
            first = index
            low = index
            high = index
        } else {
            val min = points[low]
            val max = points[high]
            if ((point.minimum ?: point.value) < (min.minimum ?: min.value!!)) low = index
            if ((point.maximum ?: point.value) > (max.maximum ?: max.value!!)) high = index
        }
        last = index
        previous = point
        missing = false
    }
    flush()
    return result
}

@Composable
internal fun ReportDialog(
    title: String, close: () -> Unit, wide: Boolean = false, compact: Boolean = false,
    canClose: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // ComponentDialog owns a distinct dispatcher. Register inside that window
    // and leave its caller mounted underneath, including nested chart previews.
    // Prepare the first off-screen pose before the dialog can draw. Register
    // with the owner's theme so both windows stay reduced through settlement.
    val motion = remember { PageMotion("owner") }
    val entry = remember(motion) { checkNotNull(motion.beginEntry("report")) }
    TrackGlassActivity { motion.moving }
    val owner = LocalReportWindows.current
    DisposableEffect(owner) {
        if (owner != null) owner.intValue++
        onDispose { if (owner != null) owner.intValue-- }
    }
    Dialog(onDismissRequest = {}, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        dismissOnBackPress = false, dismissOnClickOutside = false,
    )) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            window?.setWindowAnimations(0)
        }
        LaunchedEffect(motion) { motion.completeEntry(entry) }
        val requestClose = PageBackHandler(motion, "report", "owner", canClose, close)
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Box(Modifier.fillMaxSize().drawBehind {
            drawRect(Color.Black, alpha = motion.dim)
        }) {
            PageLayer(motion, foreground = true) {
                val scroll = rememberGlassScrollState()
                PageBackdrop(settled = !motion.moving, separateWindow = true) {
                    Box(Modifier.fillMaxSize().imePadding()) {
                        PulsePage(
                            title = title, bottom = bottom, compact = compact, scroll = scroll,
                            contentWidth = if (wide) 1080.dp else 680.dp,
                            actions = { ToolbarButton(Glyph.Close, "关闭", requestClose) }, content = content,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfessionalChart(
    metric: ChartMetric, series: List<PlotSeries>, axis: ReportAxis, full: Boolean = false,
    openFull: (() -> Unit)? = null,
) {
    val colors = palette
    val density = LocalDensity.current
    val inset = with(density) { maxOf(46.dp.toPx(), 44.sp.toPx()) }
    val margin = with(density) { 13.dp.toPx() }
    val measure = rememberTextMeasurer()
    val canReset by remember(axis) {
        derivedStateOf { axis.span != axis.duration || axis.start != 0.0 || axis.cursor != null }
    }
    val refs = remember(series) {
        var count = 0
        var total = 0.0
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (point in series.singleOrNull()?.points.orEmpty()) {
            val value = point.value ?: continue
            low = minOf(low, point.minimum ?: value)
            high = maxOf(high, point.maximum ?: value)
            total += value
            count++
        }
        if (count == 0) emptyList() else listOf(low, total / count, high)
    }
    DisplayCard {
        Column(Modifier.padding(start = 10.dp, end = 9.dp, top = 3.dp, bottom = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Txt(metric.label, Type.Body)
                    if (metric.label != metric.unit) Caption(metric.unit)
                }
                ReportIconButton(Glyph.Reset, "复位曲线",
                    enabled = canReset) { axis.reset() }
                if (openFull != null) ReportIconButton(Glyph.Expand, "全屏查看${metric.label}", onClick = openFull)
            }
            if (refs.isNotEmpty()) {
                FlowRow(Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("最低", "均值", "最高").forEachIndexed { i, title ->
                        Txt("$title ${refs[i].number(2)}", Type.Label, color = if (i == 1) colors.link else colors.muted)
                    }
                }
            }
            val height = if (full) (LocalConfiguration.current.screenHeightDp - 155).coerceIn(210, 560).dp else 226.dp
            val modifier = Modifier.fillMaxWidth().height(height).semantics {
                contentDescription = "${metric.label}曲线，单位${metric.unit}。长按定位，双指缩放"
            }.pointerInput(axis, inset, margin) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var travel = Offset.Zero
                    var dragging = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) break
                        val pan = event.calculatePan()
                        travel += pan
                        if (event.changes.count { it.pressed } > 1 ||
                            abs(travel.x) > viewConfiguration.touchSlop && abs(travel.x) > abs(travel.y)) dragging = true
                        if (dragging) {
                            val width = (size.width - inset - margin).coerceAtLeast(1f)
                            val center = event.calculateCentroid().x
                            if (center.isFinite()) {
                                val old = axis.span
                                axis.move(old / event.calculateZoom().coerceAtLeast(.1f),
                                    ((center - inset) / width).coerceIn(0f, 1f).toDouble(), pan.x / width * old)
                                if (axis.cursor != null) axis.cursor = axis.start + ((center - inset) / width).coerceIn(0f, 1f) * axis.span
                            }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.pointerInput(axis, inset, margin) {
                fun locate(x: Float) {
                    val width = (size.width - inset - margin).coerceAtLeast(1f)
                    axis.cursor = axis.start + ((x - inset) / width).coerceIn(0f, 1f) * axis.span
                }
                detectTapGestures(onTap = { locate(it.x) }, onLongPress = { locate(it.x) })
            }
            Spacer(modifier.drawWithCache {
                val start = axis.start
                val span = axis.span
                val end = start + span
                val left = inset
                val right = (size.width - margin).coerceAtLeast(left + 1)
                val top = 12.sp.toPx()
                val bottom = size.height - maxOf(28.dp.toPx(), 24.sp.toPx())
                val visible = series.map { reducedPlot(it.points, start, span, ((right - left) / 3).toInt().coerceAtLeast(1)) }
                var lo = refs.minOrNull() ?: Double.POSITIVE_INFINITY
                var hi = refs.maxOrNull() ?: Double.NEGATIVE_INFINITY
                visible.forEach { line -> line.forEach { (p, _) ->
                    lo = minOf(lo, p.minimum ?: p.value!!); hi = maxOf(hi, p.maximum ?: p.value!!)
                } }
                if (!lo.isFinite() || !hi.isFinite()) { lo = 0.0; hi = 1.0 }
                val space = ((hi - lo) * .06).coerceAtLeast(if (hi == lo) maxOf(abs(hi) * .025, .1) else .00001)
                lo -= space
                hi += space
                fun x(t: Double) = left + ((t - start) / span).toFloat() * (right - left)
                fun y(v: Double) = bottom - ((v - lo) / (hi - lo)).toFloat() * (bottom - top)
                val axisStyle = TextStyle(color = colors.muted, fontSize = 11.sp, fontFeatureSettings = "tnum")
                val axisDigits = if (hi - lo < 1) 2 else if (hi - lo < 20) 1 else 0
                val dashed = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                onDrawBehind {
                    for (row in 0..2) {
                        val v = lo + (hi - lo) * row / 2
                        val display = measure.measure(v.number(axisDigits).orEmpty(), style = axisStyle)
                        drawLine(colors.stroke.copy(alpha = .65f), Offset(left, y(v)), Offset(right, y(v)))
                        drawText(display, topLeft = Offset((left - display.size.width - 6.dp.toPx()).coerceAtLeast(0f),
                            (y(v) - display.size.height / 2).coerceAtLeast(0f)))
                    }
                    val labelWidth = measure.measure(chartTime(end, span), style = axisStyle).size.width + 20.dp.toPx()
                    val subdivisions = ((right - left) / labelWidth).toInt().coerceIn(1, 4)
                    for (i in 0..subdivisions) {
                        val t = start + span * i / subdivisions
                        val display = measure.measure(chartTime(t, span), style = axisStyle)
                        val labelX = (x(t) - display.size.width / 2f).coerceIn(0f, (size.width - display.size.width).coerceAtLeast(0f))
                        drawText(display, topLeft = Offset(labelX, bottom + 7.dp.toPx()))
                    }
                    clipRect(left, top - 1f, right, bottom + 1f) {
                        series.singleOrNull()?.bands?.forEach { band ->
                            if (band.state == SamplingState.Interference && band.to > start && band.from < end) {
                                val a = x(maxOf(start, band.from))
                                val b = x(minOf(end, band.to))
                                drawRect(Color(0x22FF9500), Offset(a, top),
                                    androidx.compose.ui.geometry.Size((b - a).coerceAtLeast(1f), bottom - top))
                            }
                        }
                        for (ref in refs) drawLine(colors.muted.copy(alpha = .30f), Offset(left, y(ref)), Offset(right, y(ref)), pathEffect = dashed)
                        series.forEachIndexed { i, item ->
                            var last: Offset? = null
                            val tint = chartColors[item.style % chartColors.size]
                            val style = when (item.style) {
                                1 -> PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 3.dp.toPx()))
                                2 -> PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
                                3 -> PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 3.dp.toPx(), 3.dp.toPx(), 3.dp.toPx()))
                                else -> null
                            }
                            for ((p, link) in visible[i]) {
                                val dot = Offset(x(p.seconds), y(p.value!!))
                                val ink = if (metric == ChartMetric.Watts && p.series == PowerDirection.Charging.name) tint.copy(alpha = .45f) else tint
                                val prior = last
                                if (prior != null && link != PlotLink.None) drawLine(ink, prior, dot, 1.8.dp.toPx(),
                                    pathEffect = if (link == PlotLink.Bridged) dashed else style)
                                else drawCircle(ink, 1.6.dp.toPx(), dot)
                                if (p.minimum != null && p.maximum != null && p.minimum < p.maximum)
                                    drawLine(ink.copy(alpha = .5f), Offset(dot.x, y(p.minimum)), Offset(dot.x, y(p.maximum)))
                                last = dot
                            }
                        }
                        axis.cursor?.takeIf { it in start..end }?.let { at ->
                            drawLine(colors.muted, Offset(x(at), top), Offset(x(at), bottom))
                            val p = series.firstOrNull()?.points?.nearest(at)
                            p?.value?.let { v ->
                                drawLine(colors.muted, Offset(left, y(v)), Offset(right, y(v)))
                                drawCircle(chartColors[series.first().style], 3.dp.toPx(), Offset(x(p.seconds), y(v)))
                            }
                        }
                    }
                }
            })
            CursorReadout(axis, series, metric)
            Caption(if (metric == ChartMetric.Watts) "短虚线为短时缺测 · 淡色为充电" else "短虚线为短时缺测",
                Modifier.padding(horizontal = 4.dp))
        }
    }
}


private fun chartTime(seconds: Double, span: Double): String {
    if (span < 60) return "${seconds.number(if (span < 10) 1 else 0)}s"
    val total = seconds.toLong()
    val minutes = total / 60
    val remainder = (total % 60).toString().padStart(2, '0')
    return if (minutes < 60) "$minutes:$remainder"
    else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$remainder"
}

@Composable
private fun CursorReadout(axis: ReportAxis, series: List<PlotSeries>, metric: ChartMetric) {
    axis.cursor?.takeIf { it in axis.start..(axis.start + axis.span) }?.let { at ->
        Column(Modifier.padding(horizontal = 4.dp, vertical = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Caption("定位 ${at.number(2)} s")
            series.forEach { line ->
                val p = line.points.nearest(at)
                InfoRow(if (series.size > 1) "${line.style + 1} · ${line.title}" else line.title, "${p?.seconds.number(2)?.plus(" s · ").orEmpty()}${p?.value.number(2) ?: "—"} ${metric.unit}")
            }
        }
    }
}
