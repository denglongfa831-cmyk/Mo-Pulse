package com.moqiu.monex.pulse.tiles

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.moqiu.monex.pulse.MainActivity
import com.moqiu.monex.pulse.QuickControlActivity
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.display.DisplaySession
import com.moqiu.monex.pulse.monitor.CaptureRecorder
import com.moqiu.monex.pulse.monitor.HudProfile
import com.moqiu.monex.pulse.monitor.MonitorRuntime
import com.moqiu.monex.pulse.monitor.OverlayPreferences
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.permissions.WorkMode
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
        if (session.preferences.state.value.mode != WorkMode.Root || !access.systemReady || !access.confirmed) {
            guide(
                access.missing().takeIf { it.isNotEmpty() }?.joinToString("、", prefix = "请先完成：")
                    ?: "请先完成 Root 专业模式配置",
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
            guide(MonitorRuntime.state.value.message ?: "请在快捷控制中重试", quick = true)
        }
    }

    private fun presentation(): TilePresentation {
        val monitor = MonitorRuntime.state.value
        val session = DisplaySession.get(this)
        val checked = ProfessionalAccess.read(this)
        val configured = session.preferences.state.value.mode == WorkMode.Root && checked.systemReady && checked.confirmed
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

    private fun guide(message: String, quick: Boolean = false) {
        explain(message)
        val intent = if (quick) QuickControlActivity.intent(this) else Intent(this, MainActivity::class.java)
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
        starting -> "正在验证 Root"
        !configured -> "需配置专业模式"
        !failure.isNullOrBlank() -> failure
        else -> "已关闭"
    })
}

