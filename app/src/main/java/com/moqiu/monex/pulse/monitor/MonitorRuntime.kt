package com.moqiu.monex.pulse.monitor

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.moqiu.monex.pulse.domain.PerformanceMonitor
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RecentEnergy(val at: Long, val name: String, val efficiency: Efficiency, val hours: Double?)

internal data class MonitorState(
    val id: String? = null,
    val startedAt: Long = 0,
    val seconds: Long = 0,
    val initializing: Boolean = false,
    val frames: FramePulse = FramePulse(),
    val power: PowerReading = PowerReading(),
    val message: String? = null,
    val hardware: Hardware? = null,
    val efficiency: Efficiency? = null,
    val hours: Double? = null,
    val recentEnergy: RecentEnergy? = null,
    val peakPss: Double? = null,
    val refreshHz: Float? = null,
) { val running get() = id != null }

internal data class MonitorSample(
    val sessionId: String,
    val elapsedNs: Long,
    val target: ForegroundApp?,
    val targetName: String?,
    val layer: String?,
    val frameSource: String?,
    val fps: Double?,
    val frameIntervalsMs: List<Float>,
    val stutters: List<StutterEvent>,
    val frameGap: Boolean,
    val frameStatus: String,
    val watts: Double?,
    val direction: PowerDirection,
    val temperatureC: Double?,
    val powerSource: String?,
    val powerStatus: String,
    val frameAttempt: Boolean = true,
    val powerAttempt: Boolean = true,
    val frameWindowStartNs: Long? = null,
    val countedWindowNs: Long? = null,
    val frameTimestampsNs: List<Long> = emptyList(),
    val frameElapsedOffsetNs: Long? = null,
    val currentMa: Double? = null,
    val voltageV: Double? = null,
    val averagedPowerSeconds: Int? = null,
    val currentAtNs: Long? = null,
    val voltageAtNs: Long? = null,
    val temperatureAtNs: Long? = null,
    val powerAtNs: Long? = null,
    val hardware: Hardware? = null,
    val perWatt: Double? = null,
    val powerStartNs: Long? = null,
)

internal data class HudStatus(val allowed: Boolean = false, val mounted: Set<HudPreset> = emptySet(), val suppressed: Boolean = false)

internal object MonitorRuntime : PerformanceMonitor {
    private val mutable = MutableStateFlow(MonitorState())
    val state = mutable.asStateFlow()
    private val hud = MutableStateFlow(HudStatus())
    val windows = hud.asStateFlow()
    fun hudStatus(value: HudStatus) { hud.value = value }
    fun refreshOverlayPermission(context: Context) {
        val allowed = Settings.canDrawOverlays(context)
        hud.value = hud.value.copy(allowed = allowed)
    }
    private val mutedOverlay = MutableStateFlow(false)
    val overlaySuppressed = mutedOverlay.asStateFlow()
    fun suppressOverlay(suppress: Boolean) { mutedOverlay.value = suppress }
    private val hiddenByTile = MutableStateFlow(false)
    val tileWindowsHidden = hiddenByTile.asStateFlow()
    fun hideWindowsFromTile(hidden: Boolean) { hiddenByTile.value = hidden }
    private val cached = ArrayDeque<MonitorSample>()
    private val mutableChart = MutableStateFlow<List<MonitorSample>>(emptyList())
    val chart = mutableChart.asStateFlow()
    private val stream = MutableSharedFlow<MonitorSample>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val samples = stream.asSharedFlow()

    fun set(state: MonitorState) { mutable.value = state }
    fun resetHistory() { cached.clear(); mutableChart.value = emptyList() }
    fun add(sample: MonitorSample) {
        val cutoff = maxOf(sample.elapsedNs, cached.lastOrNull()?.elapsedNs ?: 0L) - 120_000_000_000L
        while (cached.isNotEmpty() && (cached.first().elapsedNs < cutoff || cached.size >= 360)) cached.removeFirst()
        // Independent readers may deliver one older sample. Preserve stable ties.
        var index = cached.size
        while (index > 0 && cached[index - 1].elapsedNs > sample.elapsedNs) index--
        cached.add(index, sample)
        mutableChart.value = cached.toList()
        stream.tryEmit(sample)
    }

    fun openQuick(context: Context) {
        if (!requestStart(context, quick = true)) {
            android.widget.Toast.makeText(context, state.value.message ?: "请检查监测权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun requestStart(
        context: Context, record: Boolean = false, fromGame: Boolean = false,
        quick: Boolean = false, smartOnly: Boolean = false,
    ): Boolean {
        if (PulsePreferences(context).state.value.mode.admitsMonitor().not()) return false
        val required = ProfessionalAccess.read(context)
        if (!required.systemReady || !required.confirmed) {
            mutable.value = state.value.copy(message = "请完成专业模式配置")
            return false
        }
        // Re-deliver START when enabling automation on a live service so Android
        // receives the updated sticky policy. The service reuses its existing session.
        if (state.value.running && !quick && !smartOnly) {
            if (record) action(context, if (fromGame) MonitorService.RECORD_GAME else MonitorService.RECORD_START)
            return true
        }
        if (state.value.initializing && !record && !quick && !smartOnly) return true
        return runCatching {
            context.startForegroundService(Intent(context, MonitorService::class.java)
                .setAction(MonitorService.START).putExtra("smartOnly", smartOnly).putExtra("quick", quick).putExtra("record", record).putExtra("fromGame", fromGame))
        }.onFailure {
            MonitorDiagnostics.event("service/request", "${it.javaClass.simpleName} ${it.message.orEmpty()}")
            mutable.value = state.value.copy(message = "系统限制了前台服务启动，请在应用打开时重试")
        }.isSuccess
    }

    fun requestStop(context: Context) {
        OverlayPreferences.get(context).resumeWanted = false
        if (state.value.running || state.value.initializing) action(context, MonitorService.STOP)
        else context.stopService(Intent(context, MonitorService::class.java))
    }

    fun stopRecording(context: Context) = action(context, MonitorService.RECORD_STOP)

    private fun action(context: Context, action: String) {
        runCatching {
            context.startService(Intent(context, MonitorService::class.java).setAction(action))
        }.onFailure { mutable.value = state.value.copy(message = "系统无法执行监测操作") }
    }

    fun restoreWindows(context: Context) {
        val prefs = OverlayPreferences.get(context)
        if (!prefs.resumeWanted || state.value.running || state.value.initializing) return
        val windows = Settings.canDrawOverlays(context) && prefs.state.value.values.any(HudProfile::visible)
        if (windows || SmartPreferences.get(context).effective.value.watching) requestStart(context, smartOnly = !windows)
    }
}

internal fun elapsedLabel(seconds: Long): String {
    val mins = seconds / 60
    val rest = (seconds % 60).toString().padStart(2, '0')
    return (if (mins < 60) mins.toString().padStart(2, '0')
        else "${mins / 60}:${(mins % 60).toString().padStart(2, '0')}") + ":" + rest
}

internal fun elapsedMs() = SystemClock.elapsedRealtime()
