package com.moqiu.monex.pulse.ui

import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.moqiu.monex.pulse.monitor.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.BatterySnapshot
import com.moqiu.monex.pulse.device.DeviceIdentity
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.decimal
import com.moqiu.monex.pulse.permissions.PermissionState
import com.moqiu.monex.pulse.permissions.WorkMode

@Composable
internal fun Dashboard(
    identity: DeviceIdentity, battery: StateFlow<BatterySnapshot>, mode: WorkMode, permission: PermissionState, display: StateFlow<DisplaySnapshot>,
    navigate: (Tab) -> Unit, windows: () -> Unit,
    onPermission: () -> Unit, onRecovery: (() -> Unit)?,
) {
    val professional = permission.verified(mode)
    val model = listOf(identity.brand, identity.model).filter(String::isNotBlank).distinct()
        .joinToString(" ").ifBlank { "设备型号不可用" }
    val system = "Android ${identity.version.ifBlank { "不可用" }} · API ${identity.api}"
    onRecovery?.let { Action("显示保护需要检查", Modifier.fillMaxWidth(), onClick = it) }
    DisplayCard {
        Row(Modifier.fillMaxWidth().clickable(onClick = onPermission).padding(Rhythm.inset),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
            IconTile(Glyph.Device)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt(model, Type.Section)
                Caption("$system · ${identity.abi.ifBlank { "架构不可用" }}")
                Txt(when {
                    mode == WorkMode.Normal -> "普通模式 · 只读"
                    mode == WorkMode.Adb -> permission.adbMessage
                    permission.checking -> "正在验证 Root"
                    professional -> "Root 已授权"
                    else -> "Root 未授权"
                }, Type.Label, color = palette.link)
                if (!professional && mode == WorkMode.Root) Caption(permission.rootMessage)
            }
            Icon(Glyph.Arrow, Modifier.size(16.dp), palette.muted)
        }
        DisplayDivider(Modifier.padding(horizontal = Rhythm.inset))
        Column(Modifier.fillMaxWidth().clickable { navigate(Tab.Display) }.padding(Rhythm.inset),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DisplayReadings(display)
            DisplayDivider()
            BatteryReadings(battery)
        }
    }
    if (professional) {
        DisplayCard {
            LiveInstruments { navigate(Tab.Monitor) }
            DisplayDivider(Modifier.padding(horizontal = Rhythm.inset))
            ShortcutGrid(listOf(
                Shortcut(Glyph.Layers, "悬浮监视窗", windows),
                Shortcut(Glyph.Record, "性能记录") { navigate(Tab.Records) },
            ))
        }
    }
}

@Composable
private fun DisplayReadings(source: StateFlow<DisplaySnapshot>) {
    val display by source.pageState(numbers = true)
    InstrumentHeader(Glyph.Screen, "当前显示")
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        InstrumentValue(display.refreshHz.value?.decimal(), "Hz", 46, true)
        Column {
            Txt(display.logicalSize.text(), Type.Section)
            Caption(display.logicalDpi.text { "$it DPI" })
        }
    }
    listOf(display.refreshHz, display.logicalSize, display.logicalDpi).filter { it.value == null }
        .map { it.reason }.distinct().forEach { Caption(it) }
}

@Composable
private fun BatteryReadings(source: StateFlow<BatterySnapshot>) {
    val battery by source.pageState(numbers = true)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Glyph.Battery, color = palette.link)
        Txt(battery.percent.text { "$it%" }, Type.Label)
        Box(Modifier.weight(1f)) { battery.percent.value?.let { Meter(it / 100f) } }
        Txt(battery.temperatureC.text { "${it.decimal()} °C" }, Type.Label)
    }
    if (battery.percent.value == null) Caption(battery.percent.reason)
    if (battery.temperatureC.value == null) Caption(battery.temperatureC.reason)
}

internal data class Shortcut(val glyph: Glyph, val label: String, val open: () -> Unit)

@Composable
internal fun Shortcuts(items: List<Shortcut>) {
    DisplayCard { ShortcutGrid(items) }
}

@Composable
internal fun ShortcutGrid(items: List<Shortcut>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val capacity = (maxWidth / (92.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale))
            .toInt().coerceIn(1, items.size)
        val columns = if (capacity == 3 && items.size == 4) 2 else capacity
        Column {
            items.chunked(columns).forEachIndexed { index, group ->
                if (index > 0) DisplayDivider()
                Row(Modifier.fillMaxWidth()) {
                    group.forEach { item ->
                        Column(Modifier.weight(1f).clickable(onClick = item.open).padding(vertical = 14.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(item.glyph, color = palette.accent)
                            Txt(item.label, Type.Label, align = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveInstruments(open: () -> Unit) {
    val state = monitorStatus()
    val numbers = MonitorRuntime.state.pageState(numbers = true)
    val running = state.running
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(Rhythm.inset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InstrumentHeader(Glyph.Pulse, if (running) "监测中  ·  " + elapsedLabel(numbers.field { it.seconds }) else "进入性能监测")
        if (running) LiveNumbers(numbers) else Caption(if (state.initializing) "正在启动" else "查看帧率、功耗与实时曲线")
    }
}

@Composable
internal fun InstrumentHeader(glyph: Glyph, label: String, action: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Icon(glyph, Modifier.size(16.dp), palette.muted)
        Txt(label, Type.Label, Modifier.weight(1f), palette.muted)
        if (action) Icon(Glyph.Arrow, Modifier.size(14.dp), palette.muted)
    }
}

@Composable
internal fun InstrumentValue(value: String?, unit: String, scale: Int, accent: Boolean = false) {
    Row(Modifier.widthIn(max = (scale * 4.8f * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        BasicText(value ?: "—", modifier = Modifier.weight(1f, fill = false), style = TextStyle(
            color = when {
                value == null -> palette.muted
                accent -> palette.link
                else -> palette.ink
            },
            fontSize = scale.sp, lineHeight = (scale + 4).sp, fontFeatureSettings = "tnum",
            fontWeight = FontWeight.Medium, letterSpacing = (-.7).sp,
        ), maxLines = 1, autoSize = TextAutoSize.StepBased(13.sp, scale.sp, 1.sp))
        Caption(unit, Modifier.padding(bottom = (scale / 9).dp))
    }
}

@Composable
internal fun IconTile(glyph: Glyph) {
    Box(Modifier.size(40.dp).clip(ControlShape).background(palette.accentFill), contentAlignment = Alignment.Center) {
        Icon(glyph, Modifier.size(20.dp), palette.accent)
    }
}

@Composable
internal fun InfoRow(label: String, value: String, reason: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(label, Type.Body, Modifier.weight(1f))
            Txt(value, Type.Body, Modifier.weight(1.12f), palette.muted, align = androidx.compose.ui.text.style.TextAlign.End)
        }
        reason?.let { Caption(it) }
    }
}

@Composable
internal fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.stroke))
}

@Composable
internal fun ShortcutRow(glyph: Glyph, title: String, detail: String? = null, onClick: (() -> Unit)? = null) {
    io.github.neoruaa.glasmio.ui.GlasmioListRow(
        title = title, subtitle = detail, onClick = onClick, showTopSeparator = false,
        leading = { IconTile(glyph) },
    )
}
