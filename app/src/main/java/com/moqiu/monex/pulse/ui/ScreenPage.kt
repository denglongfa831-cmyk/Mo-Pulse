package com.moqiu.monex.pulse.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.elapsedLabel
import com.moqiu.monex.pulse.preferences.PulsePreferences
import com.moqiu.monex.pulse.preferences.ThemeChoice
import com.moqiu.monex.pulse.recording.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop

@Composable
internal fun ScreenPage(initial: Boolean? = null, games: () -> Unit = {}, history: () -> Unit = {},
                        close: (() -> Unit)? = null) {
    val context = LocalContext.current
    val state by videoState.pageState()
    val prefs = remember { context.getSharedPreferences("screen_video", 0) }
    var options by remember { mutableStateOf(ScreenOptions.read(context)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            options = ScreenOptions.read(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var editing by remember { mutableStateOf(false) }
    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null && state.phase == Phase.Idle) {
            runCatching {
                context.startForegroundService(Intent(context, ScreenService::class.java).putExtra("projection", data))
            }.onFailure { Toast.makeText(context, "系统拒绝启动录屏", Toast.LENGTH_SHORT).show() }
            close?.invoke()
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.RECORD_AUDIO] != true) {
            Toast.makeText(context, "未授权内录，仅录制画面", Toast.LENGTH_SHORT).show()
        }
        projection.launch(context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
    var replay by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initial ?: (state.phase == Phase.Replay)) }
    if (close == null) {
        DisplaySegmentedTrack(listOf("录屏", "高能回放"), if (replay) 1 else 0, true, directDrag = true) {
            replay = it == 1
            editing = false
        }
    }
    if (state.phase == Phase.Starting || state.phase == Phase.Saving) {
        Panel { StatusLine(Glyph.Video, if (state.phase == Phase.Starting) "正在准备…" else "正在保存…") }
        return
    }
    val editReplay = close == null && replay
    if (close == null && !editing && (if (editReplay) !state.replay else !state.active)) {
        androidx.compose.animation.Crossfade(targetState = editReplay, animationSpec = motion(), label = "录制预设") { standby ->
            RecordingSettings(standby, options, { options.copy(seconds = it).save(context) }, { editing = true })
        }

    }
    if (state.phase != Phase.Idle && (close != null || (editReplay && state.replay) || (!editReplay && state.active))) {
        Panel {
            if (state.active && (close != null || !editReplay)) {
                SectionTitle(if (state.phase == Phase.Paused) "录制已暂停" else "录制中", state.subtitle)
                AdaptiveColumns {
                    Action(state.action, Modifier.weight(1f)) {
                        context.controlVideo(if (state.phase == Phase.Paused) RESUME_VIDEO else PAUSE_VIDEO)
                    }
                    Action("停止并保存", Modifier.weight(1f), prominent = true) {
                        context.controlVideo(SAVE_VIDEO)
                        close?.invoke()
                    }
                }
                Action("取消录制", Modifier.fillMaxWidth()) {
                    context.controlVideo(CANCEL_VIDEO)
                    close?.invoke()
                }
            }
            if (state.replay && (close != null || editReplay)) {
                SectionTitle("高能回放", "待命中")
                AdaptiveColumns {
                    Action("保存回放", Modifier.weight(1f), prominent = true) { context.controlVideo(SAVE_REPLAY) }
                    Action("关闭回放", Modifier.weight(1f)) {
                        context.controlVideo(STOP_REPLAY)
                        close?.invoke()
                    }
                }
            }
        }
    }
    if (close != null && state.active && state.replay) return
    if (!editReplay && state.active) return
    if (editing && !editReplay) {
        Panel {
            Txt("自定义时长", Type.Section)
            DurationEditor(options.seconds.takeIf { it > 0 }, { editing = false }) {
                options.copy(seconds = it).save(context)
                editing = false
            }
        }
        return
    }
    if (close != null) RecordingSettings(false, options, { options.copy(seconds = it).save(context) }, { editing = true }, compact = true)
    if (editReplay && !state.replay) {
        Action("开启高能回放", Modifier.fillMaxWidth(), prominent = true) {
            context.startActivity(Intent(context, ReplayConsent::class.java))
            close?.invoke()
        }
    } else if (!editReplay) {
        Action("开始录屏", Modifier.fillMaxWidth(), prominent = true) {
            if (state.replay) {
                context.controlVideo(START_VIDEO)
                close?.invoke()
            } else permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        }
    }
    if (editReplay) {
        GameAutomation(games)
        RecentReplays(history)
    }
}

@Composable
private fun RecordingSettings(replay: Boolean, movie: ScreenOptions, limit: (Long) -> Unit, edit: () -> Unit, compact: Boolean = false) {
    val context = LocalContext.current
    var standby by remember { mutableStateOf(ScreenOptions.read(context, replay = true)) }
    val options = if (replay) standby else movie
    fun update(value: ScreenOptions) {
        if (replay) standby = value
        value.save(context, replay)
    }
    val controls: @Composable () -> Unit = {
        QualityControls(options, ::update)
        if (replay) {
            Txt("回放时长", Type.Label)
            DisplaySegmentedTrack(listOf("15 秒", "30 秒", "1 分钟", "2 分钟"), ScreenOptions.windows.indexOf(options.seconds), true) {
                update(options.copy(seconds = ScreenOptions.windows[it]))
            }
        } else {
            val limits = listOf(0L, 60L, 300L)
            val selected = limits.indexOf(options.seconds).let { if (it < 0) 3 else it }
            Txt(if (selected == 3) "时长 · ${elapsedLabel(options.seconds)}" else "时长", Type.Label)
            DisplaySegmentedTrack(listOf("不限时", "1 分钟", "5 分钟", "自定义"), selected, true) {
                if (it == 3) edit() else limit(limits[it])
            }
        }
    }
    val grid: @Composable () -> Unit = {
        Presets(options.preset, compact) { update(options.copy(preset = it)) }
        Budget(options, replay)
    }
    if (!compact) Panel {
        grid()
        controls()
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 590.dp) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) { grid() }
            Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { controls() }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            grid()
            controls()
        }
    }
}

@Composable
private fun Presets(current: Quality, compact: Boolean, select: (Quality) -> Unit) {
    val glyphs = listOf(Glyph.Battery, Glyph.Bolt, Glyph.Picture, Glyph.Star, Glyph.Edit)
    @Composable fun card(item: Quality, modifier: Modifier) {
        val active = current == item
        val strength by androidx.compose.animation.core.animateFloatAsState(
            if (active) 1f else 0f, motion(), label = "画质选择")
        val color = if (active) palette.accent else palette.ink
        Row(modifier.graphicsLayer {
            scaleX = .985f + strength * .015f
            scaleY = scaleX
        }.clip(ControlShape)
            .background(palette.muted.copy(alpha = .065f))
            .background(palette.accent.copy(alpha = .12f * strength))
            .border(1.dp, palette.accent.copy(alpha = strength * .5f), ControlShape)
            .selectable(active, role = androidx.compose.ui.semantics.Role.RadioButton) { select(item) }
            .heightIn(min = 48.dp).padding(horizontal = 9.dp, vertical = if (compact) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(glyphs[item.ordinal], Modifier.size(18.dp), if (active) color else palette.muted)
            Column(Modifier.weight(1f)) {
                Txt(item.title, Type.Label, color = color)
                if (!compact) item.spec?.let {
                    val res = listOf("原画", "2K", "1080P", "720P")[it.resolution - 1]
                    val fps = if (it.fps == 0) "DYN" else "${it.fps} FPS"
                    Caption("$res · $fps")
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(2) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(2) { card(Quality.entries[row * 2 + it], Modifier.weight(1f)) }
            }
        }
        card(Quality.Custom, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Budget(options: ScreenOptions, replay: Boolean) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val spec = options.target
    val settings = remember(config.orientation, config.densityDpi, spec.resolution, spec.fps) {
        context.encoderSettings(options)
    }
    val bps = if (spec.mbps == 0) settings.estimatedBps() else spec.mbps * 1_000_000
    val mb = (VideoBudget.estimate(bps, if (replay) options.seconds else 60, settings.audioSource != 0) + 500_000) / 1_000_000
    val rate = if (spec.mbps == 0) "自动约 ${bps / 1_000_000}" else "${spec.mbps}"
    val space = if (replay) "预计缓存约 $mb MB" else "约 $mb MB/分钟"
    Caption("$rate Mbps · $space")
}

@Composable
private fun QualityControls(options: ScreenOptions, update: (ScreenOptions) -> Unit) {
    androidx.compose.animation.AnimatedVisibility(options.preset == Quality.Custom) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Txt("分辨率", Type.Label)
            DisplaySegmentedTrack(listOf("原画", "2K", "1080P", "720P"), options.resolution - 1, true) {
                update(options.copy(resolution = it + 1))
            }
            Txt("目标帧率", Type.Label)
            DisplaySegmentedTrack(listOf("30", "60", "90", "120", "DYN"), ScreenOptions.rates.indexOf(options.fps), true) {
                update(options.copy(fps = ScreenOptions.rates[it]))
            }
            DisplayToggleRow("自动码率", options.auto) { update(options.copy(auto = !options.auto)) }
            androidx.compose.animation.AnimatedVisibility(!options.auto) {
                var draft by remember { mutableStateOf<String?>(null) }
                var dragging by remember { mutableIntStateOf(options.mbps) }
                LaunchedEffect(options.mbps) { dragging = options.mbps }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Txt("目标码率", Type.Label, Modifier.weight(1f))
                        ReportTextButton("$dragging Mbps") { draft = dragging.toString() }
                    }
                    GlasmioSlider(value = dragging.toFloat(), valueRange = 2f..80f,
                        onValueChange = {
                            val next = it.roundToInt().coerceIn(2, 80)
                            if (next != dragging) {
                                dragging = next
                                update(options.copy(mbps = next))
                            }
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .semantics { contentDescription = "目标码率，Mbps" })
                }
                draft?.let { text ->
                    ReportDialog("目标码率 · Mbps", { draft = null }, compact = true) {
                        ReportField(text, "2–80") { if (it.length <= 2 && it.all(Char::isDigit)) draft = it }
                        val value = text.toIntOrNull() ?: 0
                        if (value !in 2..80) Caption("请输入 2–80 的整数")
                        Action("确定", Modifier.fillMaxWidth(), enabled = value in 2..80, prominent = true) {
                            update(options.copy(mbps = value))
                            draft = null
                        }
                    }
                }
            }
        }
    }
}

// A single translucent host for tile, notification, automatic and in-app consent.
class ReplayConsent : ComponentActivity() {
    private var ownsRequest = false

    override fun onDestroy() {
        if (ownsRequest && !isChangingConfigurations) ReplaySettings.requesting = false
        super.onDestroy()
    }

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val grant = result.data
        val target = intent.getStringExtra(AUTO_GAME)
        if (target != null && !validTarget(target)) return@registerForActivityResult finish()
        if (result.resultCode != Activity.RESULT_OK || grant == null) return@registerForActivityResult finish()
        if (videoState.value.active && !videoState.value.replay) {
            startService(Intent(this, ScreenService::class.java).setAction(START_REPLAY).putExtra(AUTO_GAME, target).apply {
                if (target == null) removeExtra(AUTO_GAME)
            })
        } else if (videoState.value.phase == Phase.Idle) {
            runCatching {
                startForegroundService(Intent(this, ScreenService::class.java)
                    .setAction(START_REPLAY).putExtra("projection", grant).apply {
                        if (target != null) putExtra(AUTO_GAME, target)
                    })
            }.onFailure {
                ReplaySettings.failedRequest = target
                Toast.makeText(this, "系统拒绝启动回放", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    private fun validTarget(pkg: String) = ReplaySettings.read(this).let { it.enabled && pkg in it.games }

    private fun consent() {
        if (videoState.value.phase != Phase.Idle) {
            if (videoState.value.active && !videoState.value.replay) controlVideo(START_REPLAY)
            return finish()
        }
        runCatching {
            projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }.onFailure {
            ReplaySettings.failedRequest = intent.getStringExtra(AUTO_GAME)
            Toast.makeText(this, "无法请求录屏授权", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private val audio = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] != true) Toast.makeText(this, "未授权内录，仅录制画面", Toast.LENGTH_SHORT).show()
        consent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = intent.getStringExtra(AUTO_GAME)
        if (target != null && savedInstanceState == null &&
            (!validTarget(target) || target != ReplaySettings.pending ||
                getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)) return finish()
        if (savedInstanceState == null && ReplaySettings.requesting) return finish()
        ownsRequest = true
        ReplaySettings.requesting = true
        ReplaySettings.pending = null
        getSystemService(android.app.NotificationManager::class.java).cancel(REQUEST_ID)
        if (needsUsageAccess()) {
            Toast.makeText(this, "请允许使用情况访问以识别前台游戏，再开启回放", Toast.LENGTH_LONG).show()
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS,
                android.net.Uri.parse("package:$packageName"))) }
            finish()
        } else if (videoState.value.active) {
            if (!videoState.value.replay) controlVideo(START_REPLAY)
            finish()
        } else if (videoState.value.phase != Phase.Idle) finish()
        else if (savedInstanceState == null) runCatching {
            audio.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        }.onFailure {
            ReplaySettings.failedRequest = target
            finish()
        }
    }
}

// Separate translucent task keeps the game underneath and hosts the system consent flow.
class ScreenDialog : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = PulsePreferences(this).state.value
        setContent {
            val dark = when (prefs.theme) {
                ThemeChoice.System -> isSystemInDarkTheme()
                ThemeChoice.Dark -> true
                ThemeChoice.Light -> false
            }
            val optical = prefs.glass && canUseOptics(LocalView.current.isHardwareAccelerated)
            PulseTheme(dark, optical, windowContent = true, glassDiffusion = prefs.glassDiffusion,
                reduceGlassOnScroll = prefs.reduceGlassOnScroll) {
                val source = rememberLayerBackdrop()
                val entry = remember { Animatable(0f) }
                LaunchedEffect(Unit) { entry.animateTo(1f, motion()) }
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.widthIn(max = if (LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) 740.dp else 410.dp).fillMaxWidth().graphicsLayer {
                        alpha = entry.value
                        scaleX = .94f + .06f * entry.value
                        scaleY = scaleX
                    }.clip(LargeShape)) {
                        if (optical) PulseScene(Modifier.matchParentSize().layerBackdrop(source, reuseContent = true)
                            .trackBackdropPosition(source), false, false, false, null)
                        CompositionLocalProvider(LocalGlassBackdrop provides source, LocalBlurBackdrop provides source) {
                            ScrollGlassWindow { scroll ->
                                GlassSurface(Modifier.fillMaxWidth(), shape = LargeShape, sampleBackdrop = optical) {
                                    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
                                        LabelRow {
                                            Txt("屏幕录制", Type.Section)
                                            Action("关闭") { finish() }
                                        }
                                        ScreenPage { finish() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
