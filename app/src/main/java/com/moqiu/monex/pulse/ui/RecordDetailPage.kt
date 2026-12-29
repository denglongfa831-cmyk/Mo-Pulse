package com.moqiu.monex.pulse.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ReportAction { Edit, Image, Export, Delete, Help }

@Composable
internal fun RecordDetailPage(id: String, onDeleted: () -> Unit, onCompare: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by CaptureRecorder.history.pageState()
    var loaded by remember(id) { mutableStateOf(false) }
    var report by remember(id) { mutableStateOf<CaptureReport?>(null) }
    var action by rememberSaveable(id) { mutableStateOf<ReportAction?>(null) }
    var more by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var raw by rememberSaveable(id) { mutableStateOf(false) }
    LaunchedEffect(id, raw) {
        report = runCatching { CaptureRecorder.read(context, id, raw = raw) }.getOrNull()
        loaded = true
    }
    val result = report ?: run {
        StatusLine(if (loaded) Glyph.Info else Glyph.Pulse, if (loaded) "无法读取这条性能记录" else "正在计算报告", error = loaded)
        return
    }
    val item = history.find { it.id == id } ?: result.item
    val capture = result.capture
    val summary = remember(result) {
        listOf(
            result.frames.first { it.label == "平均 FPS" }.copy(label = "平均帧率"),
            result.frames.first { it.label == "1% Low" },
            result.power.first { it.label == "平均功耗" },
            result.power.first { it.label == "整机每瓦帧率" },
            ReportMetric("游戏峰值 PSS",result.peakMemory,"MiB",0),
            result.temperature.first { it.label == "最高温度" }.copy(label = "最高电池温度"),
        ).filter { it.value != null }
    }

    Row(Modifier.fillMaxWidth().padding(start = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RecordedAppIcon(item.packageName, 45.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(item.displayTitle, Type.Section, maxLines = 2)
            if (item.title.isNotBlank()) Caption(item.label)
            Caption(formattedTime(item.startedAt))
            result.environment.device?.let { Caption(it) }
        }
        ReportIconButton(Glyph.Star, if (item.favorite) "取消收藏" else "收藏性能记录", selected = item.favorite) {
            scope.launch {
                if (!CaptureRecorder.annotate(context, id, item.title, item.notes, !item.favorite)) failure = "无法更新收藏"
            }
        }
        Box {
            ReportMenu(more, { more = it }, 2, "更多报告操作") {
                ReportRowAction("编辑记录与备注", Glyph.Edit) { more = false; action = ReportAction.Edit }
                DisplayDivider(Modifier.padding(horizontal = 12.dp))
                ReportRowAction("删除性能记录", Glyph.Trash, dangerous = true) { more = false; action = ReportAction.Delete }
            }
        }
    }
    DisplayCard {
        Column(Modifier.padding(Rhythm.inset), verticalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
            SectionTitle(if (capture.interrupted) "记录中断" else "记录时长", elapsedLabel(item.durationMs / 1000))
            result.score?.let { score ->
                InstrumentValue(score.points.toString(),score.grade,42,true)
                ReportDisclosure("流畅度评分",Glyph.Info,"目标 "+score.target+" FPS",
                    lines = score.parts.map { it.key to (it.value.number(1)+" 分") } + listOf(
                        "达成率与低帧" to "平均帧率、1% Low 各除以目标帧率，上限 100%",
                        "线性扣分" to "波动率 0–30%，每分钟 ≥50 ms 帧 0–30 次，电池峰温 38–48 ℃"))
            }
            if (result.bands.isNotEmpty()) {
                val interference = result.bands.filter { it.state == SamplingState.Interference }.sumOf { it.to - it.from }
                val uncertain = result.bands.filter { it.state == SamplingState.Uncertain }.sumOf { it.to - it.from }
                val valid = if (result.isolated) result.bands.filter { it.state == SamplingState.Clear }.sumOf { it.to - it.from }
                    else (item.durationMs / 1000.0 - interference).coerceAtLeast(0.0)
                InfoRow("有效时长", "${valid.number(1)} 秒")
                InfoRow("干扰时长", "${interference.number(1)} 秒")
                if (uncertain >= .1) InfoRow("不确定", "${uncertain.number(1)} 秒")
                DisplayToggleRow(if (result.isolated) "原始帧率曲线" else "原始统计", raw) { raw = !raw }
            }
            DisplayDivider()
            AdaptiveColumns(minCell = 120.dp) {
                summary.take(2).forEach { ReportCoreMetric(it, Modifier.weight(1f)) }
            }
            DisplayDivider()
            summary.drop(2).forEach { InfoRow(it.label, it.text()) }
        }
        DisplayDivider(Modifier.padding(horizontal = Rhythm.inset))
        ShortcutGrid(listOf(
            Shortcut(Glyph.Compare, "加入对比") { onCompare(id) },
            Shortcut(Glyph.Picture, "报告图片") { action = ReportAction.Image },
            Shortcut(Glyph.Export, "导出 CSV") { action = ReportAction.Export },
        ))
    }
    failure?.let { StatusLine(Glyph.Info, it, error = true) }
    ReportCurveSection(result, item)
    if (result.incidents.isNotEmpty()) Module("异常时刻","同步变化仅供参考") {
        var expanded by remember { mutableStateOf(false) }
        result.incidents.take(if (expanded) 40 else 4).forEach {
            InfoRow(elapsedLabel(it.at.toLong()),it.title,it.detail.ifEmpty { null })
        }
        if (result.incidents.size > 4) ReportTextButton(if (expanded) "收起" else "展开全部") { expanded = !expanded }
    }
    if (item.notes.isNotBlank()) {
        StatusLine(Glyph.Edit, "测试备注", item.notes)
    }
    val env = result.environment
    val quality = listOf(
        "帧率覆盖率" to coverage(capture.validFps, capture.fpsAttempts),
        "功耗覆盖率" to coverage(capture.validPower, capture.powerAttempts),
        "有效温度样本" to capture.validTemperature.toString(),
        "有效逐帧间隔" to result.frameCount.toString(),
        "放电能耗积分时长" to (result.powerSeconds.takeIf { it > 0 }.number(1)?.let { "$it s" } ?: "—"),
    )
    var analysis by rememberSaveable(id) { mutableIntStateOf(0) }
    Module("性能分析") {
        val tabs = (result.sections.map { it.second.any { metric -> metric.value != null } } + true)
            .mapIndexedNotNull { i, present -> i.takeIf { present } }
        val section = analysis.takeIf { it in tabs } ?: tabs.first()
        ReportTabs(tabs.map { listOf("帧率","能耗","温度","采样")[it] },tabs.indexOf(section)) { analysis = tabs[it] }
        val rows = when (section) {
            0 -> metricRows(result.frames)
            1 -> metricRows(result.power)
            2 -> metricRows(result.temperature)
            else -> quality
        }
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) DisplayDivider()
            InfoRow(label, value)
        }
        DisplayDivider()
        ReportRowAction("指标口径", Glyph.Info) { action = ReportAction.Help }
    }
    DisplayCard {
        ReportDisclosure("测试环境", Glyph.Device, env.device, lines = listOf(
            "应用包名" to (item.packageName ?: "—"),
            "测试设备" to (env.device ?: "—"),
            "逻辑分辨率" to if (env.width != null && env.height != null) "${env.width} × ${env.height}" else "—",
            "逻辑 DPI" to (env.dpi?.toString() ?: "—"),
            "记录开始时刷新率" to (env.hz.number(2)?.let { "$it Hz" } ?: "—"),
        ))
    }
    when (action) {
        ReportAction.Edit -> EditHistory(item, { action = null }) { title, note ->
            scope.launch {
                if (CaptureRecorder.annotate(context, id, title, note, item.favorite)) action = null
                else failure = "无法保存备注"
            }
        }
        ReportAction.Image -> ReportImagePage(listOf(result.copy(capture = capture.copy(item = item))), close = { action = null })
        ReportAction.Export -> ExportDataDialog(listOf(id)) { action = null }
        ReportAction.Delete -> ConfirmDelete(1, { action = null }) {
            action = null
            scope.launch {
                if (CaptureRecorder.delete(context, setOf(id))) onDeleted()
                else failure = "无法删除这条性能记录"
            }
        }
        ReportAction.Help -> ReportDialog("指标口径", { action = null }) {
            ReportDefinition("帧率", "最高与最低 FPS 取真实采样窗口。帧率波动率为 FPS 标准差除以窗口均值。P95 与 P99 按逐帧间隔的最近秩计算。1% Low 与 0.1% Low 分别汇总最慢 1% 和 0.1% 的间隔，至少需要 100 和 1000 个间隔。")
            ReportDefinition("卡顿", "逐帧间隔达到 50 ms 和 100 ms 的帧分别计作卡顿和严重卡顿。每分钟卡顿按有效逐帧覆盖时长归一化。")
            ReportDefinition("电池侧功耗", "功耗来自电池侧整机数据。能耗只积分相邻且有效的放电读数，缺测、充电及区间平均估计不纳入积分。每帧能耗使用与有效放电时间重叠的完整逐帧间隔。")
            ReportDefinition("电池温度与覆盖率", "首尾 3.5 秒无测量则不计算温升。采样覆盖率为有效读数除以该渠道的读取次数。")
        }
        null -> Unit
    }
}

@Composable
private fun ReportCoreMetric(metric: ReportMetric, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Txt(metric.label, Type.Detail, color = palette.muted)
        if (metric.value == null) {
            Txt("不可用", Type.Body, color = palette.muted)
        } else {
            val primary = metric.label == "平均帧率"
            InstrumentValue(metric.value.number(metric.precision), metric.unit, if (primary) 38 else 30, primary)
        }
    }
}

@Composable
private fun ReportDisclosure(title: String, glyph: Glyph, summary: String? = null, lines: List<Pair<String, String>>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    ReportRowAction(title, glyph, summary, expanded = expanded) { expanded = !expanded }
    AnimatedVisibility(expanded, enter = expandVertically(motion()) + fadeIn(motion()),
        exit = shrinkVertically(motion()) + fadeOut(motion())) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)) {
            lines.forEach { (name, value) ->
                DisplayDivider()
                Box(Modifier.padding(vertical = 8.dp)) { InfoRow(name, value) }
            }
        }
    }
}

private fun metricRows(metrics: List<ReportMetric>) = metrics.filter { it.value != null }.map { it.label to it.text() }

@Composable
private fun ReportDefinition(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        DisplaySectionTitle(title)
        Caption(description)
    }
}

@Composable
private fun ReportCurveSection(report: CaptureReport, item: CaptureItem) {
    val data by produceState<Map<ChartMetric, List<PlotPoint>>?>(null, report) {
        value = null
        value = withContext(Dispatchers.Default) {
            ChartMetric.entries.associateWith { reportPlot(report, it) }.filterValues { points -> points.any { it.value != null } }
        }
    }
    val series = data
    DisplaySectionTitle("性能曲线")
    if (series == null || series.isEmpty()) {
        Caption(if (series == null) "正在读取曲线" else "暂无可绘制的采样数据")
        return
    }
    val primary = series.keys.filter { it !in listOf(ChartMetric.Current,ChartMetric.Voltage) }
    val showOverview = primary.size > 1
    val categories = series.keys.toList()
    var selected by rememberSaveable(item.id) { mutableStateOf<ChartMetric?>(null) }
    var linked by rememberSaveable(item.id) { mutableStateOf(true) }
    var full by rememberSaveable(item.id) { mutableStateOf<ChartMetric?>(null) }
    val duration = (item.durationMs / 1000.0).coerceAtLeast(.001)
    val shared = rememberReportAxis(duration, item.id)
    val individual = reportMetricAxes(duration, item.id, categories)
    val choice = selected?.takeIf(series::containsKey)
    val charts = if (choice == null && showOverview) primary else listOf(choice ?: primary.firstOrNull() ?: categories.first())
    val tabs: List<ChartMetric?> = if (showOverview) listOf(null) + categories else categories
    val index = tabs.indexOf(if (showOverview) choice else charts.first()).coerceAtLeast(0)
    fun axis(metric: ChartMetric) = if (linked) shared else individual.getValue(metric)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ReportTabs(tabs.map { it?.label ?: "概览" }, index) { selected = tabs[it] }
        if (categories.size > 1) DisplayToggleRow("时间轴联动", linked) {
            // Transfer the visible window when switching modes, without losing the cursor.
            val source = axis(charts.first())
            val destinations = if (linked) individual.values else listOf(shared)
            destinations.forEach { target ->
                target.move(source.span, anchor = 0.0, shift = target.start - source.start)
                target.cursor = source.cursor
            }
            linked = !linked
        }
        val visible = axis(charts.first())
        if (linked || charts.size == 1) {
            val from = visible.start.number(1)
            val to = (visible.start + visible.span).number(1)
            Caption("可见区间  $from – $to 秒" + (visible.cursor?.let { "  ·  游标 ${it.number(1)} 秒" } ?: ""))
        }
    }
    axis(charts.first()).cursor?.let { cursor ->
        val readings = series.mapNotNull { (metric, values) ->
            val index = values.lowerBound(cursor)
            val point = (maxOf(0,index-12)..minOf(values.lastIndex,index+12)).asSequence()
                .map { values[it] }.filter { it.value != null }.minByOrNull { kotlin.math.abs(it.seconds-cursor) }
                ?: return@mapNotNull null
            if (kotlin.math.abs(point.seconds-cursor) > (if (metric == ChartMetric.Pss) 4.5 else 1.8)) null
            else metric.label+" "+point.value.number(1)+" "+metric.unit+" ("+point.seconds.number(1)+" s)"
        }
        if (readings.isNotEmpty()) Panel { Caption(readings.joinToString("  ·  ")) }
    }
    charts.forEach { metric ->
        ProfessionalChart(metric, listOf(PlotSeries(item.displayTitle, series.getValue(metric), bands = report.bands)),
            axis(metric), openFull = { full = metric })
    }
    full?.takeIf(series::containsKey)?.let { active ->
        ReportDialog("全屏性能曲线", { full = null }, wide = true, compact = true) {
            ReportTabs(categories.map(ChartMetric::label), categories.indexOf(active)) { full = categories[it] }
            ProfessionalChart(active, listOf(PlotSeries(item.displayTitle, series.getValue(active), bands = report.bands)), axis(active), full = true)
        }
    }
}
