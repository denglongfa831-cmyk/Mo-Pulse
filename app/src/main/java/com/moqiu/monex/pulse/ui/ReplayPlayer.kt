package com.moqiu.monex.pulse.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import com.moqiu.monex.pulse.monitor.elapsedLabel
import com.moqiu.monex.pulse.preferences.PulsePreferences
import com.moqiu.monex.pulse.recording.*
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlinx.coroutines.*

class ReplayPlayer : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        enableEdgeToEdge()
        val prefs = PulsePreferences(this).state.value
        setContent {
            PulseTheme(dark = true, optical = prefs.glass && canUseOptics(window.decorView.isHardwareAccelerated),
                windowContent = true, glassDiffusion = prefs.glassDiffusion) {
                PageBackdrop(active = true, settled = true) { Player(uri) }
            }
        }
    }

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun share(uri: Uri) {
        val share = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(share, "分享回放")) }.onFailure { message("无法分享回放") }
    }

    private fun delete(uri: Uri) {
        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) { runCatching { contentResolver.delete(uri, null, null) == 1 }.getOrDefault(false) }
            if (removed) finish() else message("无法删除回放")
        }
    }

    @Composable
    private fun Player(uri: Uri) {
        var fullscreen by remember { mutableStateOf(false) }
        var controls by remember { mutableStateOf(true) }
        var confirm by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf(true) }
        var duration by remember { mutableIntStateOf(0) }
        var position by remember { mutableIntStateOf(0) }
        var range by remember { mutableStateOf<ClipRange?>(null) }
        var saving by remember { mutableStateOf<Job?>(null) }
        var progress by remember { mutableIntStateOf(0) }
        var media by remember { mutableStateOf<MediaPlayer?>(null) }
        var seeking by remember { mutableStateOf(false) }
        var visible by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val video = remember { VideoView(this) }
        fun pause() {
            video.pause()
            playing = false
        }
        fun seek(ms: Int) {
            position = ms.coerceIn(0, duration)
            media?.let {
                seeking = true
                it.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
            }
        }
        fun toggle() {
            if (playing) pause() else {
                range?.let { if (position !in it.start until it.end) seek(it.start) }
                playing = true
                video.start()
            }
        }
        fun cancelEdit() {
            if (saving != null) saving?.cancel() else {
                pause()
                range = null
            }
        }
        fun export(send: Boolean) {
            val selected = range ?: return
            if (saving != null) return
            pause()
            media = null
            video.stopPlayback()
            progress = 0
            saving = scope.launch {
                try {
                    val result = applicationContext.trimReplay(uri, selected) { progress = it }
                    range = null
                    message("已另存至相册")
                    if (send && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) share(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("MoPulse", "Trim failed", e)
                    message(when {
                        e is SecurityException -> "相册访问权限已失效"
                        e.message == "Low storage" -> "存储空间不足"
                        else -> "裁剪失败，请检查空间或调整起点，原视频已保留"
                    })
                } finally {
                    saving = null
                }
            }
        }
        fun exitFull() {
            fullscreen = false
            controls = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        BackHandler((fullscreen || range != null) && !confirm) {
            if (range != null) cancelEdit() else exitFull()
        }
        LaunchedEffect(fullscreen) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreen) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
            }
        }
        LaunchedEffect(fullscreen, playing, controls, range == null) {
            if (fullscreen && playing && controls && range == null) {
                delay(2800)
                controls = false
            }
        }
        LaunchedEffect(playing, duration, controls, range, seeking) {
            if (playing && duration > 0 && controls && !seeking) while (isActive) {
                position = video.currentPosition.coerceIn(0, duration)
                val clip = range
                if (clip != null && position >= clip.end) {
                    pause()
                    seek(clip.start)
                    break
                }
                delay(if (clip == null) 200 else (clip.end - position).coerceIn(15, 80).toLong())
            }
        }
        DisposableEffect(video, saving != null) {
            val exporting = saving != null
            video.setOnPreparedListener { player ->
                media = player
                duration = player.duration.coerceAtLeast(0)
                player.setOnSeekCompleteListener { seeking = false }
                if (position > 0) seek(position)
                if (playing) video.start()
            }
            video.setOnCompletionListener {
                playing = false
                seek(range?.start ?: 0)
                controls = true
            }
            video.setOnErrorListener { _, _, _ ->
                message("回放已删除或无法播放")
                finish()
                true
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        visible = true
                        if (!exporting) video.setVideoURI(uri)
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        if (!seeking && media != null) position = video.currentPosition.coerceAtLeast(0)
                        video.pause()
                        playing = false
                        controls = true
                    }
                    Lifecycle.Event.ON_STOP -> {
                        visible = false
                        media = null
                        seeking = false
                        video.stopPlayback()
                    }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                media = null
                seeking = false
                video.stopPlayback()
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val clip = range
            val split = clip != null && landscape && maxWidth >= 640.dp
            val canvas = when {
                split -> Modifier.align(Alignment.CenterStart).fillMaxWidth(.5f).fillMaxHeight().safeDrawingPadding()
                clip != null -> Modifier.align(Alignment.TopCenter).fillMaxWidth().fillMaxHeight(.68f)
                    .safeDrawingPadding().padding(top = 56.dp)
                else -> Modifier.fillMaxSize()
            }
            Box(canvas, contentAlignment = Alignment.Center) {
                AndroidView(factory = { video }, modifier = Modifier.wrapContentSize())
            }
            Box(Modifier.matchParentSize().clickable(enabled = saving == null) {
                if (fullscreen && range == null) controls = !controls else toggle()
            })
            if (controls) Column(
                Modifier.align(Alignment.CenterEnd).fillMaxWidth(if (split) .5f else 1f).fillMaxHeight()
                    .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.widthIn(max = 820.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (clip != null) {
                        ReportTextButton("取消") { cancelEdit() }
                        Spacer(Modifier.weight(1f))
                        if (saving == null) {
                            ToolbarButton(Glyph.Export, "另存并分享") { export(true) }
                            ReportTextButton("另存为", emphasized = true) { export(false) }
                        }
                    } else {
                        ToolbarButton(Glyph.Back, "返回") { if (fullscreen) exitFull() else finish() }
                        Spacer(Modifier.weight(1f))
                        ReportTextButton("裁剪", enabled = duration > 0) {
                            pause()
                            range = ClipRange(duration)
                        }
                        ToolbarButton(Glyph.Export, "分享") { share(uri) }
                        ToolbarButton(Glyph.Trash, "删除") {
                            pause()
                            confirm = true
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (saving != null) {
                    Panel(Modifier.widthIn(max = 420.dp)) {
                        SectionTitle("正在另存", "$progress%")
                        Meter(progress / 100f)
                    }
                } else if (clip != null && visible) {
                    TrimControls(uri, clip, position, playing, ::toggle,
                        seek = { pause(); seek(it) }, update = { range = it })
                } else if (clip == null) {
                    Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().surfaceMaterial(LargeShape)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToolbarButton(if (playing) Glyph.Pause else Glyph.Play, if (playing) "暂停" else "播放") { toggle() }
                        Column(Modifier.weight(1f)) {
                            GlasmioSlider(value = position.coerceIn(0, duration).toFloat(),
                                valueRange = 0f..maxOf(1, duration).toFloat(),
                                enabled = duration > 0, modifier = Modifier.fillMaxWidth().height(36.dp),
                                onValueChange = { seek(it.toInt()) })
                            Txt("${elapsedLabel(position / 1000L)} / ${elapsedLabel(duration / 1000L)}", Type.Detail)
                        }
                        ToolbarButton(Glyph.Screen, "旋转屏幕") {
                            requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            fullscreen = true
                        }
                        ToolbarButton(Glyph.Expand, if (fullscreen) "退出全屏" else "全屏") {
                            if (fullscreen) exitFull() else fullscreen = true
                        }
                    }
                }
            }
        }
        if (confirm) DisplayModal("删除这条回放？", sheet = true, onDismiss = { confirm = false }) {
            Caption("视频也将从相册删除")
            Row(Modifier.fillMaxWidth()) {
                ReportTextButton("取消", Modifier.weight(1f)) { confirm = false }
                ReportTextButton("删除", Modifier.weight(1f), dangerous = true) {
                    confirm = false
                    delete(uri)
                }
            }
        }
    }
}
