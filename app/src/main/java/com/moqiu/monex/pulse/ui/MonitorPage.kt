package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.WorkMode

@Composable
internal fun MonitorPage(
    mode: WorkMode, verified: Boolean, onPermission: () -> Unit,
    onWindows: () -> Unit, onRecording: () -> Unit, onChart: () -> Unit,
    onDetails: () -> Unit,
    actualHz: Float?, onSmart: () -> Unit,
) {
    if (mode == WorkMode.Normal || !verified) {
        MonitoringAccessRequired(mode, onPermission)
        return
    }
    val context = LocalContext.current
    LiveMonitorSummary(actualHz)
    MonitorChart(openFull = onChart)
    DisplayCard {
        ShortcutGrid(listOf(
            Shortcut(Glyph.Info, "详细参数", onDetails),
            Shortcut(Glyph.Record, "性能记录", onRecording),
            Shortcut(Glyph.Layers, "悬浮监视窗", onWindows),
            Shortcut(Glyph.Settings, "快捷控制") { MonitorRuntime.openQuick(context) },
        ))
        val smart by remember { SmartPreferences.get(context).state }.collectAsState()
        PreferenceRow(Glyph.Bolt, "智能记录", if (smart.enabled) "已选 ${smart.packages.size} 个" else "关闭",
            onClick = onSmart)
        val settings = remember(context) { samplingPreferences(context) }
        var enabled by remember { mutableStateOf(settings.getBoolean("guard", true)) }
        val active by remember { CaptureRecorder.state.map { it.active }.distinctUntilChanged() }
            .collectAsStateWithLifecycle(CaptureRecorder.state.value.active)
        DisplayDivider(Modifier.padding(horizontal = Rhythm.inset))
        Box(Modifier.padding(horizontal = Rhythm.inset)) {
            DisplayToggleRow("防干扰采样", enabled, !active) {
                enabled = !enabled
                settings.edit().putBoolean("guard", enabled).apply()
            }
        }
    }
}

// Keep the service's high-frequency state reads out of the navigation rows.
@Composable
private fun LiveMonitorSummary(actualHz: Float?) {
    val context = LocalContext.current
    val start = rememberMonitorStart()
    val state = monitorStatus()
    val numbers = MonitorRuntime.state.pageState(numbers = true)
    val active = state.running || state.initializing
    Panel {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Txt(when { state.initializing -> "正在启动"; state.running -> "监测中"; else -> "监测已停止" }, Type.Section)
                val display = (displayedNumber(actualHz) ?: numbers.field { it.refreshHz })?.toDouble().number(2)?.trimEnd('0')?.trimEnd('.')
                val elapsed = elapsedLabel(numbers.field { it.seconds }).takeIf { state.running }
                val status = listOfNotNull(elapsed, display?.let { "屏幕 $it Hz" })
                if (status.isNotEmpty()) Caption(status.joinToString(" · "))
            }
            Action(if (active) "停止监测" else "开始监测", prominent = !active, enabled = !state.initializing) {
                if (active) MonitorRuntime.requestStop(context) else start(false)
            }
        }
        DisplayDivider()
        LiveNumbers(numbers)
        if (state.running) {
            DisplayDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MonitorMetric("平均 FPS", numbers, Modifier.weight(1f)) { it.frames.stats.avgFps }
                MonitorMetric("1% Low", numbers, Modifier.weight(1f)) { it.frames.stats.lowFps }
                MonitorMetric("电池温度", numbers, Modifier.weight(1f), " ℃") { it.power.temperatureC }
            }
        } else if (!active) Caption("开始监测后切换到目标应用，即可查看实时数据。")
    }
    state.message?.let { GlassNotice(it) }
    if (state.running) {
        numbers.field { if (it.frames.stats.liveFps == null) it.frames.reason else null }
            ?.let { Caption(it.ifBlank { "暂无有效帧率读数" }) }
        numbers.field { if (it.power.watts == null) it.power.reason else null }
            ?.let { Caption(it.ifBlank { "暂无有效功率读数" }) }
    }
}

@Composable
internal fun MonitorListDivider() = DisplayDivider(Modifier.padding(start = 57.dp, end = 15.dp))

@Composable
internal fun MonitoringAccessRequired(mode: WorkMode, onPermission: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { OverlayPreferences.get(context) }
    val profiles by prefs.state.collectAsState()
    DisplayCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            StatusLine(Glyph.Shield, "性能监测需要 Root 或 ADB", if (mode == WorkMode.Normal) "当前为普通只读模式。" else "请重新验证授权。")
            Action("权限管理", Modifier.fillMaxWidth(), prominent = true, onClick = onPermission)
            if (mode != WorkMode.Normal && profiles.values.any { it.options.locked }) {
                Action("解锁悬浮监视窗", Modifier.fillMaxWidth(), onClick = prefs::unlockAll)
            }
        }
    }
}

@Composable
internal fun LiveNumbers(state: State<MonitorState>) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.Bottom,
        maxItemsInEachRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.35f) 1 else 2) {
        Column(Modifier.weight(1.15f)) {
            Caption("实时帧率")
            FpsValue(state)
        }
        Column(Modifier.weight(1f)) {
            PowerValue(state)
        }
    }
}

@Composable
private fun FpsValue(state: State<MonitorState>) {
    InstrumentValue(state.field { it.frames.stats.liveFps }.number(1), "FPS", 42, accent = true)
}

@Composable
private fun PowerValue(state: State<MonitorState>) {
    Caption(if (state.field { it.power.direction } == PowerDirection.Charging) "充电功率" else "电池侧功耗")
    InstrumentValue(state.field { it.power.watts }.number(2), "W", 34)
}

@Composable
private fun MonitorMetric(
    label: String, numbers: State<MonitorState>, modifier: Modifier, unit: String = "",
    select: (MonitorState) -> Double?,
) {
    val value = numbers.field(select).number(1)?.plus(unit)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Caption(label)
        Txt(value ?: "—", Type.Body, color = if (value == null) palette.muted else palette.ink)
    }
}

@Composable
internal fun MonitorDetails(currentHz: Float?) {
    val numbers = MonitorRuntime.state.pageState(numbers = true)
    Panel { LiveNumbers(numbers) }
    val hz = displayedNumber(currentHz)
    Module("帧表现") {
        Reading(numbers, "最高 FPS") { it.frames.stats.maxFps.number(1) }
        DisplayDivider()
        Reading(numbers, "最低 FPS") { it.frames.stats.minFps.number(1) }
        DisplayDivider()
        Reading(numbers, "实时帧时间", " ms") { it.frames.stats.liveMs?.toDouble().number(1) }
        DisplayDivider()
        Reading(numbers, "平均帧时间", " ms") { it.frames.stats.avgMs.number(1) }
        DisplayDivider()
        Reading(numbers, "卡顿", " 次") { it.frames.stats.stutters?.toString() }
        DisplayDivider()
        Reading(numbers, "实际屏幕刷新率", " Hz") { (hz ?: it.refreshHz)?.toDouble().number(1) }
    }
    Module("电池与功率") {
        Reading(numbers, "电池状态") { it.power.direction.label }
        DisplayDivider()
        Reading(numbers, "平均电池侧功率", " W") { it.power.avgWatts.number(2) }
        DisplayDivider()
        Reading(numbers, "峰值电池侧功率", " W") { it.power.peakWatts.number(2) }
        DisplayDivider()
        Reading(numbers, "电池温度", " ℃") { it.power.temperatureC.number(1) }
        DisplayDivider()
        Reading(numbers, "电流", " mA") { it.power.currentMa.number(0) }
        DisplayDivider()
        Reading(numbers, "电压", " V") { it.power.voltageV.number(2) }
    }
}

@Composable
private fun Reading(state: State<MonitorState>, label: String, unit: String = "", value: (MonitorState) -> String?) {
    InfoRow(label, state.field(value)?.plus(unit) ?: "—")
}

@Composable
internal fun QuickCapturePanel() {
    val context = LocalContext.current
    val state by remember { CaptureRecorder.state.map { it.copy(samples = 0) }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(CaptureRecorder.state.value.copy(samples = 0))
    val service = monitorStatus()
    val start = rememberMonitorStart()
    Panel {
        InstrumentHeader(Glyph.Record, when { state.active && state.smart -> "智能记录中"; state.active -> "正在记录"; else -> "新建性能记录" }, false)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Txt(if (state.active) elapsedLabel(state.seconds) else "等待开始", if (state.active) Type.Metric else Type.Body,
                    color = if (state.active) Color(0xffc83d54) else palette.ink)
                if (state.active) Caption(state.label ?: state.target ?: "切换到要记录的应用")
                (state.message ?: service.message)?.let { Caption(it) }
            }
            ReportTextButton(if (state.active) "停止性能记录" else "开始性能记录", emphasized = !state.active, enabled = !service.initializing) {
                if (state.active) MonitorRuntime.stopRecording(context) else start(true)
            }
        }
    }
}

internal data class ServiceStatus(val running: Boolean, val initializing: Boolean, val message: String?)

@Composable
internal fun monitorStatus(): ServiceStatus {
    fun status(state: MonitorState) = ServiceStatus(state.running, state.initializing, state.message)
    val changes = remember { MonitorRuntime.state.map(::status).distinctUntilChanged() }
    return changes.collectAsStateWithLifecycle(status(MonitorRuntime.state.value)).value
}
