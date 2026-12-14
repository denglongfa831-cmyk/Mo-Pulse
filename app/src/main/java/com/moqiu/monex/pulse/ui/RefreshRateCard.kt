package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.decimal
import com.moqiu.monex.pulse.display.RefreshRateState
import com.moqiu.monex.pulse.display.samePanelRate
import com.moqiu.monex.pulse.display.supportedRates
@Composable
internal fun RefreshRateCard(
    display: DisplaySnapshot,
    state: RefreshRateState,
    authorized: Boolean,
    displayBusy: Boolean,
    select: (Float?) -> Unit,
) {
    val size = display.physicalSize.value
    val supported = remember(size, display.modes) { size?.let { supportedRates(display.modes, it) }.orEmpty() }
    val ceiling = remember(display.modes) { supportedRates(display.modes).lastOrNull() }
    val actual = display.refreshHz.value
    val target = state.target
    val reached = state.applied && target != null && actual?.let { samePanelRate(it, target) } == true
    val canWrite = authorized && state.writable && display.displayId == 0 && !displayBusy
    val canSelect = canWrite && supported.size > 1
    val status = when {
        display.displayId != 0 -> "刷新率控制仅支持内置默认显示器"
        !authorized -> "需要已验证的 Root 或 ADB 才能切换"
        displayBusy -> "等待分辨率与 DPI 确认"
        state.writing -> "正在写入并核对系统策略"
        state.adb && state.applied && !reached -> "策略已回读 · 当前物理模式待复核"
        state.adb && state.message != null -> state.message
        state.failure -> state.message
        target != null && target !in supported -> "目标 ${target.decimal()} Hz 在当前面板模式下不可选"
        target != null && !reached -> "目标 ${target.decimal()} Hz · 系统尚未达到目标"
        state.message != null -> state.message
        supported.size < 2 -> "当前模式没有可切换的原生档位"
        else -> null
    }
    val labels = remember(supported) { listOf("系统默认") + supported.map { "${it.decimal()} Hz" } }
    // The lens represents intent. Only the instrument and status report hardware success.
    val selected = when {
        target != null && target in supported -> supported.indexOf(target) + 1
        target == null && (state.writing || !state.hasReceipt || state.confirmed != null) -> 0
        else -> actual?.let { hz -> supported.indexOfFirst { samePanelRate(it, hz) }.takeIf { it >= 0 }?.plus(1) }
    }
    val targetLabel = when {
        target != null -> "目标 ${target.decimal()} Hz"
        state.writing -> "目标 系统默认"
        state.failure || state.hasReceipt -> "策略未确认"
        else -> "跟随系统"
    }
    DisplayCard {
        Column(Modifier.padding(Rhythm.inset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("实时刷新率", if (authorized) "点选即请求切换" else "只读")
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                InstrumentValue(actual?.decimal(), "Hz", 40, true)
                Column {
                    Txt(targetLabel, Type.Label)
                    Caption(ceiling?.let { "面板最高 ${it.decimal()} Hz" } ?: "上限不可用")
                }
            }
            if (actual == null) Caption(display.refreshHz.reason)
            if (supported.isNotEmpty() || state.hasReceipt) {
                DisplaySegmentedTrack(labels, selected, canWrite && (canSelect || state.hasReceipt),
                    available = { it == 0 || canSelect }, directDrag = true) { index -> select(supported.getOrNull(index - 1)) }
            }
            status?.let { GlassNotice(it) }
        }
    }
}
