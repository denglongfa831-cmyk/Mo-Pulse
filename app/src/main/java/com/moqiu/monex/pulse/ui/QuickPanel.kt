package com.moqiu.monex.pulse.ui

import android.hardware.display.DisplayManager
import android.view.Display
import com.moqiu.monex.pulse.recording.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.ThemeChoice
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun QuickPanel(
    session: DisplaySession, visible: Boolean, record: (Long?, String?) -> Unit,
    dismiss: () -> Unit, finished: () -> Unit,
) {
    val prefs by session.preferences.state.collectAsState()
    val root by session.permissions.state.collectAsState()
    val allowed = visible && root.verified(prefs.mode) && !root.checking
    val dark = when (prefs.theme) {
        ThemeChoice.System -> isSystemInDarkTheme()
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
    }
    val view = LocalView.current
    var hardware by remember(view) { mutableStateOf(view.isHardwareAccelerated) }
    LaunchedEffect(view) { withFrameNanos { hardware = view.isHardwareAccelerated } }
    val optical = prefs.glass && canUseOptics(hardware)
    val transition = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible) transition.animateTo(1f, motion())
        else {
            transition.animateTo(0f, tween(125))
            finished()
        }
    }
    LaunchedEffect(allowed) {
        if (allowed) {
            session.controls.recoverIfPending()
            session.rates.refresh()
        }
    }
    val capture by remember {
        CaptureRecorder.state.map { it.copy(samples = 0, seconds = 0) }.distinctUntilChanged()
    }.collectAsState(remember { CaptureRecorder.state.value })
    val windows by MonitorRuntime.windows.collectAsState()
    val showing = windows.mounted.isNotEmpty()
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val wide = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
        configuration.screenWidthDp >= 600
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var limit by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(capture.session) {
        if (capture.active) {
            editing = false
            limit = capture.limitSeconds
        }
    }
    PulseTheme(dark, optical, windowContent = true, glassDiffusion = prefs.glassDiffusion, reduceGlassOnScroll = prefs.reduceGlassOnScroll) {
        val source = rememberLayerBackdrop()
        // Size the sampled scene from the controls. A fillMaxSize host here would intercept the game.
        Box(Modifier.widthIn(max = if (wide && !editing) 680.dp else 366.dp).fillMaxWidth(.92f).graphicsLayer {
            alpha = transition.value.coerceIn(0f, 1f)
            scaleX = .94f + transition.value * .06f
            scaleY = scaleX
        }.clip(LargeShape)) {
            if (optical) {
                PulseScene(Modifier.matchParentSize().layerBackdrop(source, reuseContent = true).trackBackdropPosition(source),
                    capture.active, showing, editing, limit)
            }
            CompositionLocalProvider(LocalGlassBackdrop provides source, LocalBlurBackdrop provides source) {
                ScrollGlassWindow { scroll ->
                    GlassSurface(Modifier.fillMaxWidth(), shape = LargeShape, sampleBackdrop = optical) {
                        Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val video by remember {
                                videoState.map { it.copy(seconds = 0) }.distinctUntilChanged()
                            }.collectAsState(remember { videoState.value.copy(seconds = 0) })
                            var more by remember(video) { mutableStateOf(false) }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BrandMark(30.dp)
                                Txt("MoPulse", Type.Section, Modifier.weight(1f))
                                if (!editing && (video.active || video.replay)) {
                                    QuickIcon(Glyph.More, "更多录制操作") { more = !more }
                                }
                                QuickIcon(Glyph.Close, "关闭", dismiss)
                            }
                            if (editing) {
                                Txt("记录时长", Type.Label)
                                DurationEditor(limit, { editing = false }) { limit = it; editing = false; expanded = false }
                            } else {
                                val media: @Composable () -> Unit = {
                                    VideoKeys(video, more, dismiss)
                                    RateChoices(session, allowed)
                                }
                                val metrics: @Composable () -> Unit = {
                                    MonitorToggle(showing, allowed)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Icon(Glyph.Record, Modifier.size(19.dp), palette.accent)
                                        Txt("性能记录", Type.Label, Modifier.weight(1f))
                                        if (capture.active) RecordClock(capture.limitSeconds)
                                        QuickKey(if (capture.active) "停止" else "开始", active = !capture.active,
                                            enabled = allowed || capture.active) { record(limit, capture.session) }
                                    }
                                    if (!capture.active) {
                                        QuickKey(limit?.let { "时长 · " + elapsedLabel(it) } ?: "时长 · 不限时",
                                            Modifier.fillMaxWidth(), glyph = if (expanded) Glyph.Close else Glyph.Edit) {
                                            expanded = !expanded
                                        }
                                        if (expanded) DurationChoices(limit, { limit = it; expanded = false }, { editing = true })
                                        capture.message?.let { Caption(it) }
                                    }
                                    if (!allowed && visible) Caption(if (root.checking) "验证中" else "请验证 Root 或 ADB")
                                }
                                if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { media() }
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { metrics() }
                                } else {
                                    media()
                                    metrics()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickIcon(glyph: Glyph, label: String, click: () -> Unit) {
    GlassSurface(Modifier.size(40.dp).semantics { contentDescription = label }, shape = Pill, onClick = click) {
        Icon(glyph, Modifier.size(18.dp))
    }
}

internal enum class VideoKey(val label: String, val glyph: Glyph, val command: String) {
    Record("开始录屏", Glyph.Video, START_VIDEO),
    Replay("高能回放", Glyph.Reset, START_REPLAY),
    Pause("暂停录制", Glyph.Pause, PAUSE_VIDEO),
    Resume("继续录制", Glyph.Play, RESUME_VIDEO),
    Finish("停止并保存", Glyph.Stop, SAVE_VIDEO),
    Cancel("取消录制", Glyph.Trash, CANCEL_VIDEO),
    Save("保存回放", Glyph.Export, SAVE_REPLAY),
    Close("关闭回放", Glyph.Close, STOP_REPLAY)
}

internal fun VideoState.controls(more: Boolean) = buildList {
    if (phase == Phase.Idle) {
        add(VideoKey.Record)
        add(VideoKey.Replay)
    }
    if (active) {
        add(if (phase == Phase.Paused) VideoKey.Resume else VideoKey.Pause)
        add(VideoKey.Finish)
    }
    if (replay) {
        add(VideoKey.Save)
        add(VideoKey.Close)
    }
    if (more && (active || replay)) {
        if (!active) add(VideoKey.Record)
        if (!replay) add(VideoKey.Replay)
        if (active) add(VideoKey.Cancel)
    }
}

@Composable
private fun VideoKeys(video: VideoState, more: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val rows = remember(video, more) { video.controls(more).chunked(2) }
    if (rows.isEmpty()) Caption(if (video.phase == Phase.Saving) "正在保存…" else "正在准备…")
    rows.forEach { keys ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            keys.forEach { key ->
                QuickKey(key.label, Modifier.weight(1f), glyph = key.glyph,
                    active = key == VideoKey.Save || key == VideoKey.Finish || key == VideoKey.Record) {
                    runCatching {
                        val host = when {
                            key == VideoKey.Record && video.phase == Phase.Idle -> ScreenDialog::class.java
                            key == VideoKey.Replay -> ReplayConsent::class.java
                            else -> null
                        }
                        if (host != null) context.startActivity(android.content.Intent(context, host)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        else context.controlVideo(key.command)
                    }.onFailure {
                        android.widget.Toast.makeText(context, "系统拒绝操作，请从录制页重试", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    dismiss()
                }
            }
            if (keys.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

// The sampled content belongs to this window. A third-party app's Surface is inaccessible.
// Draw a brand pulse that shifts with the controls, with no frame loop while idle.
@Composable
internal fun PulseScene(modifier: Modifier, recording: Boolean, showing: Boolean, editing: Boolean, limit: Long?) {
    val colors = palette
    val position = animateFloatAsState(when {
        editing -> .5f
        recording -> .82f
        limit == null -> .16f
        limit == 300L -> .38f
        limit == 600L -> .62f
        else -> .86f
    }, motion(), label = "脉冲位置")
    val level = animateFloatAsState(if (showing) .66f else .39f, motion(), label = "监视窗")
    val wave = remember { Path() }
    Canvas(modifier) {
        drawRect(colors.background)
        val x = size.width * position.value
        val y = size.height * level.value
        val unit = size.minDimension / 9f
        drawCircle(colors.accentFill, unit * 5, Offset(x, y))
        drawCircle(colors.blueTint.copy(alpha = .25f), unit * 3, Offset(size.width - x, size.height - y))
        wave.apply {
            reset()
            moveTo(0f, y)
            lineTo(x - unit, y)
            lineTo(x - unit * .4f, y - unit * 1.9f)
            lineTo(x + unit * .25f, y + unit * 1.5f)
            lineTo(x + unit, y)
            lineTo(size.width, y)
        }
        drawPath(wave, colors.accent.copy(alpha = .24f), style = Stroke(5.dp.toPx()))
    }
}

@Composable
private fun QuickKey(
    label: String, modifier: Modifier = Modifier, active: Boolean = false, enabled: Boolean = true,
    glyph: Glyph? = null, click: () -> Unit,
) {
    GlassSurface(modifier.heightIn(min = if (glyph == null) 36.dp else 42.dp), shape = Pill, enabled = enabled || active,
        emphasis = if (active) GlassEmphasis.Prominent else GlassEmphasis.Regular,
        onClick = if (enabled) click else null) {
        val tint = if (active) Color.White else if (enabled) palette.ink else palette.muted
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
            glyph?.let { Icon(it, Modifier.size(16.dp), tint) }
            Txt(label, Type.Detail, color = tint, maxLines = 2)
        }
    }
}

@Composable
private fun RateChoices(session: DisplaySession, allowed: Boolean) {
    val context = LocalContext.current
    val rate by session.rates.state.collectAsState()
    val safety by session.controls.state.collectAsState()
    var panel by remember { mutableStateOf(readDefaultPanel(context)) }
    LaunchedEffect(session) {
        session.changed.collect { panel = readDefaultPanel(context) }
    }
    DisposableEffect(context) {
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val current = readDefaultPanel(context)
                if (current != panel) {
                    panel = current
                    session.rates.checkOutside()
                }
            }
        }
        displays.registerDisplayListener(listener, null)
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    val rates = remember(panel) { eligibleRates(panel) }
    val write = allowed && rate.writable && !rate.writing && !safety.busy && !safety.recoveryRequired
    val actual = panel.hz
    val target = rate.target
    val reached = target != null && actual != null && samePanelRate(target, actual)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(Glyph.Rate, Modifier.size(19.dp), palette.accent)
        Txt("刷新率", Type.Label, Modifier.weight(1f))
        Caption(if (rate.writing) "正在核对…" else displayedNumber(actual)?.let { "${formatHz(it)} Hz" } ?: "不可用")
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberGlassScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
        QuickKey("系统默认", active = !rate.hasReceipt && !rate.writing, enabled = write && rate.hasReceipt) {
            session.rates.select(null)
        }
        rates.forEach { hz ->
            QuickKey("${formatHz(hz)} Hz", active = !rate.failure && !rate.writing && reached && rate.applied && hz == target,
                enabled = write && rates.size > 1) { session.rates.select(hz) }
        }
    }
    if (!rate.writing) {
        if (safety.recoveryRequired) Caption("请先在显示页完成恢复")
        else rateFeedback(rate, actual, rates)?.let { Caption(it) }
    }
}

@Composable
private fun RecordClock(limit: Long?) {
    val time by remember { CaptureRecorder.state.map { it.seconds }.distinctUntilChanged() }
        .collectAsState(remember { CaptureRecorder.state.value.seconds })
    val text = limit?.let { "剩 " + elapsedLabel((it - time).coerceAtLeast(0)) } ?: elapsedLabel(time)
    Txt(text, Type.Detail, color = palette.accent)
}

@Composable
private fun MonitorToggle(showing: Boolean, allowed: Boolean) {
    val context = LocalContext.current
    val store = remember { OverlayPreferences.get(context) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(Glyph.Layers, Modifier.size(19.dp), palette.accent)
        Txt("悬浮监视窗", Type.Label, Modifier.weight(1f))
        GlassToggle(showing, "悬浮监视窗", allowed) {
            if (!showing && store.state.value.values.none(HudProfile::visible)) {
                store.update(HudPreset.Mini) { it.copy(enabled = true, hidden = false) }
            }
            MonitorRuntime.hideWindowsFromTile(showing)
        }
    }
}

@Composable
private fun DurationChoices(limit: Long?, choose: (Long?) -> Unit, edit: () -> Unit) {
    val custom = limit != null && limit != 300L && limit != 600L
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberGlassScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
        QuickKey("不限时", active = limit == null) { choose(null) }
        QuickKey("5 分钟", active = limit == 300L) { choose(300L) }
        QuickKey("10 分钟", active = limit == 600L) { choose(600L) }
        QuickKey(if (custom) elapsedLabel(requireNotNull(limit)) else "自定义", active = custom, click = edit)
    }
}

internal fun quickDuration(minutes: String, seconds: String): Long? {
    if (minutes.length > 4 || seconds.length > 2 || (minutes + seconds).any { it !in '0'..'9' }) return null
    val rest = seconds.toLongOrNull() ?: 0
    if (rest > 59) return null
    return ((minutes.toLongOrNull() ?: 0) * 60 + rest).takeIf { it > 0 }
}

// An inline dialog keeps the window non-focusable, including during numeric entry.
@Composable
internal fun DurationEditor(initial: Long?, cancel: () -> Unit, accept: (Long) -> Unit) {
    var minutes by remember { mutableStateOf(initial?.div(60)?.toString().orEmpty()) }
    var seconds by remember { mutableStateOf(initial?.rem(60)?.toString().orEmpty()) }
    var minuteField by remember { mutableStateOf(true) }
    var replace by remember { mutableStateOf(true) }
    val value = quickDuration(minutes, seconds)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        QuickKey("${minutes.ifEmpty { "0" }} 分", Modifier.weight(1f), minuteField) { minuteField = true; replace = true }
        QuickKey("${seconds.ifEmpty { "0" }} 秒", Modifier.weight(1f), !minuteField) { minuteField = false; replace = true }
        QuickKey("退格") {
            if (minuteField) minutes = minutes.dropLast(1) else seconds = seconds.dropLast(1)
            replace = false
        }
    }
    for (row in 0..1) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(5) { column ->
                val digit = ((row * 5 + column + 1) % 10).toString()
                QuickKey(digit, Modifier.weight(1f)) {
                    val before = if (replace) "" else if (minuteField) minutes else seconds
                    val next = before + digit
                    if (minuteField) minutes = next.take(4) else seconds = next.take(2)
                    replace = false
                }
            }
        }
    }
    AdaptiveColumns {
        QuickKey("取消", Modifier.weight(1f), click = cancel)
        QuickKey(if ((seconds.toIntOrNull() ?: 0) > 59) "秒数须小于 60" else "确定",
            Modifier.weight(1f), value != null, value != null) { value?.let(accept) }
    }
}
