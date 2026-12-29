package com.moqiu.monex.pulse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ReportStyle(val label: String) { Brief("简洁"), Complete("完整"), Custom("自定义") }
private enum class ImageGroup(val label: String) {
    Hardware("硬件曲线"), Frames("帧率统计"), Power("功耗统计"), Temperature("温度统计"), Notes("测试备注"),
    Device("设备信息"), Package("应用包名"), Coverage("覆盖率与来源"),
    FpsPlot("FPS 曲线"), PowerPlot("功耗曲线"), FramePlot("帧时间曲线"), TempPlot("温度曲线")
}

@Composable
internal fun ReportImagePage(reports: List<CaptureReport>, baseline: Int = 0, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var style by remember { mutableStateOf(ReportStyle.Brief) }
    val currentDark = palette.dark
    var dark by remember { mutableStateOf(currentDark) }
    var showOptions by remember { mutableStateOf(false) }
    var groups by remember { mutableStateOf(imagePreset(ReportStyle.Brief)) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val bitmap = preview
    ReportDialog("报告图片设置", close = close, canClose = !busy) {
        StatusLine(Glyph.Picture, if (reports.size == 1) reports.first().item.displayTitle else "${reports.size} 条记录对比",
            "PNG · ${groups.size} 个内容项目")
        Module("报告内容") {
            ReportTabs(ReportStyle.entries.map(ReportStyle::label), style.ordinal) { index ->
                if (!busy) {
                    style = ReportStyle.entries[index]
                    if (style != ReportStyle.Custom) groups = imagePreset(style) else showOptions = true
                }
            }
            DisplayDivider()
            DisplaySectionTitle("图片外观")
            ReportTabs(listOf("浅色", "深色"), if (dark) 1 else 0) { if (!busy) dark = it == 1 }
        }
        DisplayCard {
            ReportRowAction("图片项目", Glyph.Layers, "${groups.size} 项", expanded = showOptions) {
                showOptions = !showOptions
            }
            if (showOptions) Column(Modifier.padding(horizontal = 12.dp)) {
                ImageGroup.entries.forEach { group ->
                    DisplayDivider()
                    DisplayToggleRow(group.label, group in groups, !busy) {
                        style = ReportStyle.Custom
                        groups = if (group in groups) groups - group else groups + group
                    }
                }
            }
        }
        if (groups.isEmpty()) Caption("未选择指标，仅生成报告页眉和应用信息。")
        ReportTextButton("生成预览", Modifier.fillMaxWidth(), enabled = !busy, emphasized = true) {
            busy = true
            status = null
            val options = ImageOptions(dark, groups, style == ReportStyle.Brief)
            scope.launch {
                try {
                    preview = withContext(Dispatchers.Default) { renderImage(context, reports, baseline, options) }
                } catch (_: OutOfMemoryError) {
                    status = "设备内存不足，请减少报告项目"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = "无法生成报告"
                } finally {
                    busy = false
                }
            }
        }
        if (busy) Caption("正在处理")
        if (bitmap == null) status?.let { GlassNotice(it) }
    }
    if (bitmap != null) {
        ReportDialog("报告预览", close = { preview = null }, canClose = !busy) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Caption("${bitmap.width} × ${bitmap.height} px", Modifier.weight(1f))
                ReportTextButton("编辑图片设置", enabled = !busy) { preview = null; status = null }
            }
            val display by produceState<Bitmap?>(null, bitmap) {
                value = withContext(Dispatchers.Default) {
                    if (bitmap.height <= 3840) bitmap else Bitmap.createScaledBitmap(
                        bitmap, (bitmap.width * 3840.0 / bitmap.height).toInt().coerceAtLeast(1), 3840, true,
                    )
                }
            }
            if (display == null) Caption("正在载入预览")
            display?.let { visible ->
                Image(remember(visible) { visible.asImageBitmap() }, contentDescription = "性能报告长图预览",
                    modifier = Modifier.fillMaxWidth().aspectRatio(visible.width.toFloat() / visible.height))
            }
            AdaptiveColumns(minCell = 122.dp) {
                ReportTextButton("保存到相册", Modifier.weight(1f), enabled = !busy, emphasized = true) {
                    busy = true
                    scope.launch {
                        status = withContext(Dispatchers.IO) { runCatching { CaptureExport.saveImage(context, bitmap) }.isSuccess }
                            .let { if (it) "已保存到相册" else "保存失败，请检查相册和可用空间" }
                        busy = false
                    }
                }
                ReportTextButton("系统分享", Modifier.weight(1f), enabled = !busy) {
                    busy = true
                    scope.launch {
                        status = runCatching {
                            val file = withContext(Dispatchers.IO) {
                                CaptureExport.shareFile(context, "MoPulse-${System.currentTimeMillis()}.png").also {
                                    it.outputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) }
                                }
                            }
                            shareReportFile(context, file, "image/png")
                        }.exceptionOrNull()?.let { "无法分享图片" }
                        busy = false
                    }
                }
            }
            if (busy) Caption("正在处理")
            status?.let { GlassNotice(it) }
        }
    }
}

private fun imagePreset(style: ReportStyle): Set<ImageGroup> = if (style == ReportStyle.Complete) ImageGroup.entries.toSet()
    else setOf(ImageGroup.Frames, ImageGroup.Power, ImageGroup.Temperature, ImageGroup.Notes,
        ImageGroup.Coverage, ImageGroup.FpsPlot, ImageGroup.PowerPlot)

private data class ImageOptions(val dark: Boolean, val groups: Set<ImageGroup>, val brief: Boolean)

private fun renderImage(context: Context, reports: List<CaptureReport>, baseline: Int, options: ImageOptions): Bitmap {
    val charts = listOf(
        ImageGroup.FpsPlot to ChartMetric.Fps, ImageGroup.FramePlot to ChartMetric.Time,
        ImageGroup.Hardware to ChartMetric.Cpu, ImageGroup.Hardware to ChartMetric.Clock,
        ImageGroup.Hardware to ChartMetric.Gpu, ImageGroup.Hardware to ChartMetric.GpuClock,
        ImageGroup.Hardware to ChartMetric.Pss, ImageGroup.Hardware to ChartMetric.Memory,
        ImageGroup.PowerPlot to ChartMetric.Watts, ImageGroup.TempPlot to ChartMetric.Temperature,
    ).filter { it.first in options.groups }.map { (_, metric) ->
        metric to reports.mapIndexedNotNull { index, report ->
            reportPlot(report, metric).takeIf { points -> points.any { it.value != null } }
                ?.let { PlotSeries(report.item.displayTitle, it, index) }
        }
    }.filter { it.second.isNotEmpty() }
    val duration = (reports.maxOf { it.item.durationMs } / 1000.0).coerceAtLeast(.001)
    val paintReport: ImageLayout.() -> Unit = {
        brand(context)
        text(if (reports.size == 1) "性能分析报告" else "多记录性能对比", 48f, ink, bold = true)
        rule()
        reports.forEachIndexed { i, report ->
            application(context, report, i.takeIf { reports.size > 1 }, i == baseline)
        }
        if (reports.size == 1 && ImageGroup.Frames in options.groups) {
            val report = reports.first()
            report.score?.let { text("流畅度   "+it.points+"   "+it.grade+"     ·     目标 "+it.target+" FPS",44f,ink,bold=true,top=20) }
            report.peakMemory?.let { text("游戏峰值 PSS   "+it.number(0)+" MiB",30f,muted,top=12) }
        }
        val sections = listOf(ImageGroup.Frames, ImageGroup.Power, ImageGroup.Temperature)
        for (index in sections.indices) {
            if (sections[index] !in options.groups) continue
            val (heading, items) = reports.first().sections[index]
            val metrics = items.filter {
                !options.brief || it.label in listOf("整机每瓦帧率","平均 FPS", "1% Low", "每分钟卡顿", "平均功耗", "累计能耗", "平均温度", "最高温度", "测试温升")
            }.distinctBy(ReportMetric::label).filter { reports.size > 1 || it.value != null }
            if (metrics.isEmpty()) continue
            text(heading, 38f, ink, bold = true, top = 16)
            if (reports.size == 1) {
                metrics.chunked(2).forEach { group ->
                    val top = y
                    group.forEachIndexed { i, metric ->
                        textAt(metric.label, 25f, muted, left + i * 500, top, 460, 1)
                        textAt(metric.text(), 34f, if (i == 0 && metric == metrics.first()) accent else ink, left + i * 500, top + 33, 460, 1)
                    }
                    y += 85
                    rule(gap = 4)
                }
            } else {
                val width = 675 / reports.size
                reports.indices.forEach { i ->
                    textAt(if (i == baseline) "${i + 1} · 基准" else "记录 ${i + 1}",
                        22f, muted, left + 280 + width * i, y, width - 8, 1, true)
                }
                y += 40
                metrics.forEach { metric ->
                    val top = y
                    textAt(metric.label, 26f, ink, left, top, 265, 1)
                    reports.forEachIndexed { i, report ->
                        val value = report.sections[index].second.first { it.label == metric.label }
                        val x = left + 280 + width * i
                        textAt(value.text(), 22f, chartColors[i].toArgb(), x, top, width - 8, 1)
                        val diff = percentageDifference(reports[baseline].sections[index].second.first { it.label == metric.label }.value, value.value)
                        if (i != baseline && diff != null) textAt("${diff.number(1)}%", 20f, muted, x, top + 29, width - 8, 1)
                    }
                    y += 68
                    rule(gap = 4)
                }
            }
        }
        charts.forEach { (metric, lines) -> chart(metric, lines, duration) }
        if (ImageGroup.Coverage in options.groups) {
            text("有效读数与来源", 34f, ink, bold = true, top = 16)
            reports.forEachIndexed { i, report ->
                val c = report.capture
                val name = if (reports.size == 1) "" else "${i + 1} · "
                text("${name}FPS ${coverage(c.validFps, c.fpsAttempts)}   功耗 ${coverage(c.validPower, c.powerAttempts)}   温度 ${c.validTemperature} 点",
                    24f, muted, maxLines = 2)
            }
            text("帧数据来自目标图层的实际呈现；功耗为电池侧整机放电功耗。短虚线为缺测。", 24f, muted, maxLines = 3)
        }
        if (reports.size > 1) text("结合各条记录的测试环境、时长及场景解读差异。", 24f, muted, maxLines = 2)
    }
    val measured = ImageLayout(null, options).apply(paintReport).y + 45
    val scale = if (measured > 7600) 7600f / measured else 1f
    return Bitmap.createBitmap((1080 * scale).toInt(), (measured * scale).toInt(), Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        val layout = ImageLayout(canvas, options)
        canvas.drawColor(layout.background)
        layout.paintReport()
    }
}

private class ImageLayout(val canvas: Canvas?, val options: ImageOptions) {
    val left = 56
    var y = 46
    val background = if (options.dark) 0xff151619.toInt() else 0xfff5f5f7.toInt()
    val ink = if (options.dark) 0xffedf3ff.toInt() else 0xff152035.toInt()
    val muted = if (options.dark) 0xffa8b5ca.toInt() else 0xff4e6079.toInt()
    val accent = if (options.dark) 0xff69b3ff.toInt() else 0xff0065d5.toInt()
    private val stroke = if (options.dark) 0xff343e51.toInt() else 0xffdce4ef.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun brand(context: Context) {
        val lineTop = y
        canvas?.let { target ->
            context.getDrawable(com.moqiu.monex.pulse.R.drawable.ic_launcher)?.apply {
                setBounds(left, lineTop, left + 62, lineTop + 62)
                draw(target)
            }
        }
        textAt("MoPulse", 34f, accent, left + 78, lineTop + 9, 850, 1, bold = true)
        y += 80
    }

    fun text(value: String, size: Float, color: Int, bold: Boolean = false, top: Int = 0, maxLines: Int = 3) {
        y += top
        y += textAt(value, size, color, left, y, 968, maxLines, bold) + 9
    }

    fun textAt(value: String, size: Float, color: Int, x: Int, top: Int, width: Int, maxLines: Int, bold: Boolean = false): Int {
        val style = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) 600 else 400, false)
        }
        val layout = StaticLayout.Builder.obtain(value, 0, value.length, style, width)
            .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
        canvas?.let { c ->
            val save = c.save()
            c.translate(x.toFloat(), top.toFloat())
            layout.draw(c)
            c.restoreToCount(save)
        }
        return layout.height
    }

    fun rule(gap: Int = 14) {
        line(left.toFloat(), y.toFloat(), 1024f, y.toFloat(), stroke, 2f)
        y += gap
    }

    fun application(context: Context, report: CaptureReport, index: Int?, base: Boolean) {
        val item = report.item
        y += 15
        val origin = y
        val marker = index?.let { "${it + 1} · " }.orEmpty()
        val title = marker + item.displayTitle
        val color = index?.let { chartColors[it].toArgb() } ?: accent
        canvas?.let { c ->
            val icon = item.packageName?.let { runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull() }
            if (icon != null) {
                icon.bounds = Rect(left, y, left + 74, y + 74)
                icon.draw(c)
            } else {
                paint.color = accent
                c.drawRoundRect(left.toFloat(), y.toFloat(), left + 74f, y + 74f, 19f, 19f, paint)
            }
        }
        val height = textAt(title, 39f, color, left + 91, y, 875, 2, true)
        textAt("${formattedTime(item.startedAt)} · ${elapsedLabel(item.durationMs / 1000)}" +
            if (index != null && base) " · 基准" else "", 27f, muted, left + 91, y + height + 7, 875, 1)
        y = maxOf(origin + 93, origin + height + 45)
        if (item.title.isNotBlank()) text(item.label, 27f, ink)
        if (ImageGroup.Package in options.groups) text(item.packageName ?: "—", 26f, muted)
        if (ImageGroup.Device in options.groups) {
            val env = report.environment
            val dimension = if (env.width != null && env.height != null) "${env.width} × ${env.height}" else "—"
            text("${env.device ?: "—"} · $dimension · ${env.dpi ?: "—"} DPI · ${env.hz.number(2) ?: "—"} Hz", 26f, muted)
        }
        if (ImageGroup.Notes in options.groups && item.notes.isNotBlank()) text(item.notes, 26f, muted, maxLines = 80)
    }

    fun chart(metric: ChartMetric, lines: List<PlotSeries>, duration: Double) {
        text("${metric.label} · ${metric.unit}", 36f, ink, bold = true, top = 18)
        val top = y + 16f
        val bottom = top + 235f
        val start = left + 88f
        val end = 1000f
        if (canvas != null) {
            val min = lines.minOf { line -> line.points.minOf { it.minimum ?: it.value ?: Double.POSITIVE_INFINITY } }
            val max = lines.maxOf { line -> line.points.maxOf { it.maximum ?: it.value ?: Double.NEGATIVE_INFINITY } }
            val pad = ((max - min) * .05).coerceAtLeast(.02)
            fun x(t: Double) = start + (t / duration).toFloat() * (end - start)
            fun v(n: Double) = bottom - ((n - min + pad) / (max - min + pad * 2)).toFloat() * (bottom - top)
            for (i in 0..4) {
                val level = min - pad + (max - min + pad * 2) * i / 4
                line(start, v(level), end, v(level), stroke, 2f)
                textAt(level.number(1).orEmpty(), 22f, muted, left, v(level).toInt() - 10, 85, 1)
            }
            val dash = DashPathEffect(floatArrayOf(10f, 8f), 0f)
            val clip = canvas.save()
            canvas.clipRect(start, top, end + 1f, bottom + 1f)
            for (series in lines) {
                var prior: PlotPoint? = null
                val color = chartColors[series.style].toArgb()
                val style = when (series.style) {
                    1 -> DashPathEffect(floatArrayOf(14f, 6f), 0f)
                    2 -> DashPathEffect(floatArrayOf(4f, 6f), 0f)
                    3 -> DashPathEffect(floatArrayOf(18f, 6f, 6f, 6f), 0f)
                    else -> null
                }
                reducedPlot(series.points, 0.0, duration, 370).forEach { (p, link) ->
                    val a = prior
                    val tint = if (metric == ChartMetric.Watts && p.series == PowerDirection.Charging.name)
                        (color and 0x00ffffff) or 0x76000000 else color
                    if (a != null && link != PlotLink.None) line(x(a.seconds), v(a.value!!), x(p.seconds), v(p.value!!),
                        tint, 3f, if (link == PlotLink.Bridged) dash else style)
                    else {
                        paint.color = tint
                        canvas.drawCircle(x(p.seconds), v(p.value!!), 3f, paint)
                    }
                    if (p.minimum != null && p.maximum != null)
                        line(x(p.seconds), v(p.minimum), x(p.seconds), v(p.maximum), tint, 1.5f)
                    prior = p
                }
            }
            canvas.restoreToCount(clip)
            for (i in 0..4) {
                val time = duration * i / 4
                textAt(elapsedLabel(time.toLong()), 22f, muted, (x(time) - 26).toInt(), bottom.toInt() + 13, 82, 1)
            }
        }
        y = bottom.toInt() + 44
    }

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, effect: DashPathEffect? = null) {
        paint.color = color
        paint.strokeWidth = width
        paint.pathEffect = effect
        canvas?.drawLine(x1, y1, x2, y2, paint)
        paint.pathEffect = null
    }
}
