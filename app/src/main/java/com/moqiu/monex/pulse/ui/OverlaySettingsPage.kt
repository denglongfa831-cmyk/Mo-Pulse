package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.clickable
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.moqiu.monex.pulse.monitor.*
import kotlin.math.abs

@Composable
internal fun rememberMonitorStart(): (Boolean) -> Unit {
    val context = LocalContext.current
    return { record -> MonitorRuntime.requestStart(context, record) }
}

@Composable
internal fun OverlayCenter(onEdit: (HudPreset) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { OverlayPreferences.get(context) }
    val profiles by prefs.state.collectAsState()
    val state = monitorStatus()
    val windows by MonitorRuntime.windows.collectAsState()
    val hiddenByTile by MonitorRuntime.tileWindowsHidden.collectAsState()
    val start = rememberMonitorStart()
    var pending by rememberSaveable { mutableStateOf<HudPreset?>(null) }
    var awaitingReturn by rememberSaveable { mutableStateOf(false) }
    var explanation by rememberSaveable { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }

    fun enable(id: HudPreset) {
        prefs.update(id) { it.copy(enabled = true, hidden = false) }
        MonitorRuntime.hideWindowsFromTile(false)
        feedback = null
        start(false)
    }

    fun checkPermission(id: HudPreset?) {
        val allowed = Settings.canDrawOverlays(context)
        MonitorRuntime.refreshOverlayPermission(context)
        if (allowed && id != null) enable(id)
        else if (!allowed) {
            pending = id
            explanation = true
        }
    }

    val settingsResult = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        MonitorRuntime.refreshOverlayPermission(context)
        if (!Settings.canDrawOverlays(context)) {
            awaitingReturn = false
            pending = null
            feedback = "系统尚未授权，需要时可重新打开设置。"
        }
    }

    val activePage = LocalPageActive.current
    LaunchedEffect(windows.allowed, awaitingReturn, activePage) {
        if (activePage && windows.allowed && awaitingReturn) {
            pending?.let { enable(it) }
            if (pending == null && profiles.values.any(HudProfile::visible)) start(false)
            pending = null
            awaitingReturn = false
            feedback = "系统悬浮窗权限已授予"
        }
    }
    LaunchedEffect(activePage) { if (activePage) MonitorRuntime.refreshOverlayPermission(context) }

    val selected = profiles.values.count(HudProfile::visible)
    val enabled = profiles.values.count { it.enabled }
    DisplayCard {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            SectionTitle("窗口状态", "$enabled 个启用")
            InstrumentValue(windows.mounted.size.toString(), "个运行", 36, true)
            DisplayDivider()
            InfoRow("系统悬浮窗权限", if (windows.allowed) "已授权" else "未授权")
            InfoRow("采集服务", when {
                state.running && hiddenByTile -> "运行中 · 磁贴隐藏了窗口"
                state.running && windows.suppressed -> "运行中 · 显示保护暂时隐藏窗口"
                state.running -> "运行中"
                state.initializing -> "正在启动"
                else -> "已停止"
            })
            feedback?.let { Caption(it) }
            state.message?.let { GlassNotice(it) }
            if (windows.allowed && state.running && !windows.suppressed && !hiddenByTile && selected > windows.mounted.size) {
                Caption("有悬浮监视窗尚未挂载。若持续无显示，请检查系统后台限制。")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (!windows.allowed) Action("去授权", prominent = true) { checkPermission(null) }
                if (windows.allowed && selected > 0 && (!state.running || hiddenByTile)) {
                    Action("恢复已启用窗口", enabled = !state.initializing, prominent = true) {
                        MonitorRuntime.hideWindowsFromTile(false)
                        start(false)
                    }
                }
                if (profiles.values.any { it.options.locked }) Action("解锁全部") { prefs.unlockAll() }
                Action("后台设置") {
                    val app = Uri.parse("package:${context.packageName}")
                    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)) }
                        .onFailure { feedback = "系统未提供应用后台设置入口" }
                }
            }
            Caption("系统回收服务时，重新打开应用可恢复已启用的窗口；后台限制可在应用设置查看。")
        }
    }

    val groups = listOf(
        "状态栏" to listOf(HudPreset.Mini),
        "实时读数" to listOf(HudPreset.Fps, HudPreset.Power, HudPreset.Numbers, HudPreset.Vertical),
        "趋势与记录" to listOf(HudPreset.Trends, HudPreset.Pacing, HudPreset.Recorder, HudPreset.Custom),
    )
    groups.forEach { (title, presets) ->
        Module(title) {
            presets.forEachIndexed { index, id ->
                if (index > 0) DisplayDivider()
                val profile = profiles.getValue(id)
                val status = when {
                    !profile.enabled -> "已关闭"
                    profile.hidden || hiddenByTile -> "已隐藏"
                    windows.suppressed -> "保护中"
                    id in windows.mounted -> "运行中"
                    else -> "等待挂载"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f).heightIn(min = Rhythm.tap).clickable { onEdit(id) },
                        verticalArrangement = Arrangement.Center) {
                        Txt(id.title, Type.Section)
                        Caption(if (profile.enabled) "$status · ${profile.options.visible.size} 项" else id.detail)
                    }
                    ReportIconButton(Glyph.Edit, "设置${id.title}") { onEdit(id) }
                    GlassToggle(profile.enabled, "启用${id.title}", onChange = {
                        if (profile.enabled) prefs.update(id) { it.copy(enabled = false, hidden = false) }
                        else checkPermission(id)
                    })
                }
                if (profile.enabled) {
                    HudPreview(id, profile.options, mini = true)
                    Action(if (profile.hidden || hiddenByTile) "显示窗口" else "隐藏窗口", Modifier.fillMaxWidth()) {
                        if (profile.hidden || hiddenByTile) checkPermission(id)
                        else prefs.update(id) { it.copy(hidden = true) }
                    }
                }
            }
        }
    }

    if (explanation) DisplayModal("显示在其他应用上层", onDismiss = {
        explanation = false
        pending = null
    }) { _ ->
        StatusLine(Glyph.Layers, "允许游戏内显示读数", "在系统设置中为 MoPulse 开启悬浮窗权限，返回后自动复查。")
        Action("前往系统授权", Modifier.fillMaxWidth(), prominent = true) {
            val app = Uri.parse("package:${context.packageName}")
            awaitingReturn = true
            val launched = runCatching { settingsResult.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app)) }
                .recoverCatching { settingsResult.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }.isSuccess
            if (!launched) {
                awaitingReturn = false
                feedback = "此设备未提供悬浮窗授权页面"
                pending = null
            }
            explanation = false
            // The pending preset must survive the transition to system settings.
        }
    }
}

@Composable
internal fun OverlaySettingsPage(id: HudPreset) {
    val context = LocalContext.current
    val prefs = remember { OverlayPreferences.get(context) }
    val profiles by prefs.state.collectAsState()
    val options = profiles.getValue(id).options
    val isMini = id == HudPreset.Mini
    fun alter(change: (OverlayOptions) -> OverlayOptions) = prefs.options(id, change)
    var page by rememberSaveable(id) { mutableIntStateOf(0) }
    var colorField by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var reset by rememberSaveable(id) { mutableStateOf(false) }
    var editLandscape by rememberSaveable(id) { mutableStateOf(false) }
    SectionTitle(id.title, if (profiles.getValue(id).enabled) "已启用" else "未启用")
    HudPreview(id, options, miniatureLandscape = editLandscape)
    if (isMini) {
        val pos = options.miniPosition(editLandscape)
        Caption("${if (editLandscape) "横屏" else "竖屏"} · ${pos.anchor.label} · 水平 ${pos.x} dp · 顶部 ${pos.y} dp")
    } else Caption("实时预览 · ${options.layout.label} · ${options.visible.size} 项 · ${options.size}%")
    val sections = if (isMini) listOf("指标", "外观", "位置") else listOf("指标", "外观", "曲线", "操作")
    DisplaySegmentedTrack(sections, page.coerceIn(sections.indices), true) { page = it }
    DisplayCard {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (page) {
                0 -> {
                    if (!isMini) {
                        DisplayToggleRow("显示项目名称", options.names) { alter { it.copy(names = !it.names) } }
                        DisplayToggleRow("显示数值", options.values) { alter { it.copy(values = !it.values) } }
                        DisplayToggleRow("显示单位", options.units) { alter { it.copy(units = !it.units) } }
                        DisplayDivider()
                    }
                    SectionTitle("显示顺序", "长按手柄排序")
                    options.order.forEachIndexed { index, metric ->
                        key(metric) {
                            if (index != 0) DisplayDivider()
                            OverlayMetricRow(metric, index, options, toggle = {
                                alter { current ->
                                    if (metric !in current.enabled) current.copy(enabled = current.enabled + metric)
                                    else if (current.enabled.size > 1) current.copy(enabled = current.enabled - metric) else current
                                }
                            }) { prefs.reorder(id, metric, it) }
                        }
                    }
                }
                1 -> if (isMini) {
                    OverlayStepper("字号", options.font, 6..14, 1, " sp") { n -> alter { it.copy(font = n) } }
                    OverlayStepper("字重", options.weight, 300..700, 100, "") { n -> alter { it.copy(weight = n) } }
                    OverlayStepper("指标间距", options.spacing, 0..16, 1, " dp") { n -> alter { it.copy(spacing = n) } }
                    OverlayStepper("背景不透明度", options.opacity, 0..100, 5, "%") { n -> alter { it.copy(opacity = n) } }
                    OverlayColorRow("字体颜色", options.textColor) { colorField = "字体颜色" }
                } else {
                    DisplaySegmentedTrack(OverlayLayout.entries.map(OverlayLayout::label), options.layout.ordinal, true) { at ->
                        alter { it.copy(layout = OverlayLayout.entries[at]) }
                    }
                    DisplaySegmentedTrack(OverlayTheme.entries.map(OverlayTheme::label), options.theme.ordinal, true) { at ->
                        alter { it.copy(theme = OverlayTheme.entries[at]) }
                    }
                    DisplaySectionTitle("文字")
                    OverlayStepper("字体大小", options.font, 10..30, 1, " sp") { n -> alter { it.copy(font = n) } }
                    OverlayStepper("字重", options.weight, 300..700, 100, "") { n -> alter { it.copy(weight = n) } }
                    DisplayDivider()
                    DisplaySectionTitle("窗口尺寸")
                    OverlayStepper("窗口宽度", options.width, 90..380, 10, " dp") { n -> alter { it.copy(width = n) } }
                    OverlayStepper("缩放", options.size, 65..160, 5, "%") { n -> alter { it.copy(size = n) } }
                    OverlayStepper("内边距", options.inset, 2..20, 2, " dp") { n -> alter { it.copy(inset = n) } }
                    OverlayStepper("指标间距", options.spacing, 0..16, 2, " dp") { n -> alter { it.copy(spacing = n) } }
                    DisplayDivider()
                    DisplaySectionTitle("背景与颜色")
                    OverlayStepper("圆角", options.radius, 0..36, 3, " dp") { n -> alter { it.copy(radius = n) } }
                    OverlayStepper("背景不透明度", options.opacity, 0..100, 5, "%") { n -> alter { it.copy(opacity = n) } }
                    DisplayToggleRow("显示背景", options.background) { alter { it.copy(background = !it.background) } }
                    OverlayColorRow("字体颜色", options.textColor) { colorField = "字体颜色" }
                    OverlayColorRow("指标强调色", options.accentColor) { colorField = "指标强调色" }
                    OverlayColorRow("背景颜色", options.fillColor) { colorField = "背景颜色" }
                }
                2 -> if (isMini) {
                    val position = options.miniPosition(editLandscape)
                    fun move(change: (MiniPosition) -> MiniPosition) = alter { it.withMiniPosition(editLandscape, change(position)) }
                    DisplaySegmentedTrack(listOf("竖屏", "横屏"), if (editLandscape) 1 else 0, true) { editLandscape = it == 1 }
                    DisplaySectionTitle("对齐安全区域")
                    DisplaySegmentedTrack(MiniAnchor.entries.map { it.label }, position.anchor.ordinal, true) { at ->
                        move { it.copy(anchor = MiniAnchor.entries[at], x = 0) }
                    }
                    OverlayStepper("水平偏移", position.x, -72..72, 2, " dp") { n -> move { it.copy(x = n) } }
                    OverlayStepper("距安全区顶部", position.y, 0..44, 1, " dp") { n -> move { it.copy(y = n) } }
                    DisplayDivider()
                    DisplayToggleRow("锁定位置", options.locked) { alter { it.copy(locked = !it.locked, passThrough = false) } }
                    DisplayToggleRow("触摸穿透", options.passThrough, enabled = options.locked) { alter { it.copy(passThrough = !it.passThrough) } }
                    Caption("可从悬浮监视窗或通知快捷面板解锁、关闭。")
                } else {
                    DisplaySectionTitle("显示曲线")
                    for (chart in HudChart.entries) {
                        DisplayToggleRow(chart.label, chart in options.charts) {
                            alter { it.copy(charts = if (chart in it.charts) it.charts - chart else it.charts + chart) }
                        }
                    }
                    DisplayDivider()
                    DisplaySectionTitle("曲线样式")
                    OverlayStepper("曲线高度", options.chartHeight, 18..80, 4, " dp") { n -> alter { it.copy(chartHeight = n) } }
                    OverlayStepper("线条粗细", options.chartStroke, 1..5, 1, " dp") { n -> alter { it.copy(chartStroke = n) } }
                    OverlayStepper("时间范围", options.chartSeconds, 15..120, 15, " 秒") { n -> alter { it.copy(chartSeconds = n) } }
                    OverlayColorRow("曲线颜色", options.chartColor) { colorField = "曲线颜色" }
                }
                else -> {
                    DisplaySectionTitle("移动与触控")
                    DisplayToggleRow("边缘吸附", options.snap) { alter { it.copy(snap = !it.snap) } }
                    DisplayToggleRow("锁定位置", options.locked) { alter { it.copy(locked = !it.locked, passThrough = false) } }
                    DisplayToggleRow("触摸穿透", options.passThrough, enabled = options.locked) {
                        alter { it.copy(passThrough = !it.passThrough) }
                    }
                    Caption("锁定后可穿透。可在通知栏或悬浮监视窗页解锁。")
                    DisplayDivider()
                    if (id != HudPreset.Recorder) DisplayToggleRow("添加记录按钮", options.recordControl) {
                        alter { it.copy(recordControl = !it.recordControl) }
                    }
                    OverlayStepper("刷新间隔", options.period, 1..5, 1, " 秒") { n -> alter { it.copy(period = n) } }
                    Action("重置横竖屏位置", Modifier.fillMaxWidth()) {
                        val d = id.defaults()
                        alter { it.copy(x = d.x, y = d.y, landX = d.landX, landY = d.landY) }
                    }
                }
            }
        }
    }
    Action("恢复此悬浮监视窗默认设置", Modifier.fillMaxWidth()) { reset = true }

    colorField?.let { field ->
        val old = when (field) {
            "字体颜色" -> options.textColor
            "背景颜色" -> options.fillColor
            "指标强调色" -> options.accentColor
            else -> options.chartColor
        }
        fun setColor(color: Int?) = alter {
            when (field) {
                "字体颜色" -> it.copy(textColor = color)
                "背景颜色" -> it.copy(fillColor = color)
                "指标强调色" -> it.copy(accentColor = color)
                else -> it.copy(chartColor = color)
            }
        }
        DisplayModal(field, sheet = true, onDismiss = { colorField = null }) { close ->
            var value by rememberSaveable(field) { mutableStateOf(old?.hexColor()?.drop(1).orEmpty()) }
            io.github.neoruaa.glasmio.ui.GlasmioTextField(value, { raw -> value = raw.filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }.take(6) },
                Modifier.fillMaxWidth().surfaceMaterial(ControlShape)
                    .semantics { contentDescription = "RGB 色值" }, placeholder = "RRGGBB")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0xffffff, 0x18191c, 0x007AFF, 0x6397f4, 0xffc87b).forEach { rgb ->
                    val label = rgb.hexColor()
                    Box(Modifier.size(Rhythm.tap).clip(ControlShape).background(Color(rgb or 0xff000000.toInt()))
                        .border(if (value.equals(label.drop(1), true)) 3.dp else 1.dp, palette.ink, ControlShape).semantics { contentDescription = label }
                        .clickable { value = label.drop(1) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("恢复主题色") { setColor(null); close() }
                val input = value.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(0xff000000.toInt())
                Action("应用", prominent = true, enabled = input != null) { setColor(input); close() }
            }
        }
    }
    if (reset) DisplayModal("恢复此悬浮监视窗", onDismiss = { reset = false }) { close ->
        Caption("恢复当前预设的指标、外观、触控及横竖屏位置。")
        Action("恢复默认配置", Modifier.fillMaxWidth(), prominent = true) { alter { id.defaults() }; close() }
    }
}

@Composable
private fun HudPreview(id: HudPreset, options: OverlayOptions, mini: Boolean = false, miniatureLandscape: Boolean = false) {
    val state by MonitorRuntime.state.collectAsState()
    val chart = if (options.charts.isEmpty()) emptyList() else MonitorRuntime.chart.collectAsState().value
    val capture = if (!options.recordControl) remember { CaptureState() } else CaptureRecorder.state.collectAsState().value
    val density = LocalDensity.current
    if (id == HudPreset.Mini) {
        val position = options.miniPosition(miniatureLandscape)
        BoxWithConstraints(Modifier.fillMaxWidth().height(if (mini) 48.dp else 90.dp).clip(ControlShape)
            .background(Color(0xff171e2a)).padding(horizontal = 7.dp, vertical = 5.dp)) {
            val px = with(density) { maxWidth.roundToPx() }
            val limit = with(density) { maxHeight.roundToPx() }
            AndroidView(factory = { HudContent(it) }, modifier = Modifier.layout { measurable, constraints ->
                val child = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val (x, y) = miniCoordinates(position, (px - child.width).coerceAtLeast(0),
                    (limit - child.height).coerceAtLeast(0), density.density)
                layout(px, limit) { child.place(x, y) }
            }, update = {
                it.style(id, options, px, limit, true)
                it.render(state, emptyList(), capture)
            })
        }
        return
    }
    val drawn = if (mini) options.copy(size = minOf(options.size, 75), chartHeight = minOf(options.chartHeight, 24)) else options
    val width = (drawn.width * drawn.size / 100f).dp
    BoxWithConstraints(Modifier.fillMaxWidth().then(if (mini) Modifier else Modifier.surfaceMaterial(ControlShape)).padding(8.dp),
        contentAlignment = Alignment.Center) {
        val fitted = width.coerceAtMost(maxWidth)
        val px = with(density) { fitted.roundToPx() }
        val limit = with(density) { (if (mini) 130.dp else 280.dp).roundToPx() }
        AndroidView(factory = { HudContent(it) }, modifier = Modifier.width(fitted), update = {
            it.style(id, drawn, px, limit, true)
            it.render(state, chart, capture)
        })
    }
}
@Composable
private fun OverlayMetricRow(metric: OverlayMetric, index: Int, options: OverlayOptions, toggle: () -> Unit, move: (Int) -> Unit) {
    val active = metric in options.enabled
    val askMove by rememberUpdatedState(move)
    val handleColor = palette.muted
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(metric.title, Type.Body, Modifier.weight(1f))
        GlassToggle(active, metric.title, enabled = !active || options.enabled.size > 1, onChange = toggle)
        Box(Modifier.size(48.dp).semantics {
            contentDescription = "拖动排序 · ${metric.title}"
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction("上移") { askMove(-1); true })
                if (index < options.order.lastIndex) add(CustomAccessibilityAction("下移") { askMove(1); true })
            }
        }.pointerInput(metric) {
            var distance = 0f
            val threshold = 48.dp.toPx()
            detectDragGesturesAfterLongPress(onDragStart = { distance = 0f }) { change, drag ->
                change.consume()
                distance += drag.y
                while (abs(distance) >= threshold) {
                    val shift = if (distance > 0) 1 else -1
                    askMove(shift)
                    distance -= threshold * shift
                }
            }
        }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(22.dp)) {
                for (i in 1..3) {
                    val y = size.height * i / 4f
                    drawLine(handleColor, Offset(size.width * .2f, y), Offset(size.width * .8f, y), 1.5.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun OverlayStepper(label: String, value: Int, range: IntRange, step: Int, unit: String, update: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
        Txt(label, Type.Body, Modifier.padding(top = 7.dp, bottom = 7.dp, end = 6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OverlayStepButton("−", "减小$label", value > range.first) { update((value - step).coerceIn(range)) }
            Txt("$value$unit", Type.Label)
            OverlayStepButton("+", "增大$label", value < range.last) { update((value + step).coerceIn(range)) }
        }
    }
}

@Composable
private fun OverlayStepButton(symbol: String, label: String, enabled: Boolean, action: () -> Unit) {
    io.github.neoruaa.glasmio.ui.GlasmioIconButton(
        onClick = action, enabled = enabled, size = Rhythm.tap,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        Txt(symbol, Type.Body, color = if (enabled) palette.accent else palette.muted)
    }
}

@Composable
private fun OverlayColorRow(label: String, color: Int?, action: () -> Unit) {
    io.github.neoruaa.glasmio.ui.GlasmioListRow(
        title = label, onClick = action, showTopSeparator = false, detail = color?.hexColor() ?: "跟随样式",
        leading = { if (color != null) Box(Modifier.size(19.dp).clip(Pill).background(Color(color)).border(1.dp, palette.stroke, Pill)) },
    )
}

private fun Int.hexColor() = "#%06X".format(this and 0xffffff)
