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
    val editReplay = if (close == null) replay else state.active
    if (close == null && !editing && (editReplay || !state.active)) {
        androidx.compose.animation.Crossfade(targetState = editReplay, animationSpec = motion(), label = "录制预设") { standby ->
            RecordingSettings(standby, options, { options.copy(seconds = it).save(context) }, { editing = true })
        }
        if (editReplay) GameAutomation(games)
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
    if (close != null) RecordingSettings(editReplay, options, { options.copy(seconds = it).save(context) }, { editing = true })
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
    if (editReplay && close == null) RecentReplays(history)
}

@Composable
private fun RecordingSettings(replay: Boolean, movie: ScreenOptions, limit: (Long) -> Unit, edit: () -> Unit) {
    val context = LocalContext.current
    var standby by remember { mutableStateOf(ScreenOptions.read(context, replay = true)) }
    val options = if (replay) standby else movie
    fun update(value: ScreenOptions) {
        if (replay) standby = value
        value.save(context, replay)
    }
    Panel {
        Txt("分辨率", Type.Label)
        DisplaySegmentedTrack(listOf("原画", "2K", "1080P", "720P"), options.resolution - 1, true) {
            update(options.copy(resolution = it + 1))
        }
        Txt("目标帧率", Type.Label)
        DisplaySegmentedTrack(listOf("30", "60", "90", "120", "动态"), ScreenOptions.rates.indexOf(options.fps), true) {
            update(options.copy(fps = ScreenOptions.rates[it]))
        }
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
}

// A single translucent host for tile, notification, automatic and in-app consent.
class ReplayConsent : ComponentActivity() {
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val grant = result.data
        val target = intent.getStringExtra(AUTO_GAME)
        if (target != null && !validTarget(target)) return@registerForActivityResult finish()
        if (videoState.value.active && !videoState.value.replay) {
            startService(Intent(this, ScreenService::class.java).setAction(START_REPLAY).putExtra(AUTO_GAME, target).apply {
                if (target == null) removeExtra(AUTO_GAME)
            })
        } else if (result.resultCode == Activity.RESULT_OK && grant != null && videoState.value.phase == Phase.Idle) {
            runCatching {
                startForegroundService(Intent(this, ScreenService::class.java)
                    .setAction(START_REPLAY).putExtra("projection", grant).apply {
                        if (target != null) putExtra(AUTO_GAME, target)
                    })
            }.onFailure { Toast.makeText(this, "系统拒绝启动回放", Toast.LENGTH_SHORT).show() }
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
        else if (savedInstanceState == null) audio.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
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
                    Box(Modifier.widthIn(max = 410.dp).fillMaxWidth().graphicsLayer {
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
