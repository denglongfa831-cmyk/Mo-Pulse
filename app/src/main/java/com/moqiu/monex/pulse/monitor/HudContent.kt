package com.moqiu.monex.pulse.monitor

import android.content.Context
import android.os.SystemClock
import com.moqiu.monex.pulse.ui.NUMBER_INTERVAL_MS
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Shared by the actual overlay windows and the settings preview. */
internal class HudContent(context: Context) : FrameLayout(context) {
    val dragHandle = TextView(context)
    val miniLine = TextView(context).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        fontFeatureSettings = "tnum"
        visibility = GONE
    }
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context)
    private val metrics = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val plots = LinearLayout(context)
    private val controls = TextView(context)
    private val menu = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = GONE }
    private val values = mutableListOf<Pair<TextView, TextView>>()
    private val graphViews = mutableListOf<HudPlot>()
    private var styling: Triple<HudPreset, OverlayOptions, Int>? = null
    private var colors = OverlayColors(0, 0, 0)
    private var options = OverlayOptions()
    private var maxHeight = 0
    private var preview = false
    private var dragLocked = false
    private var night = 0
    private lateinit var shell: LinearLayout
    private var miniKey: Pair<List<String>, Int>? = null

    var actions: HudActions? = null

    init {
        background = GradientDrawable()
        shell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(dragHandle)
            addView(menu)
            addView(scroll.apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                overScrollMode = OVER_SCROLL_NEVER
                addView(body, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        body.addView(metrics)
        body.addView(plots)
        body.addView(controls)
        addView(shell, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(miniLine, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        controls.setOnClickListener { actions?.record?.invoke() }
        clipToOutline = true
    }

    private fun dp(number: Number) = (number.toFloat() * resources.displayMetrics.density).roundToInt()
    private fun type(weight: Int) = Typeface.create(Typeface.DEFAULT, weight, false)

    fun style(id: HudPreset, config: OverlayOptions, width: Int, heightLimit: Int, isPreview: Boolean) {
        val nightMode = resources.configuration.uiMode
        if (styling == Triple(id, config, width) && maxHeight == heightLimit && preview == isPreview && night == nightMode) return
        // A rebuilt view hierarchy needs its current values immediately.
        removeCallbacks(refreshNumbers)
        scheduled = false
        pending = null
        rebind = true
        styling = Triple(id, config, width)
        options = config
        preview = isPreview
        maxHeight = heightLimit
        night = nightMode
        colors = config.colors(resources.configuration)
        val miniature = id == HudPreset.Mini
        miniLine.visibility = if (miniature) VISIBLE else GONE
        shell.visibility = if (miniature) GONE else VISIBLE
        if (miniature) {
            miniLine.textSize = config.font.toFloat()
            miniLine.typeface = type(config.weight)
            miniLine.setTextColor(colors.ink)
            miniLine.maxWidth = width.coerceAtLeast(1)
            miniLine.setPadding(dp(3), dp(2), dp(3), dp(2))
            background = GradientDrawable().apply { setColor(this@HudContent.colors.fill) }
            clipToOutline = false
            setPadding(0, 0, 0, 0)
            requestLayout()
            return
        }
        val scale = config.size / 100f
        val inset = dp(config.inset * scale)
        val space = dp(config.spacing * scale)
        background = GradientDrawable().apply { setColor(this@HudContent.colors.fill); cornerRadius = dp(config.radius * scale).toFloat() }
        clipToOutline = config.background && config.opacity > 0
        setPadding(inset, inset, inset, inset)
        dragLocked = config.locked
        dragHandle.apply {
            text = if (config.locked) "${id.title}  ·  已锁定" else id.title
            setTextColor(colors.accent)
            textSize = (config.font * scale * .73f).coerceAtLeast(9f)
            typeface = type(600)
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            contentDescription = if (isPreview) id.title else "${id.title}，长按打开操作"
            setPadding(0, 0, 0, dp(4))
            minHeight = if (isPreview) 0 else dp(19)
            isFocusable = !isPreview
        }
        metrics.removeAllViews()
        values.clear()
        val available = (width - inset * 2).coerceAtLeast(dp(70))
        val estimated = dp((config.font * scale * resources.configuration.fontScale * if (config.units) 5.5f else 4.2f).coerceAtLeast(34f))
        val fitting = ((available + space) / (estimated + space).coerceAtLeast(1)).coerceAtLeast(1)
        val visible = config.visible
        val groups = when (config.layout) {
            OverlayLayout.Horizontal -> visible.chunked(fitting.coerceAtMost(5))
            OverlayLayout.Vertical -> visible.map(::listOf)
            OverlayLayout.Grid -> visible.chunked(fitting.coerceAtMost(3))
            OverlayLayout.Compact -> listOf(visible.take(1)) + visible.drop(1).chunked(fitting.coerceAtMost(3))
        }
        groups.forEachIndexed { rowIndex, group ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                if (rowIndex != 0) setPadding(0, dp(1) + space / 2, 0, 0)
            }
            group.forEachIndexed { cellIndex, _ ->
                val promoted = config.layout == OverlayLayout.Compact && rowIndex == 0
                val inline = config.layout == OverlayLayout.Vertical
                val value = TextView(context).apply {
                    setTextColor(if (promoted || rowIndex == 0 && cellIndex == 0) colors.accent else colors.ink)
                    textSize = config.font * scale * if (promoted) 1.62f else 1f
                    typeface = type(config.weight)
                    includeFontPadding = false
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    fontFeatureSettings = "tnum"
                    if (inline) gravity = Gravity.END
                    if (!inline && !promoted) gravity = Gravity.CENTER_HORIZONTAL
                }
                val caption = TextView(context).apply {
                    setTextColor(colors.ink)
                    if (!inline && !promoted) gravity = Gravity.CENTER_HORIZONTAL
                    alpha = .82f
                    textSize = (config.font * scale * .72f).coerceAtLeast(8f)
                    includeFontPadding = false
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                }
                val cell = LinearLayout(context).apply {
                    orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    if (inline) addView(caption, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    else if (!promoted) addView(caption, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    addView(value, if (inline) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                    if (promoted) addView(caption)
                }
                row.addView(cell, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (cellIndex > 0) marginStart = space
                })
                values += caption to value
            }
            metrics.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        plots.removeAllViews()
        graphViews.clear()
        val paired = id == HudPreset.Trends && config.charts.size == 2 && available >= dp(120)
        plots.orientation = if (paired) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        plots.setPadding(0, if (config.charts.isEmpty()) 0 else dp(4), 0, 0)
        for (source in HudChart.entries.filter(config.charts::contains)) {
            val chart = HudPlot(context, source).apply {
                ink = colors.ink
                line = config.chartColor ?: source.tint
                thickness = dp(config.chartStroke * scale).toFloat().coerceAtLeast(1f)
                seconds = config.chartSeconds
            }
            val h = dp(config.chartHeight * scale)
            plots.addView(chart, if (paired) LinearLayout.LayoutParams(0, h, 1f).apply {
                if (graphViews.isNotEmpty()) marginStart = space
            } else LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, h))
            graphViews += chart
        }
        controls.visibility = if (config.recordControl) VISIBLE else GONE
        controls.isEnabled = !preview
        controls.minHeight = if (preview) dp(22) else dp(48)
        controls.gravity = Gravity.CENTER
        controls.typeface = type(600)
        controls.textSize = (config.font * scale * .82f).coerceAtLeast(10f)
        controls.includeFontPadding = false
        if (menu.visibility == VISIBLE) rebuildMenu()
        requestLayout()
    }

    fun render(state: MonitorState, series: List<MonitorSample>, recording: CaptureState) {
        graphViews.forEach { it.submit(series) }
        if (options.recordControl) {
            val label = if (recording.active) "●  ${elapsedLabel(recording.seconds)}  ·  结束" else "开始性能记录"
            if (controls.text.toString() != label) controls.text = label
            controls.setTextColor(if (recording.active) 0xffe84e65.toInt() else colors.accent)
            controls.contentDescription = if (recording.active) "结束帧率记录，已录制 ${elapsedLabel(recording.seconds)}" else "开始帧率记录"
        }
        // Never leave another target's FPS on screen during the display throttle.
        val old = lastShown?.frames
        if (old?.target != state.frames.target || old?.layer != state.frames.layer ||
            old?.source != state.frames.source || (old?.stats?.liveFps == null && state.frames.stats.liveFps != null)) {
            if (scheduled) removeCallbacks(refreshNumbers)
            scheduled = false
            nextNumberAt = 0L
        }
        pending = state
        if (scheduled) return
        val wait = nextNumberAt - SystemClock.uptimeMillis()
        if (wait <= 0) refreshNumbers.run()
        else {
            if (rebind) lastShown?.let(::bindNumbers)
            scheduled = postDelayed(refreshNumbers, wait)
        }
        rebind = false
    }

    private var rebind = false
    private var lastShown: MonitorState? = null
    private var pending: MonitorState? = null
    private var scheduled = false
    private var nextNumberAt = 0L
    private val refreshNumbers = Runnable {
        scheduled = false
        val state = pending ?: return@Runnable
        pending = null
        lastShown = state
        nextNumberAt = SystemClock.uptimeMillis() + NUMBER_INTERVAL_MS
        bindNumbers(state)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(refreshNumbers)
        scheduled = false
        pending = null
        super.onDetachedFromWindow()
    }

    private fun bindNumbers(state: MonitorState) {
        if (styling?.first == HudPreset.Mini) {
            val labels = options.visible.map { metric ->
                val (name, value) = metric.formatted(state, options)
                listOf(name, value).filter(String::isNotEmpty).joinToString(" ")
            }
            val gap = dp(options.spacing)
            val display = labels to gap
            if (miniKey != display) {
                miniKey = display
                miniLine.text = SpannableStringBuilder().apply {
                    labels.forEachIndexed { index, label ->
                        if (index > 0) {
                            val start = length
                            append(' ')
                            setSpan(HudGap(gap), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        append(label)
                    }
                }
            }
            return
        }
        options.visible.forEachIndexed { index, metric ->
            val (name, value) = metric.formatted(state, options)
            val (caption, number) = values[index]
            if (caption.text.toString() != name) caption.text = name
            caption.visibility = if (name.isEmpty()) GONE else VISIBLE
            if (number.text.toString() != value) number.text = value
            number.visibility = if (value.isEmpty()) GONE else VISIBLE
        }
    }

    fun toggleMenu() {
        if (preview) return
        menu.visibility = if (menu.visibility == VISIBLE) GONE else VISIBLE
        scroll.visibility = if (menu.visibility == VISIBLE) GONE else VISIBLE
        if (menu.visibility == VISIBLE) rebuildMenu()
    }

    private fun rebuildMenu() {
        val actions = actions ?: return
        menu.removeAllViews()
        fun item(title: String, task: () -> Unit) = TextView(context).apply {
            text = title
            setTextColor(colors.ink)
            textSize = 12f
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                menu.visibility = GONE
                scroll.visibility = VISIBLE
                task()
            }
        }
        menu.addView(item(if (dragLocked) "解锁位置" else "锁定位置", actions.lock))
        menu.addView(item("隐藏此悬浮监视窗", actions.hide))
        menu.addView(item("关闭此悬浮监视窗", actions.close))
        menu.addView(item("返回", {}))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = maxHeight.takeIf { it > 0 }
        val height = if (limit != null && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.EXACTLY) {
            val current = MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.makeMeasureSpec(if (current > 0) minOf(limit, current) else limit, MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, height)
    }
}

private class HudGap(private val pixels: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?) = pixels
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float,
                      top: Int, y: Int, bottom: Int, paint: Paint) = Unit
}

internal data class HudActions(val lock: () -> Unit, val hide: () -> Unit, val close: () -> Unit, val record: () -> Unit)

private class HudPlot(context: Context, private val kind: HudChart) : View(context) {
    var ink = 0
    var line = kind.tint
    var thickness = 1f
    var seconds = 30
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var samples: List<MonitorSample> = emptyList()

    private var bins = FloatArray(0)
    private fun accepts(sample: MonitorSample, start: Long) = sample.elapsedNs >= start &&
        (if (kind == HudChart.Power) sample.powerAttempt else sample.frameAttempt)

    private fun value(sample: MonitorSample) = when (kind) {
        HudChart.Frames -> sample.fps
        HudChart.Power -> sample.watts
        HudChart.FrameTime -> sample.frameIntervalsMs.maxOrNull()?.toDouble()
    }?.takeIf { it.isFinite() && it >= 0 }

    fun submit(new: List<MonitorSample>) {
        if (new === samples) return
        samples = new
        if (isShown) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val top = 10f * density
        val bottom = height - 3f * density
        if (bottom <= top || width == 0) return
        val end = samples.lastOrNull()?.elapsedNs ?: 0L
        val start = end - seconds * 1_000_000_000L
        var peak = -1.0
        for (sample in samples) if (accepts(sample, start)) {
            peak = maxOf(peak, value(sample) ?: continue)
        }
        val step = when (kind) { HudChart.Frames -> 15; HudChart.Power -> 1; HudChart.FrameTime -> 8 }
        val max = (ceil(peak / step) * step).coerceAtLeast(step.toDouble())
        paint.color = ink
        paint.alpha = 200
        paint.textSize = 8f * resources.displayMetrics.scaledDensity
        canvas.drawText(if (peak < 0) "${kind.label} · —" else "${kind.label}  ${max.number(0)} ${kind.unit}", 2f, top - 1, paint)
        paint.alpha = 40
        paint.strokeWidth = density
        canvas.drawLine(0f, bottom, width.toFloat(), bottom, paint)
        paint.color = line
        paint.alpha = 255
        paint.strokeWidth = thickness
        paint.strokeCap = Paint.Cap.ROUND
        if (kind == HudChart.FrameTime) {
            drawFrameBars(canvas, samples, start, end, top, bottom, max)
            return
        }
        var lastX = 0f
        var lastY = 0f
        var previous: MonitorSample? = null
        var missing = false
        val dash = android.graphics.DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
        for (sample in samples) {
            if (!accepts(sample, start)) continue
            val value = value(sample)
            if (value == null) {
                if (kind == HudChart.Frames && previous?.target != sample.target) previous = null
                missing = true
                continue
            }
            val x = ((sample.elapsedNs - start).toDouble() / (end - start) * (width - 2)).toFloat() + 1f
            val y = bottom - (value / max * (bottom - top)).toFloat()
            val last = previous
            if (last != null && sample.elapsedNs - last.elapsedNs in 1..3_500_000_000L &&
                (kind != HudChart.Frames || (sample.target == last.target && sample.layer == last.layer)) &&
                (kind != HudChart.Power || sample.direction == last.direction)
            ) {
                paint.pathEffect = dash.takeIf { missing || sample.frameGap || sample.elapsedNs - last.elapsedNs > 1_600_000_000L }
                canvas.drawLine(lastX, lastY, x, y, paint)
                paint.pathEffect = null
            } else canvas.drawPoint(x, y, paint)
            missing = false
            lastX = x
            lastY = y
            previous = sample
        }
    }

    private fun drawFrameBars(canvas: Canvas, samples: List<MonitorSample>, start: Long, end: Long,
                              top: Float, bottom: Float, upper: Double) {
        // One column per visible pixel bucket. Keep the highest observed frame interval in each bucket.
        val size = width.coerceIn(1, 160)
        if (bins.size != size) bins = FloatArray(size) else bins.fill(0f)
        for (sample in samples) {
            if (!accepts(sample, start)) continue
            val offset = sample.frameElapsedOffsetNs ?: continue
            for ((index, ms) in sample.frameIntervalsMs.withIndex()) {
                if (!ms.isFinite() || ms <= 0) continue
                val moment = (sample.frameTimestampsNs.getOrNull(index) ?: continue) + offset
                if (moment !in start..end) continue
                val bucket = ((moment - start) * bins.lastIndex / (end - start)).toInt()
                bins[bucket] = maxOf(ms, bins[bucket])
            }
        }
        for ((index, value) in bins.withIndex()) if (value > 0) {
            val x = (index + .5f) * width / bins.size
            val y = bottom - (value / upper * (bottom - top)).toFloat()
            canvas.drawLine(x, bottom, x, y, paint)
        }
    }
}
