package com.moqiu.monex.pulse.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    val canWrite = authorized && state.writable && display.displayId == 0 && !displayBusy
    val canSelect = canWrite && supported.size > 1
    val status = when {
        display.displayId != 0 -> "仅支持内置主屏"
        !authorized -> "需验证 Root 或 ADB"
        displayBusy -> "等待显示修改确认"
        else -> rateFeedback(state, actual, supported)
    }
    val labels = remember(supported) { listOf("系统默认") + supported.map { "${it.decimal()} Hz" } }
    // The lens represents intent. Only the instrument and status report hardware success.
    val selected = when {
        target != null && target in supported -> supported.indexOf(target) + 1
        target == null && (state.writing || !state.hasReceipt || state.confirmed != null) -> 0
        else -> actual?.let { hz -> supported.indexOfFirst { samePanelRate(it, hz) }.takeIf { it >= 0 }?.plus(1) }
    }
    Panel {
        SectionTitle("实时刷新率", if (authorized && state.writable) null else "只读")
        LabelRow {
            InstrumentValue(displayedNumber(actual)?.decimal(), "Hz", 40, true)
            Caption(ceiling?.let { "面板最高 ${it.decimal()} Hz" } ?: "上限不可用")
        }
        if (actual == null) Caption(display.refreshHz.reason)
        if (supported.isNotEmpty() || state.hasReceipt) {
            DisplaySegmentedTrack(labels, selected, canWrite && (canSelect || state.hasReceipt),
                available = { it == 0 || canSelect }, directDrag = true) { index -> select(supported.getOrNull(index - 1)) }
        }
        status?.let { Caption(it) }
    }
}

internal fun rateFeedback(state: RefreshRateState, actual: Float?, supported: List<Float>): String? {
    val target = state.target
    val reached = state.applied && target != null && actual != null && samePanelRate(actual, target)
    return when {
        state.writing -> "正在核对系统策略"
        state.failure || !state.writable -> state.message ?: "策略未确认"
        state.adb && state.applied && !reached -> "策略已回读，物理模式待确认"
        state.adb && state.hasReceipt && !reached -> state.message ?: "策略未确认"
        target != null && target !in supported -> "当前模式不支持 ${target.decimal()} Hz"
        target != null && !reached -> "尚未达到 ${target.decimal()} Hz"
        target == null && state.hasReceipt -> "策略未确认，可恢复系统默认"
        supported.size < 2 -> "当前模式无其他档位"
        else -> null
    }
}
