package com.moqiu.monex.pulse.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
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
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val video = remember { VideoView(this) }
        fun toggle() {
            playing = !playing
            if (playing) video.start() else video.pause()
        }
        fun exitFull() {
            fullscreen = false
            controls = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        BackHandler(fullscreen && !confirm) { exitFull() }
        LaunchedEffect(fullscreen) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (fullscreen) hide(WindowInsets.Type.systemBars()) else show(WindowInsets.Type.systemBars())
            }
        }
        LaunchedEffect(fullscreen, playing, controls) {
            if (fullscreen && playing && controls) {
                delay(2800)
                controls = false
            }
        }
        LaunchedEffect(playing, duration, controls) {
            if (playing && duration > 0 && controls) while (isActive) {
                position = video.currentPosition.coerceIn(0, duration)
                delay(250)
            }
        }
        DisposableEffect(video) {
            video.setOnPreparedListener {
                duration = it.duration.coerceAtLeast(0)
                if (position > 0) video.seekTo(position)
                if (playing) video.start()
            }
            video.setOnCompletionListener {
                playing = false
                position = 0
                video.seekTo(0)
                controls = true
            }
            video.setOnErrorListener { _, _, _ ->
                message("回放已删除或无法播放")
                finish()
                true
            }
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> video.setVideoURI(uri)
                    Lifecycle.Event.ON_PAUSE -> {
                        position = video.currentPosition.coerceAtLeast(0)
                        video.pause()
                        playing = false
                        controls = true
                    }
                    Lifecycle.Event.ON_STOP -> video.stopPlayback()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                video.stopPlayback()
            }
        }

        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(factory = { video }, modifier = Modifier.wrapContentSize())
            Box(Modifier.matchParentSize().clickable { if (fullscreen) controls = !controls else toggle() })
            if (controls) Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ToolbarButton(Glyph.Back, "返回") { if (fullscreen) exitFull() else finish() }
                    Spacer(Modifier.weight(1f))
                    ToolbarButton(Glyph.Export, "分享") { share(uri) }
                    ToolbarButton(Glyph.Trash, "删除") {
                        if (playing) toggle()
                        confirm = true
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(Modifier.widthIn(max = 680.dp).fillMaxWidth().surfaceMaterial(LargeShape)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToolbarButton(if (playing) Glyph.Pause else Glyph.Play, if (playing) "暂停" else "播放") { toggle() }
                    Column(Modifier.weight(1f)) {
                        GlasmioSlider(value = position.coerceIn(0, duration).toFloat(), valueRange = 0f..maxOf(1, duration).toFloat(),
                            enabled = duration > 0, modifier = Modifier.fillMaxWidth().height(36.dp),
                            onValueChange = { position = it.toInt(); video.seekTo(position) })
                        Txt("${elapsedLabel(position / 1000L)} / ${elapsedLabel(duration / 1000L)}", Type.Detail)
                    }
                    ToolbarButton(Glyph.Screen, "旋转屏幕") {
                        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        fullscreen = true
                    }
                    ToolbarButton(Glyph.Expand, "全屏") { if (fullscreen) exitFull() else fullscreen = true }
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
