package com.moqiu.monex.pulse.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.display.DisplayController
import com.moqiu.monex.pulse.display.DisplaySafety
import kotlinx.coroutines.delay

@Composable
internal fun DisplaySafetyPage(safety: DisplaySafety, retry: () -> Unit) {
    Panel {
        StatusLine(Glyph.Shield, "强制确认已开启", "分辨率与 DPI 分别保存，超时自动回退。")
        InstrumentValue("15", "秒", 40, true)
        Divider()
        InfoRow("事务状态", safety.phase ?: if (safety.recoveryRequired) "需要恢复检查" else "空闲")
        Divider()
        InfoRow("分辨率及 DPI", if (safety.capability.canChangeSize) "工具与回读可用" else "只读", safety.capability.reason)
    }
    Module("恢复机制") {
        Caption("独立特权看门狗在写入前保存快照，并在每次写入后回读。未主动保留时恢复此次修改前的值。分辨率和 DPI 分别保存并恢复原值。")
        Caption("如果系统重启或回退进程也被终止，重新打开应用后会通过原授权通道 检查未完成事务。权限无法使用时会保留记录并等待恢复。")
        safety.notice?.let { GlassNotice(it) }
        if (safety.recoveryRequired) Action("重新检查并恢复", Modifier.fillMaxWidth(), onClick = retry)
    }
}

@Composable
internal fun DisplayConfirmationLayer(safety: DisplaySafety, controls: DisplayController) {
    val confirmation = safety.confirmation
    if (!safety.busy) return
    ScrollGlassWindow { scroll ->
        io.github.neoruaa.glasmio.ui.GlasmioAlertDialog(
            title = if (confirmation == null) "显示安全保护" else "保留显示修改？",
            onDismissRequest = { if (confirmation != null && !safety.decisionWaiting) controls.revert() },
            properties = androidx.compose.ui.window.DialogProperties(
                dismissOnClickOutside = false, dismissOnBackPress = true, usePlatformDefaultWidth = false),
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (confirmation == null) {
                    Caption(safety.phase.orEmpty())
                } else {
                    var remaining by remember(confirmation.deadline) { mutableIntStateOf(secondsLeft(confirmation.deadline)) }
                    LaunchedEffect(confirmation.deadline) {
                        while (remaining > 0) {
                            delay(100)
                            remaining = secondsLeft(confirmation.deadline)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Txt("剩余时间", Type.Body, Modifier.weight(1f))
                        Txt("$remaining 秒", Type.Metric, color = if (remaining <= 5) dangerColor() else palette.link)
                    }
                    Meter(remaining / 15f)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("立即恢复", Modifier.weight(1f), enabled = !safety.decisionWaiting, onClick = controls::revert)
                        Action("保留修改", Modifier.weight(1f), prominent = true,
                            enabled = remaining > 0 && !safety.decisionWaiting, onClick = controls::confirm)
                    }
                    Caption(if (safety.decisionWaiting) "正在核验操作结果" else "超时将恢复本次修改前的参数。")
                    confirmation.before.zip(confirmation.requested).forEach { (old, target) ->
                        InfoRow(old.first, "${old.second} → ${target.second}")
                    }
                }
            }
        }
    }
}

private fun secondsLeft(deadline: Long): Int =
    ((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999).div(1000).toInt()
