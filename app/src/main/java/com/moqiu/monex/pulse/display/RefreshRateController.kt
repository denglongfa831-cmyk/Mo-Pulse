package com.moqiu.monex.pulse.display

import android.content.Context
import com.moqiu.monex.pulse.device.DefaultPanel
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.RootCommands
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

internal fun samePanelRate(a: Float, b: Float) = abs(a - b) < .025f

internal fun formatHz(hz: Float): String {
    val rounded = kotlin.math.round(hz)
    return if (abs(hz - rounded) < 0.01f) rounded.toInt().toString() else "%.1f".format(hz)
}

internal fun eligibleRates(panel: DefaultPanel): List<Float> =
    panel.size?.let { supportedRates(panel.modes, it) }.orEmpty()

internal data class RefreshRateState(
    val target: Float? = null,
    val hasReceipt: Boolean = false,
    val applied: Boolean = false,
    val writing: Boolean = false,
    val message: String? = null,
    val failure: Boolean = false,
)

/**
 * Simple refresh-rate lock, rewritten 2026-12-13.
 *
 * Same recipe as the standalone tool verified on the OnePlus 13:
 * write system/secure min+peak and user_refresh_rate to the target,
 * then switch the physical display mode via SurfaceFlinger 1035 last.
 * Original values and the original mode id are backed up once and
 * restored when the user picks system default.
 */
internal class RefreshRateController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val preferences: PulsePreferences,
    private val permissions: PermissionManager,
    private val displayBusy: () -> Boolean,
    private val changed: () -> Unit,
) {
    private val storage = context.getSharedPreferences("simple_refresh_lock", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        RefreshRateState(
            target = storage.getString("target", null)?.toFloatOrNull(),
            hasReceipt = storage.contains("backup"),
        )
    )
    val state = mutable.asStateFlow()

    private fun authorized() = preferences.state.value.mode == WorkMode.Root &&
        permissions.state.value.rootVerified

    fun refresh() {
        if (!authorized() || mutable.value.writing || mutable.value.failure) return
        scope.launch {
            val target = mutable.value.target
            val actual = readDefaultPanel(context).hz
            mutable.update {
                it.copy(
                    applied = target != null && actual != null && samePanelRate(actual, target),
                    message = when {
                        target == null && it.hasReceipt -> "策略未确认，可恢复系统默认"
                        target == null -> "已使用系统策略"
                        actual != null && samePanelRate(actual, target) -> "已锁定 ${formatHz(target)} Hz"
                        else -> "目标 ${formatHz(target)} Hz · 实际 ${actual?.let(::formatHz) ?: "未知"} Hz"
                    },
                )
            }
        }
    }

    fun checkOutside() = refresh()

    fun select(hz: Float?) {
        if (mutable.value.writing) return
        if (!authorized()) {
            mutable.update { it.copy(failure = true, message = "刷新率控制需要当前用户的 Root 授权") }
            return
        }
        if (displayBusy()) {
            mutable.update { it.copy(failure = true, message = "请先完成分辨率与 DPI 确认") }
            return
        }
        mutable.update { it.copy(writing = true, message = null, failure = false) }
        scope.launch {
            try {
                if (hz == null) restore() else apply(hz)
            } finally {
                mutable.update { it.copy(writing = false) }
                changed()
            }
        }
    }

    private suspend fun readCurrent(): Map<String, String>? {
        val result = RootCommands.refreshRatePolicy(listOf("read"))
        if (!result.success) return null
        return result.output.lineSequence().mapNotNull { line ->
            val bits = line.split('|')
            if (bits.size >= 2) bits[0] to bits.drop(1).joinToString("|") else null
        }.toMap()
    }

    private suspend fun apply(hz: Float) {
        val supported = eligibleRates(readDefaultPanel(context))
        if (supported.size < 2 || hz !in supported) {
            mutable.update { it.copy(failure = true, message = "当前分辨率不支持此档位") }
            return
        }
        if (!storage.contains("backup")) {
            val current = readCurrent()
            if (current == null || current.size < 5 || current.values.any { it.isBlank() }) {
                mutable.update { it.copy(failure = true, message = "无法读取当前刷新率策略，未执行写入") }
                return
            }
            val activeId = current["active"]?.split('|')?.firstOrNull() ?: "-1"
            val backup = listOf(
                current["system:min_refresh_rate"] ?: "null",
                current["system:peak_refresh_rate"] ?: "null",
                current["secure:min_refresh_rate"] ?: "null",
                current["secure:peak_refresh_rate"] ?: "null",
                current["system:user_refresh_rate"] ?: "null",
                activeId,
            ).joinToString("|")
            if (!storage.edit().putString("backup", backup).commit()) {
                mutable.update { it.copy(failure = true, message = "原始策略备份失败，未执行写入") }
                return
            }
        }
        val rounded = kotlin.math.round(hz)
        val value = if (abs(hz - rounded) < 0.01f) rounded.toInt().toString() else hz.toString()
        val result = RootCommands.refreshRatePolicy(listOf("apply", value))
        if (!result.success || !result.output.contains("applied")) {
            mutable.update {
                it.copy(hasReceipt = true, applied = false, failure = true, message = "切换失败，请检查 Root 和系统策略")
            }
            return
        }
        if (!storage.edit().putString("target", hz.toString()).commit()) {
            mutable.update { it.copy(hasReceipt = true, applied = false, failure = true, message = "无法保存目标档位") }
            return
        }
        delay(600)
        val actual = readDefaultPanel(context).hz
        val ok = actual != null && samePanelRate(actual, hz)
        mutable.update {
            it.copy(
                target = hz,
                hasReceipt = true,
                applied = ok,
                message = if (ok) "已锁定 ${formatHz(hz)} Hz"
                else "目标 ${formatHz(hz)} Hz · 实际 ${actual?.let(::formatHz) ?: "未知"} Hz",
            )
        }
    }

    private suspend fun restore() {
        val backup = storage.getString("backup", null)
        if (backup == null) {
            mutable.update { RefreshRateState(message = "已使用系统策略") }
            return
        }
        val parts = backup.split('|')
        if (parts.size != 6) {
            mutable.update { it.copy(failure = true, message = "备份数据损坏，无法自动恢复") }
            return
        }
        val result = RootCommands.refreshRatePolicy(listOf("restore") + parts)
        if (!result.success || !result.output.contains("restored")) {
            mutable.update { it.copy(failure = true, applied = false, message = "未能验证系统默认策略") }
            return
        }
        if (!storage.edit().remove("backup").remove("target").commit()) {
            mutable.update { it.copy(failure = true, message = "无法清除本地策略备份") }
            return
        }
        delay(600)
        mutable.update { RefreshRateState(message = "已恢复系统默认") }
    }
}
