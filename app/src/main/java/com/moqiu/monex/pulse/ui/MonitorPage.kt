package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.WorkMode

@Composable
internal fun MonitorPage(
    mode: WorkMode, verified: Boolean, onPermission: () -> Unit,
    onWindows: () -> Unit, onRecording: () -> Unit, onChart: () -> Unit,
    onDetails: () -> Unit, onAnchor: (String, Float) -> Unit,
    actualHz: Float?, onSmart: () -> Unit,
) {
    if (mode == WorkMode.Normal || !verified) {
        Box(Modifier.onGloballyPositioned { onAnchor("overlay", it.positionInRoot().y) }) {
            MonitoringAccessRequired(mode, onPermission)
        }
        return
    }
    val context = LocalContext.current
    LiveMonitorSummary(actualHz)
    MonitorChart(openFull = onChart)
    DisplayCard(Modifier.onGloballyPositioned { onAnchor("overlay", it.positionInRoot().y) }) {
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
            .collectAsState(CaptureRecorder.state.value.active)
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
    val state by MonitorRuntime.state.collectAsState()
    val f = state.frames.stats
    val p = state.power
    val active = state.running || state.initializing
    Panel {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Txt(when { state.initializing -> "正在启动"; state.running -> "监测中"; else -> "监测已停止" }, Type.Section)
                val display = (actualHz ?: state.refreshHz)?.toDouble().number(2)?.trimEnd('0')?.trimEnd('.')
                val elapsed = elapsedLabel(state.seconds).takeIf { state.running }
                val status = listOfNotNull(elapsed, display?.let { "屏幕 $it Hz" })
                if (status.isNotEmpty()) Caption(status.joinToString(" · "))
            }
            Action(if (active) "停止监测" else "开始监测", prominent = !active, enabled = !state.initializing) {
                if (active) MonitorRuntime.requestStop(context) else start(false)
            }
        }
        DisplayDivider()
        LiveNumbers(state)
        if (state.running) {
            DisplayDivider()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MonitorMetric("平均 FPS", f.avgFps.number(1), Modifier.weight(1f))
                MonitorMetric("1% Low", f.lowFps.number(1), Modifier.weight(1f))
                MonitorMetric("电池温度", p.temperatureC.number(1)?.let { "$it ℃" }, Modifier.weight(1f))
            }
        } else if (!active) Caption("开始监测后切换到目标应用，即可查看实时数据。")
    }
    state.message?.let { GlassNotice(it) }
    if (state.running && f.liveFps == null) Caption(state.frames.reason.ifBlank { "暂无有效帧率读数" })
    if (state.running && p.watts == null) Caption(p.reason.ifBlank { "暂无有效功率读数" })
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
internal fun LiveNumbers(state: MonitorState) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.Bottom,
        maxItemsInEachRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.35f) 1 else 2) {
        Column(Modifier.weight(1.15f)) {
            Caption("实时帧率")
            InstrumentValue(state.frames.stats.liveFps.number(1), "FPS", 42, accent = true)
        }
        Column(Modifier.weight(1f)) {
            Caption(if (state.power.direction == PowerDirection.Charging) "充电功率" else "电池侧功耗")
            InstrumentValue(state.power.watts.number(2), "W", 34)
        }
    }
}

@Composable
internal fun MonitorMetric(label: String, value: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Caption(label)
        Txt(value ?: "—", Type.Body, color = if (value == null) palette.muted else palette.ink)
    }
}

@Composable
internal fun MonitorDetails(currentHz: Float?) {
    val state by MonitorRuntime.state.collectAsState()
    val p = state.power
    val f = state.frames.stats
    val rows = listOf(
        "最高 FPS" to f.maxFps.number(1),
        "最低 FPS" to f.minFps.number(1),
        "平均电池侧功率" to p.avgWatts.number(2)?.let { "$it W" },
        "峰值电池侧功率" to p.peakWatts.number(2)?.let { "$it W" },
        "实时帧时间" to f.liveMs?.toDouble().number(1)?.let { "$it ms" },
        "平均帧时间" to f.avgMs.number(1)?.let { "$it ms" },
        "卡顿" to f.stutters?.let { "$it 次" },
        "电池温度" to p.temperatureC.number(1)?.let { "$it ℃" },
        "电流" to p.currentMa.number(0)?.let { "$it mA" },
        "电压" to p.voltageV.number(2)?.let { "$it V" },
        "电池状态" to p.direction.label,
        "实际屏幕刷新率" to (currentHz ?: state.refreshHz)?.toDouble().number(1)?.let { "$it Hz" },
    )
    Panel { LiveNumbers(state) }
    val groups = listOf("帧表现" to listOf(0, 1, 4, 5, 6, 11), "电池与功率" to listOf(10, 2, 3, 7, 8, 9))
    groups.forEach { (label, indices) ->
        Module(label) {
            indices.forEachIndexed { index, row ->
                if (index > 0) DisplayDivider()
                InfoRow(rows[row].first, rows[row].second ?: "—")
            }
        }
    }
}

@Composable
internal fun QuickCapturePanel() {
    val context = LocalContext.current
    val state by CaptureRecorder.state.collectAsState()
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
    return changes.collectAsState(status(MonitorRuntime.state.value)).value
}
