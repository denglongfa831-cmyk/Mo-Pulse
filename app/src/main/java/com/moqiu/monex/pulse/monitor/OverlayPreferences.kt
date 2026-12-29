package com.moqiu.monex.pulse.monitor

import android.content.Context
import android.content.res.Configuration
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class OverlayMetric(val title: String, val short: String, val unit: String, val source: Source? = null) {
    Fps("实时 FPS", "FPS", "FPS"),
    Power("实时功耗", "功耗", "W"),
    Temperature("电池温度", "温度", "℃"),
    AverageFps("平均 FPS", "均帧", "FPS"),
    High("最高 FPS", "最高", "FPS"),
    Minimum("最低 FPS", "最低", "FPS"),
    Low("1% Low", "1% Low", "FPS"),
    AveragePower("平均功耗", "均功", "W"),
    PeakPower("峰值功耗", "峰值", "W"),
    Current("电池电流", "电流", "mA"),
    Voltage("电池电压", "电压", "V"),
    FrameTime("帧时间", "帧时", "ms"),
    Stutters("卡顿次数", "卡顿", "次"),
    Duration("监测时长", "时长", ""),
    RefreshRate("实际刷新率", "刷新", "Hz"),
    Cpu("CPU 总负载","CPU","%",Source.Cpu),
    CpuClock("CPU 最高核心频率","CPU","MHz",Source.Clock),
    Gpu("GPU 负载","GPU","%",Source.Gpu),
    GpuClock("GPU 频率","GPU","MHz",Source.GpuClock),
    CpuTemp("CPU 温度","CPU","℃",Source.CpuTemp),
    GpuTemp("GPU 温度","GPU","℃",Source.GpuTemp),
    Memory("游戏内存","PSS","MiB",Source.Pss),
    Efficiency("每瓦帧率","能效","FPS/W"),
}

internal val miniMetrics = listOf(OverlayMetric.Fps, OverlayMetric.AverageFps, OverlayMetric.Power,
    OverlayMetric.Temperature, OverlayMetric.RefreshRate)

internal enum class MiniAnchor(val label: String) { Left("左侧"), Center("居中"), Right("右侧") }
internal data class MiniPosition(val anchor: MiniAnchor = MiniAnchor.Center, val x: Int = 0, val y: Int = 0) {
    fun bounded() = copy(x = x.coerceIn(-72, 72), y = y.coerceIn(0, 44))
}

internal enum class OverlayLayout(val label: String) {
    Horizontal("横向"), Vertical("纵向"), Compact("紧凑"), Grid("网格"),
}

internal enum class OverlayTheme(val label: String) {
    System("跟随系统"), Light("浅色"), Dark("深色"),
}

internal enum class HudChart(val label: String, val unit: String, val tint: Int) {
    Frames("帧率", "FPS", 0xff007aff.toInt()),
    Power("电池侧功率", "W", 0xffefa97a.toInt()),
    FrameTime("帧时间", "ms", 0xff93b8fb.toInt()),
}

internal enum class HudPreset(val title: String, val detail: String, val mark: String) {
    Fps("独立帧率", "大字 FPS · 可加趋势", "FPS"),
    Power("独立功耗", "实时与平均电池侧功率", "W"),
    Numbers("极简数值", "一排常用指标", "123"),
    Vertical("纵向性能", "逐行读取多项指标", "≡"),
    Trends("双曲线", "并列观察帧率和功耗走势", "⌁"),
    Pacing("帧时间", "帧时间柱、低帧与卡顿", "▥"),
    Recorder("性能记录", "游戏内开始或结束记录", "●"),
    Custom("自定义专业", "任意组合指标与曲线", "+"),
    Hardware("紧凑硬件","帧率、处理器与内存","CPU"),
    Pro("专业模式","帧率、硬件、能效与低帧","PRO"),
    Mini("顶部迷你悬浮监视窗", "贴近状态栏的单行读数", "—");

    fun defaults(): OverlayOptions {
        val selected = when (this) {
            Fps, Recorder -> listOf(OverlayMetric.Fps)
            Power -> listOf(OverlayMetric.Power, OverlayMetric.AveragePower)
            Numbers -> listOf(OverlayMetric.Fps, OverlayMetric.Power, OverlayMetric.Temperature)
            Vertical -> listOf(OverlayMetric.Fps, OverlayMetric.Power, OverlayMetric.FrameTime, OverlayMetric.Temperature, OverlayMetric.Current)
            Trends -> listOf(OverlayMetric.Fps, OverlayMetric.Power)
            Pacing -> listOf(OverlayMetric.FrameTime, OverlayMetric.Low, OverlayMetric.Stutters)
            Custom -> listOf(OverlayMetric.Fps, OverlayMetric.AverageFps, OverlayMetric.Power, OverlayMetric.Temperature, OverlayMetric.Low)
            Hardware -> listOf(OverlayMetric.Fps, OverlayMetric.Cpu, OverlayMetric.Gpu, OverlayMetric.Memory)
            Pro -> listOf(OverlayMetric.Fps,OverlayMetric.Power,OverlayMetric.Low,OverlayMetric.Cpu,OverlayMetric.CpuClock,
                OverlayMetric.Gpu,OverlayMetric.GpuClock,OverlayMetric.CpuTemp,OverlayMetric.GpuTemp,OverlayMetric.Memory,OverlayMetric.Efficiency)
            Mini -> listOf(OverlayMetric.Fps, OverlayMetric.Power, OverlayMetric.Temperature, OverlayMetric.RefreshRate)
        }
        if (this == Mini) return OverlayOptions(order = miniMetrics, enabled = selected.toSet(),
            layout = OverlayLayout.Horizontal, font = 9, weight = 400, spacing = 6, inset = 2,
            opacity = 0, textColor = -1, fillColor = 0xff131721.toInt(), locked = true, passThrough = true)
        val layout = when (this) {
            Numbers -> OverlayLayout.Horizontal
            Vertical -> OverlayLayout.Vertical
            Hardware, Pro, Pacing, Custom -> OverlayLayout.Grid
            else -> OverlayLayout.Compact
        }
        val charts = when (this) {
            Trends -> setOf(HudChart.Frames, HudChart.Power)
            Pacing -> setOf(HudChart.FrameTime)
            else -> emptySet()
        }
        return OverlayOptions(
            order = selected + OverlayMetric.entries.filterNot { it in selected },
            enabled = selected.toSet(), layout = layout, charts = charts,
            width = when (this) {
                Fps -> 116
                Numbers, Recorder -> 220
                Vertical, Power -> 170
                else -> 254
            },
            recordControl = this == Recorder,
            x = if (ordinal % 2 == 0) .03f else .97f,
            y = .09f + (ordinal / 2) * .16f,
            landX = if (ordinal % 2 == 0) .03f else .97f,
            landY = .07f + (ordinal / 2) * .22f,
        )
    }
}

internal data class OverlayOptions(
    val order: List<OverlayMetric> = OverlayMetric.entries.toList(),
    val enabled: Set<OverlayMetric> = setOf(OverlayMetric.Fps),
    val layout: OverlayLayout = OverlayLayout.Compact,
    val theme: OverlayTheme = OverlayTheme.System,
    val font: Int = 14,
    val weight: Int = 500,
    val size: Int = 100,
    val width: Int = 220,
    val radius: Int = 20,
    val opacity: Int = 87,
    val period: Int = 1,
    val spacing: Int = 6,
    val inset: Int = 8,
    val names: Boolean = true,
    val values: Boolean = true,
    val units: Boolean = true,
    val background: Boolean = true,
    val textColor: Int? = null,
    val fillColor: Int? = null,
    val accentColor: Int? = null,
    val chartColor: Int? = null,
    val charts: Set<HudChart> = emptySet(),
    val chartHeight: Int = 34,
    val chartStroke: Int = 2,
    val chartSeconds: Int = 30,
    val snap: Boolean = true,
    val locked: Boolean = false,
    val passThrough: Boolean = false,
    val recordControl: Boolean = false,
    val x: Float = .04f,
    val y: Float = .13f,
    val landX: Float = .04f,
    val landY: Float = .13f,
    val miniPortrait: MiniPosition = MiniPosition(),
    val miniLandscape: MiniPosition = MiniPosition(),
) {
    val visible get() = order.filter(enabled::contains)
    fun position(landscape: Boolean) = if (landscape) landX to landY else x to y
    fun withPosition(landscape: Boolean, x: Float, y: Float) =
        if (landscape) copy(landX = x, landY = y) else copy(x = x, y = y)
    fun miniPosition(landscape: Boolean) = if (landscape) miniLandscape else miniPortrait
    fun withMiniPosition(landscape: Boolean, value: MiniPosition) =
        if (landscape) copy(miniLandscape = value) else copy(miniPortrait = value)
}

internal data class HudProfile(val options: OverlayOptions, val enabled: Boolean = false, val hidden: Boolean = false) {
    val visible get() = enabled && !hidden
}

internal class OverlayPreferences private constructor(context: Context) {
    private val storage = context.getSharedPreferences("performance_huds", Context.MODE_PRIVATE)
    private val legacy = context.getSharedPreferences("performance_overlay", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(HudPreset.entries.associateWith(::read))
    val state = mutable.asStateFlow()
    var resumeWanted: Boolean
        get() = storage.getBoolean("resume", false)
        set(value) { storage.edit().putBoolean("resume", value).apply() }

    fun profile(id: HudPreset) = state.value.getValue(id)

    fun update(id: HudPreset, transform: (HudProfile) -> HudProfile) {
        val old = profile(id)
        val changed = transform(old)
        val value = changed.copy(options = normalized(id, changed.options))
        if (value == old && storage.contains("${id.name}/layout")) return
        save(id, value)
        mutable.value = mutable.value + (id to value)
    }

    fun options(id: HudPreset, transform: (OverlayOptions) -> OverlayOptions) =
        update(id) { it.copy(options = transform(it.options)) }

    fun reorder(id: HudPreset, item: OverlayMetric, displacement: Int) = options(id) { current ->
        val from = current.order.indexOf(item)
        if (from < 0) current else current.copy(order = current.order.toMutableList().apply {
            add((from + displacement).coerceIn(current.order.indices), removeAt(from))
        })
    }

    fun unlockAll() {
        for (id in HudPreset.entries) if (profile(id).options.locked || profile(id).options.passThrough) {
            options(id) { it.copy(locked = false, passThrough = false) }
        }
    }

    private fun read(id: HudPreset): HudProfile {
        val prefix = "${id.name}/"
        val useLegacy = id == HudPreset.Custom && !storage.contains(prefix + "layout") && legacy.contains("layout")
        val source = if (useLegacy) legacy else storage
        fun key(field: String) = if (useLegacy) field else prefix + field
        val d = id.defaults()
        fun text(field: String) = source.getString(key(field), null)
        fun number(field: String, value: Int) = source.getInt(key(field), value)
        fun flag(field: String, value: Boolean) = source.getBoolean(key(field), value)
        fun position(field: String, value: Float) = source.getFloat(key(field), value)
        val order = text("order")?.split(',')?.mapNotNull { name -> OverlayMetric.entries.find { it.name == name } }
        val enabled = source.getStringSet(key("enabled"), null)?.let { names -> OverlayMetric.entries.filter { it.name in names }.toSet() }
        val charts = source.getStringSet(key("charts"), null)?.let { names -> HudChart.entries.filter { it.name in names }.toSet() }
        fun mini(orientation: String) = MiniPosition(
            MiniAnchor.entries.find { it.name == text("miniAnchor$orientation") } ?: MiniAnchor.Center,
            number("miniX$orientation", 0), number("miniY$orientation", 0),
        )
        return HudProfile(normalized(id, d.copy(
            order = order ?: d.order, enabled = enabled ?: d.enabled,
            layout = OverlayLayout.entries.find { it.name == text("layout") } ?: d.layout,
            theme = OverlayTheme.entries.find { it.name == text("theme") } ?: d.theme,
            font = number("font", d.font), weight = number("weight", d.weight), size = number("size", d.size),
            width = number("width", d.width), radius = number("radius", d.radius), opacity = number("opacity", d.opacity),
            period = number("period", d.period), spacing = number("spacing", d.spacing), inset = number("inset", d.inset),
            names = flag("names", d.names), values = flag("values", d.values), units = flag("units", d.units),
            background = flag("background", d.background) && text("theme") != "Transparent",
            textColor = text("textColor")?.toIntOrNull(), fillColor = text("fillColor")?.toIntOrNull(),
            accentColor = text("accentColor")?.toIntOrNull(), chartColor = text("chartColor")?.toIntOrNull(),
            charts = charts ?: d.charts, chartHeight = number("chartHeight", d.chartHeight),
            chartStroke = number("chartStroke", d.chartStroke), chartSeconds = number("chartSeconds", d.chartSeconds),
            snap = flag("snap", d.snap), locked = flag("locked", d.locked), passThrough = flag("through", d.passThrough),
            recordControl = flag("record", d.recordControl),
            x = position("x", d.x), y = position("y", d.y),
            landX = position("landX", d.landX), landY = position("landY", d.landY),
            miniPortrait = mini("Portrait"), miniLandscape = mini("Landscape"),
        )), flag("active", false), flag("hidden", false))
    }

    private fun save(id: HudPreset, profile: HudProfile) {
        val o = profile.options
        val prefix = "${id.name}/"
        storage.edit().apply {
            listOf("font" to o.font, "weight" to o.weight, "size" to o.size, "width" to o.width,
                "radius" to o.radius, "opacity" to o.opacity, "period" to o.period, "spacing" to o.spacing, "inset" to o.inset,
                "chartHeight" to o.chartHeight, "chartStroke" to o.chartStroke, "chartSeconds" to o.chartSeconds)
                .forEach { (key, value) -> putInt(prefix + key, value) }
            listOf("names" to o.names, "values" to o.values, "units" to o.units, "background" to o.background,
                "snap" to o.snap, "locked" to o.locked, "through" to o.passThrough, "record" to o.recordControl,
                "active" to profile.enabled, "hidden" to profile.hidden)
                .forEach { (key, value) -> putBoolean(prefix + key, value) }
            listOf("x" to o.x, "y" to o.y, "landX" to o.landX, "landY" to o.landY)
                .forEach { (key, value) -> putFloat(prefix + key, value) }
            listOf("textColor" to o.textColor, "fillColor" to o.fillColor, "accentColor" to o.accentColor, "chartColor" to o.chartColor)
                .forEach { (key, value) -> putString(prefix + key, value?.toString()) }
            putString(prefix + "order", o.order.joinToString(",") { it.name })
            putString(prefix + "layout", o.layout.name)
            putString(prefix + "theme", o.theme.name)
            putStringSet(prefix + "enabled", o.enabled.map { it.name }.toSet())
            putStringSet(prefix + "charts", o.charts.map { it.name }.toSet())
            if (id == HudPreset.Mini) {
                for ((orientation, value) in listOf("Portrait" to o.miniPortrait, "Landscape" to o.miniLandscape)) {
                    putString(prefix + "miniAnchor" + orientation, value.anchor.name)
                    putInt(prefix + "miniX" + orientation, value.x)
                    putInt(prefix + "miniY" + orientation, value.y)
                }
            }
        }.apply()
    }

    companion object {
        @Volatile private var cached: OverlayPreferences? = null
        fun get(context: Context): OverlayPreferences = cached ?: synchronized(this) {
            cached ?: OverlayPreferences(context.applicationContext).also { cached = it }
        }
    }
}

internal fun normalized(id: HudPreset, value: OverlayOptions): OverlayOptions {
    val fallback = id.defaults()
    if (id == HudPreset.Mini) return fallback.copy(
        order = (value.order + miniMetrics).filter(miniMetrics::contains).distinct(),
        enabled = value.enabled.intersect(miniMetrics.toSet()).ifEmpty { fallback.enabled },
        font = value.font.coerceIn(6, 14), weight = value.weight.coerceIn(300, 700),
        spacing = value.spacing.coerceIn(0, 16), opacity = value.opacity.coerceIn(0, 100),
        textColor = value.textColor ?: fallback.textColor, locked = value.locked,
        passThrough = value.locked && value.passThrough,
        miniPortrait = value.miniPortrait.bounded(), miniLandscape = value.miniLandscape.bounded(),
    )
    fun Float.position(default: Float) = if (isFinite()) coerceIn(0f, 1f) else default
    return value.copy(
        order = (value.order + OverlayMetric.entries).distinct(), enabled = value.enabled.ifEmpty { fallback.enabled },
        font = value.font.coerceIn(10, 30), weight = value.weight.coerceIn(300, 700), size = value.size.coerceIn(65, 160),
        width = value.width.coerceIn(90, 380), radius = value.radius.coerceIn(0, 36), opacity = value.opacity.coerceIn(0, 100),
        period = value.period.coerceIn(1, 5), spacing = value.spacing.coerceIn(0, 16), inset = value.inset.coerceIn(2, 20),
        chartHeight = value.chartHeight.coerceIn(18, 80), chartStroke = value.chartStroke.coerceIn(1, 5),
        chartSeconds = value.chartSeconds.coerceIn(15, 120), passThrough = value.passThrough && value.locked,
        recordControl = id == HudPreset.Recorder || value.recordControl,
        x = value.x.position(fallback.x), y = value.y.position(fallback.y),
        landX = value.landX.position(fallback.landX), landY = value.landY.position(fallback.landY),
    )
}

internal data class OverlayColors(val ink: Int, val fill: Int, val accent: Int)

internal fun OverlayOptions.colors(configuration: Configuration): OverlayColors {
    val dark = when (theme) {
        OverlayTheme.System -> configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        OverlayTheme.Light -> false
        OverlayTheme.Dark -> true
    }
    val tint = textColor ?: if (dark) 0xfff2f6ff.toInt() else 0xff161c28.toInt()
    val base = fillColor ?: if (dark) 0xff121925.toInt() else 0xfffbfcff.toInt()
    val alpha = if (background) opacity * 255 / 100 else 0
    return OverlayColors(tint, (base and 0x00ffffff) or (alpha shl 24),
        accentColor ?: if (dark) 0xff69b3ff.toInt() else 0xff005ec9.toInt())
}

internal fun OverlayMetric.formatted(state: MonitorState, o: OverlayOptions): Pair<String, String> {
    val f = state.frames.stats
    val p = state.power
    val name = when {
        this == OverlayMetric.Power && p.direction == PowerDirection.Charging -> if (p.averagedSeconds == null) "充电" else "充电均值"
        this == OverlayMetric.Power && p.averagedSeconds != null -> "功耗均值"
        this == OverlayMetric.AveragePower && p.direction == PowerDirection.Charging -> "均充"
        this == OverlayMetric.PeakPower && p.direction == PowerDirection.Charging -> "峰充"
        else -> short
    }.takeIf { o.names }.orEmpty()
    val raw = when (this) {
        OverlayMetric.Cpu -> state.hardware?.cpu.number(0)
        OverlayMetric.CpuClock -> state.hardware?.fastest.number(0)
        OverlayMetric.Gpu -> state.hardware?.gpu.number(0)
        OverlayMetric.GpuClock -> state.hardware?.gpuMHz.number(0)
        OverlayMetric.CpuTemp -> state.hardware?.cpuC.number(1)
        OverlayMetric.GpuTemp -> state.hardware?.gpuC.number(1)
        OverlayMetric.Memory -> state.hardware?.pss.number(0)
        OverlayMetric.Efficiency -> state.efficiency?.fpsW.number(1)
        OverlayMetric.Fps -> f.liveFps.number(1)
        OverlayMetric.AverageFps -> f.avgFps.number(1)
        OverlayMetric.High -> f.maxFps.number(1)
        OverlayMetric.Minimum -> f.minFps.number(1)
        OverlayMetric.Low -> f.lowFps.number(1)
        OverlayMetric.Power -> p.watts.number(2)
        OverlayMetric.AveragePower -> p.avgWatts.number(2)
        OverlayMetric.PeakPower -> p.peakWatts.number(2)
        OverlayMetric.Temperature -> p.temperatureC.number(1)
        OverlayMetric.Current -> p.currentMa.number(0)
        OverlayMetric.Voltage -> p.voltageV.number(2)
        OverlayMetric.FrameTime -> f.liveMs?.toDouble().number(1)
        OverlayMetric.Stutters -> f.stutters?.toString()
        OverlayMetric.Duration -> elapsedLabel(state.seconds).takeIf { state.running }
        OverlayMetric.RefreshRate -> state.refreshHz?.toDouble().number(1)?.removeSuffix(".0")
    }
    val unitText = unit.takeIf { o.units && it != name }.orEmpty()
    val numberText = (raw ?: "—").takeIf { o.values }.orEmpty()
    return name to listOf(numberText, unitText).filter(String::isNotEmpty).joinToString(" ")
}

internal fun Double?.number(digits: Int): String? = this?.takeIf(Double::isFinite)?.let {
    String.format(Locale.ROOT, "%.${digits}f", it)
}

internal fun OverlayOptions.adapted(): OverlayOptions {
    val support = DeviceAbilities.sources.value.second
    val available = enabled.filterTo(mutableSetOf()) {
        it.source == null || support[it.source] in listOf(Support.Yes, Support.Missing)
    }
    if (available == enabled) return this
    val fit = when (available.size) {
        0,1 -> 138
        2 -> 200
        else -> width
    }
    return copy(enabled = available, width = minOf(width,fit))
}
