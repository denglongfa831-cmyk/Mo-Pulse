package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal val compareMetrics = listOf("平均 FPS", "最高 FPS", "最低 FPS", "1% Low", "0.1% Low",
    "平均帧时间", "帧率波动率", "卡顿次数", "每分钟卡顿", "平均功耗", "峰值功耗", "累计能耗",
    "平均每帧能耗", "平均温度", "最高温度", "测试温升")

private val summaryMetrics = listOf("平均 FPS", "1% Low", "平均功耗", "最高温度")

internal fun CaptureReport.comparisonMetric(name: String) =
    sections.asSequence().flatMap { it.second.asSequence() }.first { it.label == name }

@Composable
internal fun ComparePage(ids: List<String>, close: () -> Unit) {
    val context = LocalContext.current
    var result by remember(ids) { mutableStateOf<List<CaptureReport>?>(null) }
    LaunchedEffect(ids) {
        result = if (ids.size in 2..4) ids.mapNotNull { runCatching { CaptureRecorder.read(context, it) }.getOrNull() }
            else emptyList()
    }
    var baseline by rememberSaveable { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var valueMetric by rememberSaveable { mutableStateOf(compareMetrics.first()) }
    var chartMetric by rememberSaveable { mutableStateOf(ChartMetric.Fps) }
    var hidden by remember { mutableStateOf(setOf<Int>()) }
    var image by rememberSaveable { mutableStateOf(false) }
    var full by rememberSaveable { mutableStateOf(false) }
    var linked by rememberSaveable { mutableStateOf(true) }
    // Keep a single dialog and back transaction as the asynchronous read completes.
    ReportDialog("性能对比", close, wide = (result?.size ?: 0) in 2..4) {
        val reports = result
        if (reports == null || reports.size !in 2..4) {
            StatusLine(Glyph.Compare, if (reports == null) "正在读取性能记录" else "至少需要两条有效性能记录", error = reports != null)
            return@ReportDialog
        }
        val overlay by produceState(emptyMap<ChartMetric, List<PlotSeries>>(), reports) {
            value = withContext(Dispatchers.Default) {
                listOf(ChartMetric.Fps, ChartMetric.Watts, ChartMetric.Time, ChartMetric.Temperature).associateWith { metric ->
                    reports.mapIndexedNotNull { index, report ->
                        reportPlot(report, metric).takeIf { points -> points.any { it.value != null } }?.let {
                            PlotSeries(report.item.displayTitle, it, index)
                        }
                    }
                }.filterValues { it.isNotEmpty() }
            }
        }
        val selectedMetric = chartMetric.takeIf(overlay::containsKey) ?: overlay.keys.firstOrNull()
        val duration = remember(reports) { (reports.maxOf { it.item.durationMs } / 1000.0).coerceAtLeast(.001) }
        val shared = rememberReportAxis(duration, ids)
        val separate = reportMetricAxes(duration, ids, ChartMetric.entries)
        val lines = overlay[selectedMetric].orEmpty().filter { it.style !in hidden }
        val base = baseline.coerceIn(reports.indices)

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DisplaySectionTitle("${reports.size} 条性能记录", Modifier.weight(1f))
            ReportIconButton(Glyph.Picture, "生成对比图片") { image = true }
        }
        if (reports.size != ids.size) StatusLine(Glyph.Info, "${ids.size - reports.size} 条记录无法读取", error = true)
        ReportTabs(listOf("指标", "曲线"), tab) { tab = it }
        DisplayCard {
            reports.forEachIndexed { index, report ->
                if (index > 0) DisplayDivider(Modifier.padding(horizontal = 12.dp))
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ColorKey(index)
                    Column(Modifier.weight(1f).padding(vertical = 3.dp)) {
                        Txt(report.item.displayTitle, Type.Body, maxLines = 2)
                        Caption("${formattedTime(report.item.startedAt)} · ${elapsedLabel(report.item.durationMs / 1000)}")
                    }
                    ReportTextButton(if (base == index) "基准" else "设为基准", emphasized = base == index) { baseline = index }
                }
            }
        }
        if (tab == 0) {
            ComparisonValues(reports, base, valueMetric) { valueMetric = it }
        } else if (selectedMetric != null) {
            ReportTabs(overlay.keys.map(ChartMetric::label), overlay.keys.indexOf(selectedMetric)) {
                chartMetric = overlay.keys.elementAt(it)
            }
            if (lines.isEmpty()) StatusLine(Glyph.Pulse, "没有可见曲线", "打开下方记录或选择其他指标。")
            else ProfessionalChart(selectedMetric, lines, if (linked) shared else separate.getValue(selectedMetric), openFull = { full = true })
            DisplayCard {
                reports.forEachIndexed { index, report ->
                    if (index > 0) DisplayDivider(Modifier.padding(horizontal = 12.dp))
                    Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        ColorKey(index)
                        Box(Modifier.weight(1f).padding(start = 9.dp)) {
                            DisplayToggleRow(report.item.displayTitle, index !in hidden) {
                                hidden = if (index in hidden) hidden - index else hidden + index
                            }
                        }
                    }
                }
                DisplayDivider(Modifier.padding(horizontal = 12.dp))
                Box(Modifier.padding(horizontal = 12.dp)) {
                    DisplayToggleRow("时间轴联动", linked) { linked = !linked }
                }
                if (hidden.isNotEmpty()) ReportTextButton("显示全部", Modifier.fillMaxWidth()) { hidden = emptySet() }
            }
        } else Caption("暂无可绘制的对比数据")
        Caption("比较结果需结合各条记录的设置、时长与测试场景。")
        if (image) {
            ReportImagePage(reports, base, close = { image = false })
        }
        if (full && selectedMetric != null) {
            ReportDialog("全屏对比曲线", { full = false }, wide = true, compact = true) {
                ReportTabs(overlay.keys.map(ChartMetric::label), overlay.keys.indexOf(selectedMetric)) {
                    chartMetric = overlay.keys.elementAt(it)
                }
                if (lines.isEmpty()) StatusLine(Glyph.Pulse, "没有可见曲线", "打开下方记录或选择其他指标。")
                else ProfessionalChart(selectedMetric, lines, if (linked) shared else separate.getValue(selectedMetric), full = true)
            }
        }
    }
}

@Composable
private fun ComparisonValues(reports: List<CaptureReport>, base: Int, selected: String, onMetric: (String) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    var choose by remember { mutableStateOf(false) }
    val cells = reports.map { it.comparisonMetric(selected) }
    val max = (cells.maxOfOrNull { abs(it.value ?: 0.0) } ?: 0.0).coerceAtLeast(.0001)
    DisplayCard {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                DisplaySectionTitle("数值对比", Modifier.weight(1f))
                ReportTextButton(selected) { choose = true }
            }
            Caption("基准 ${base + 1} · ${reports[base].item.displayTitle}")
            cells.forEachIndexed { index, metric ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorKey(index)
                    Box(Modifier.weight(1f).height(6.dp).clip(Pill).background(palette.subtle)) {
                        metric.value?.let { value ->
                            Box(Modifier.fillMaxWidth((abs(value) / max).toFloat()).fillMaxHeight().background(chartColors[index]))
                        }
                    }
                    Txt(metric.text(), Type.Label, Modifier.widthIn(min = 68.dp), align = TextAlign.End)
                }
                if (index != base) difference(cells[base], metric)?.let {
                    Caption("相差 $it", Modifier.align(Alignment.End))
                }
            }
            Spacer(Modifier.height(3.dp))
        }
    }
    DisplaySectionTitle("指标明细")
    DisplayCard {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val rowHeight = 72.dp * scale
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberGlassScrollState()).padding(horizontal = 11.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            val metrics = if (more) compareMetrics else summaryMetrics
            Column(Modifier.width(106.dp * scale)) {
                CompareCell("指标", rowHeight)
                metrics.forEach { CompareCell(it, rowHeight) }
            }
            reports.forEachIndexed { index, report ->
                Column(Modifier.width(140.dp * scale)) {
                    Row(Modifier.height(rowHeight), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ColorKey(index)
                        Txt(if (index == base) "基准" else report.item.displayTitle, Type.Label, maxLines = 2)
                    }
                    metrics.forEach { label ->
                        val metric = report.comparisonMetric(label)
                        CompareCell(metric.text(), rowHeight, if (index == base) null else difference(reports[base].comparisonMetric(label), metric))
                    }
                }
            }
        }
        DisplayDivider(Modifier.padding(horizontal = 11.dp))
        ReportRowAction(if (more) "收起指标" else "查看全部指标", Glyph.Layers, expanded = more) { more = !more }
    }
    if (choose) DisplayModal("选择对比指标", sheet = true, onDismiss = { choose = false }) { close ->
        compareMetrics.forEach { name ->
            ReportRowAction(name, Glyph.Compare, checked = name == selected) { onMetric(name); close() }
            DisplayDivider()
        }
    }
}

private fun difference(base: ReportMetric, metric: ReportMetric): String? {
    val value = metric.value ?: return null
    val original = base.value ?: return null
    val diff = value - original
    val sign = if (diff > 0) "+" else ""
    val percent = percentageDifference(original, value)
    return "$sign${diff.number(2)} ${metric.unit}" + (percent?.let {
        " · ${if (it > 0) "+" else ""}${it.number(1)}%"
    }.orEmpty())
}

@Composable
private fun ColorKey(index: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).clip(Pill).background(chartColors[index]))
        Txt("${index + 1}", Type.Label)
    }
}

@Composable
private fun CompareCell(value: String, height: androidx.compose.ui.unit.Dp, detail: String? = null) {
    Column(Modifier.fillMaxWidth().height(height)) {
        DisplayDivider()
        Txt(value, Type.Label, Modifier.padding(top = 4.dp), maxLines = 1)
        if (detail != null) Txt(detail, Type.Detail, color = palette.muted, maxLines = 2)
    }
}
