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
internal fun ScreenPage(close: (() -> Unit)? = null) {
    val context = LocalContext.current
    val state by videoState.collectAsState()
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
    if (state.phase == Phase.Idle) {
        if (editing) {
            Panel {
                Txt("自定义时长", Type.Section)
                DurationEditor(options.seconds.takeIf { it > 0 }, { editing = false }) {
                    options.copy(seconds = it).save(context)
                    editing = false
                }
            }
            return
        }
        Panel {
            if (close == null) Txt("普通录屏", Type.Section)
            Txt("分辨率", Type.Label)
            DisplaySegmentedTrack(listOf("原画", "2K", "1080P", "720P"), options.resolution - 1, true) {
                options.copy(resolution = it + 1).save(context)
            }
            DisplayDivider()
            Txt("目标帧率", Type.Label)
            DisplaySegmentedTrack(listOf("30", "60", "90", "120", "DYN"), ScreenOptions.rates.indexOf(options.fps), true) {
                options.copy(fps = ScreenOptions.rates[it]).save(context)
            }
            DisplayDivider()
            val limits = listOf(0L, 60L, 300L)
            val selected = limits.indexOf(options.seconds).let { if (it < 0) 3 else it }
            Txt(if (selected == 3) "时长 · ${elapsedLabel(options.seconds)}" else "时长", Type.Label)
            DisplaySegmentedTrack(listOf("不限时", "1分钟", "5分钟", "自定义"), selected, true) {
                if (it == 3) editing = true else options.copy(seconds = limits[it]).save(context)
            }
        }
        Action("开始录制", Modifier.fillMaxWidth(), prominent = true) {
            permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        }
    } else {
        Panel {
            LabelRow {
                Txt(when (state.phase) {
                    Phase.Replay -> "高能回放"
                    Phase.Starting -> "正在准备"
                    Phase.Paused -> "已暂停"
                    Phase.Saving -> "正在保存"
                    else -> "录制中"
                }, Type.Section)
                Txt(state.subtitle, Type.Section)
            }
            if (state.phase == Phase.Replay) {
                Action("开始普通录屏", Modifier.fillMaxWidth(), prominent = true) {
                    context.controlVideo(START_VIDEO)
                    close?.invoke()
                }
            }
            if (state.replay) {
                Action("关闭高能回放", Modifier.fillMaxWidth()) {
                    context.controlVideo(STOP_REPLAY)
                    close?.invoke()
                }
            }
            if (state.active && !state.replay) {
                Action("开启高能回放", Modifier.fillMaxWidth()) {
                    context.startActivity(Intent(context, ReplayConsent::class.java))
                    close?.invoke()
                }
            }
            if (state.active && state.replay) {
                Action("取消录制", Modifier.fillMaxWidth()) {
                    context.controlVideo(CANCEL_VIDEO)
                    close?.invoke()
                }
            }
            if (state.active) {
                Action(state.action, Modifier.fillMaxWidth()) {
                    context.controlVideo(if (state.phase == Phase.Paused) RESUME_VIDEO else PAUSE_VIDEO)
                }
                Action("停止录制并保存", Modifier.fillMaxWidth(), prominent = true) {
                    context.controlVideo(SAVE_VIDEO)
                    close?.invoke()
                }
            }
        }
    }
    if (close == null) {
        ReplaySettings()
        if (state.phase == Phase.Idle) {
            Action("开启高能回放", Modifier.fillMaxWidth()) {
                context.startActivity(Intent(context, ReplayConsent::class.java))
            }
        }
    }
}

@Composable
private fun ReplaySettings() {
    val context = LocalContext.current
    var options by remember { mutableStateOf(ScreenOptions.read(context, replay = true)) }
    fun update(value: ScreenOptions) {
        options = value
        value.save(context, replay = true)
    }
    Panel {
        Txt("高能回放", Type.Section)
        Txt("分辨率", Type.Label)
        DisplaySegmentedTrack(listOf("原画", "2K", "1080P", "720P"), options.resolution - 1, true) {
            update(options.copy(resolution = it + 1))
        }
        DisplayDivider()
        Txt("目标帧率", Type.Label)
        DisplaySegmentedTrack(listOf("30", "60", "90", "120", "DYN"), ScreenOptions.rates.indexOf(options.fps), true) {
            update(options.copy(fps = ScreenOptions.rates[it]))
        }
        DisplayDivider()
        Txt("回录时长", Type.Label)
        DisplaySegmentedTrack(listOf("15秒", "30秒", "1分钟", "2分钟"), ScreenOptions.windows.indexOf(options.seconds), true) {
            update(options.copy(seconds = ScreenOptions.windows[it]))
        }
    }
}

// Notification-only consent host. Never compose the normal recording editor.
class ReplayConsent : ComponentActivity() {
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val grant = result.data
        if (result.resultCode == Activity.RESULT_OK && grant != null && videoState.value.phase == Phase.Idle) {
            runCatching {
                startForegroundService(Intent(this, ScreenService::class.java)
                    .setAction(START_REPLAY).putExtra("projection", grant))
            }.onFailure { Toast.makeText(this, "系统拒绝启动回放", Toast.LENGTH_SHORT).show() }
        }
        finish()
    }

    private fun consent() {
        runCatching {
            projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }.onFailure {
            Toast.makeText(this, "无法请求录屏授权", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private val audio = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, "未授权内录，仅录制画面", Toast.LENGTH_SHORT).show()
        consent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (needsUsageAccess()) {
            Toast.makeText(this, "请允许使用情况访问以识别前台游戏，再开启回放", Toast.LENGTH_LONG).show()
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS,
                android.net.Uri.parse("package:$packageName"))) }
            finish()
        } else if (videoState.value.active) {
            if (!videoState.value.replay) controlVideo(START_REPLAY)
            finish()
        } else if (videoState.value.phase != Phase.Idle) finish()
        else if (savedInstanceState == null) audio.launch(Manifest.permission.RECORD_AUDIO)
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
