package com.moqiu.monex.pulse.tiles

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.moqiu.monex.pulse.MainActivity
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.recording.*
import com.moqiu.monex.pulse.display.DisplaySession
import com.moqiu.monex.pulse.monitor.CaptureRecorder
import com.moqiu.monex.pulse.monitor.HudProfile
import com.moqiu.monex.pulse.monitor.MonitorRuntime
import com.moqiu.monex.pulse.monitor.OverlayPreferences
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.permissions.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class RecordTileService : PulseTileService() {
    override val showsWindows = false
}

class OverlayTileService : PulseTileService() {
    override val showsWindows = true
}

abstract class PulseTileService : TileService() {
    protected abstract val showsWindows: Boolean
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            val session = DisplaySession.get(this@PulseTileService)
            val runtime = combine(MonitorRuntime.state, CaptureRecorder.state, MonitorRuntime.windows) { _, _, _ -> Unit }
            combine(runtime, session.preferences.state, session.permissions.state, session.controls.state) { _, _, _, _ ->
                presentation()
            }.distinctUntilChanged().collect(::publish)
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun(::toggle)
    }

    private fun toggle() {
        val monitor = MonitorRuntime.state.value
        if (!showsWindows && monitor.running && CaptureRecorder.state.value.active) {
            MonitorRuntime.stopRecording(this)
            return
        }
        if (showsWindows && MonitorRuntime.windows.value.mounted.isNotEmpty()) {
            MonitorRuntime.hideWindowsFromTile(true)
            return
        }

        val session = DisplaySession.get(this)
        val access = ProfessionalAccess.read(this)
        if (session.preferences.state.value.mode.admitsMonitor().not() || !access.systemReady || !access.confirmed) {
            guide(
                access.missing().takeIf { it.isNotEmpty() }?.joinToString("、", prefix = "请先完成：")
                    ?: "请先完成 Root 或 ADB 专业模式配置",
            )
            return
        }
        if (monitor.initializing) return
        if (showsWindows) {
            if (session.controls.state.value.busy) {
                explain("显示参数正在确认")
                return
            }
            if (OverlayPreferences.get(this).state.value.values.none(HudProfile::visible)) {
                guide("请先在悬浮监视窗中启用至少一个预设")
                return
            }
            MonitorRuntime.hideWindowsFromTile(false)
        }
        // Cold starts use MonitorService's verified Root admission. Shade/OS startup
        // restrictions are handled by offering the normal foreground controls.
        if (!MonitorRuntime.requestStart(this, record = !showsWindows, fromGame = true)) {
            guide(MonitorRuntime.state.value.message ?: "请在监测页重试")
        }
    }

    private fun presentation(): TilePresentation {
        val monitor = MonitorRuntime.state.value
        val session = DisplaySession.get(this)
        val checked = ProfessionalAccess.read(this)
        val configured = session.preferences.state.value.mode.admitsMonitor() && checked.systemReady && checked.confirmed
        val capture = CaptureRecorder.state.value
        return tilePresentation(
            running = monitor.running,
            active = if (showsWindows) MonitorRuntime.windows.value.mounted.isNotEmpty() else capture.active,
            starting = monitor.initializing,
            configured = configured,
            safetyBusy = showsWindows && session.controls.state.value.busy,
            failure = if (showsWindows) monitor.message else capture.message ?: monitor.message,
        )
    }

    private fun publish(presentation: TilePresentation) {
        val tile = qsTile ?: return
        val nextState = if (presentation.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val label = getString(if (showsWindows) R.string.tile_windows else R.string.tile_record)
        val description = "$label，${presentation.subtitle}"
        if (tile.state == nextState && tile.label == label && tile.subtitle == presentation.subtitle) return
        tile.state = nextState
        tile.label = label
        tile.subtitle = presentation.subtitle
        tile.contentDescription = description
        tile.stateDescription = presentation.subtitle
        tile.updateTile()
    }

    private fun explain(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun guide(message: String) {
        explain(message)
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else openOnAndroid13(intent)
        }
    }

    // The PendingIntent overload was introduced in Android 14.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openOnAndroid13(intent: Intent) = startActivityAndCollapse(intent)
}

internal data class TilePresentation(val active: Boolean, val subtitle: String)

internal fun tilePresentation(
    running: Boolean, active: Boolean, starting: Boolean, configured: Boolean, safetyBusy: Boolean, failure: String?,
): TilePresentation {
    if (running && active) return TilePresentation(true, "已开启")
    return TilePresentation(false, when {
        safetyBusy -> "等待显示确认"
        starting -> "正在验证权限"
        !configured -> "需配置专业模式"
        !failure.isNullOrBlank() -> failure
        else -> "已关闭"
    })
}


internal data class VideoTile(val label: String, val subtitle: String, val active: Boolean)

internal fun replayTile(enabled: Boolean, buffering: Boolean, us: Long, limit: Long, savedMs: Long?): VideoTile {
    if (savedMs != null) return VideoTile("已保存 ✓", com.moqiu.monex.pulse.monitor.elapsedLabel(
        ((savedMs + 500) / 1000).coerceAtLeast(1)), true)
    if (!enabled) return VideoTile("高能回放", "已关闭", false)
    if (!buffering && us == 0L) return VideoTile("高能回放", "等待游戏", true)
    // A rolling clip starts on a key frame and omits the unconfirmed tail.
    val duration = if (limit >= 60) "${limit / 60}分钟" else "${limit}秒"
    val detail = if (us >= limit * 1_000_000) "最近$duration" else "已缓冲${us / 1_000_000}秒"
    return VideoTile("保存回放", detail, true)
}

internal enum class TileAction { Ignore, OpenControls, Ask, Attach, Save }

internal fun tileAction(replay: Boolean, state: VideoState, usageRequired: Boolean): TileAction = when {
    state.phase == Phase.Starting || state.phase == Phase.Saving -> TileAction.Ignore
    !replay -> TileAction.OpenControls
    state.replay -> TileAction.Save
    state.active && !usageRequired -> TileAction.Attach
    else -> TileAction.Ask
}

class ScreenTileService : VideoTileService()
class ReplayTileService : VideoTileService()

abstract class VideoTileService : TileService() {
    private val replay get() = this is ReplayTileService
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main.immediate).launch {
            while (true) {
                val state = videoState.value
                val output = currentReplay
                val saved = savedClip?.takeIf { android.os.SystemClock.elapsedRealtime() - it.at < 2500 }
                val next = if (replay) replayTile(state.replay, output?.buffering == true,
                    kotlinx.coroutines.withContext(Dispatchers.Default) { output?.bufferedUs() ?: 0L }, output?.seconds ?: 60, saved?.durationMs)
                else VideoTile("录屏", state.noticeText.ifEmpty { "已关闭" }, state.active)
                val tile = qsTile ?: break
                val status = if (next.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                if (tile.label != next.label || tile.subtitle != next.subtitle || tile.state != status) {
                    tile.label = next.label
                    tile.subtitle = next.subtitle
                    tile.state = status
                    tile.stateDescription = next.subtitle
                    tile.contentDescription = "${next.label}，${next.subtitle}"
                    tile.updateTile()
                }
                kotlinx.coroutines.delay(750)
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        unlockAndRun {
            runCatching {
                val state = videoState.value
                when (tileAction(replay, state, replay && state.active && !state.replay && needsUsageAccess())) {
                    TileAction.Save -> controlVideo(SAVE_REPLAY)
                    TileAction.Attach -> controlVideo(START_REPLAY)
                    TileAction.Ignore -> Unit
                    TileAction.OpenControls, TileAction.Ask -> openHost()
                }
            }.onFailure { Toast.makeText(this, "系统限制快捷操作，请在录制页重试", Toast.LENGTH_SHORT).show() }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openHost() {
        val host = if (replay) com.moqiu.monex.pulse.ui.ReplayConsent::class.java
            else com.moqiu.monex.pulse.ui.ScreenDialog::class.java
        val intent = Intent(this, host).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(
            this, 225, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        else startActivityAndCollapse(intent)
    }
}
