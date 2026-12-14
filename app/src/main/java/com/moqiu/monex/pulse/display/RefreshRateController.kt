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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.abs

internal fun samePanelRate(a: Float, b: Float) = abs(a - b) < .025f

internal fun formatHz(hz: Float): String {
    val rounded = kotlin.math.round(hz)
    return if (abs(hz - rounded) < 0.01f) rounded.toInt().toString() else "%.1f".format(hz)
}

internal fun eligibleRates(panel: DefaultPanel): List<Float> =
    panel.size?.let { supportedRates(panel.modes, it) }.orEmpty()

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
    private val requests = RateRequests(
        RefreshRateState(
            target = storage.getString("target", null)?.toFloatOrNull(),
            hasReceipt = storage.contains("backup"),
        )
    )
    val state = requests.state

    private val adbPolicy = AdbRatePolicy(context)
    private val adb get() = preferences.state.value.mode == WorkMode.Adb
    private fun authorized() = permissions.state.value.verified(preferences.state.value.mode)
    private var probing = false

    private fun rootState() = RefreshRateState(target = storage.getString("target", null)?.toFloatOrNull(),
        hasReceipt = storage.contains("backup"))

    fun refresh() {
        if (state.value.writing) return
        if (state.value.adb != adb) requests.replace(if (adb) RefreshRateState(adb = true, writable = false) else rootState())
        if (!authorized()) return
        if (adb) {
            if (probing) return
            val revision = requests.revision
            probing = true
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { adbPolicy.probe() }
                    if (revision == requests.revision && adb && authorized()) requests.replace(result)
                } finally { probing = false }
            }
            return
        }
        if (state.value.failure) return
        val version = requests.revision
        scope.launch {
            val actual = withContext(Dispatchers.IO) {
                try { readDefaultPanel(context).hz } catch (_: RuntimeException) { null }
            }
            if (authorized()) requests.observe(version, actual)
        }
    }

    fun checkOutside() = refresh()

    private fun blockedReason() = when {
        !authorized() -> "刷新率控制需要 Root 或 ADB 授权"
        state.value.adb != adb || !state.value.writable -> "等待验证系统策略能力"
        adb && storage.contains("backup") -> "请先在 Root 模式恢复系统默认"
        !adb && adbPolicy.receipt -> "请先在 ADB 模式恢复系统默认"
        displayBusy() -> "请先完成分辨率与 DPI 确认"
        else -> null
    }

    fun select(hz: Float?) {
        blockedReason()?.let { return requests.reject(it) }
        val viaAdb = adb
        val first = requests.submit(hz) ?: return
        scope.launch {
            var choice = first
            while (true) {
                val current = choice
                val (error, receipt, observed) = withContext(Dispatchers.IO) {
                    val problem = try {
                        blockedReason() ?: when {
                            viaAdb != adb -> "工作模式已改变"
                            viaAdb -> adbPolicy.change(current.hz)
                            current.hz == null -> restore()
                            else -> apply(current.hz)
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        "切换失败，请检查授权和系统策略"
                    }
                    if (viaAdb) Triple(problem, adbPolicy.receipt, adbPolicy.probe())
                    else Triple(problem, storage.contains("backup"), null)
                }
                choice = requests.finish(current, receipt, error, observed) ?: break
            }
            if (viaAdb != adb) refresh()
            changed()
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

    private suspend fun apply(hz: Float): String? {
        val supported = eligibleRates(readDefaultPanel(context))
        if (supported.size < 2 || hz !in supported) {
            return "当前分辨率不支持此档位"
        }
        if (!storage.contains("backup")) {
            val current = readCurrent()
            if (current == null || current.size < 5 || current.values.any { it.isBlank() }) {
                return "无法读取当前刷新率策略，未执行写入"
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
                return "原始策略备份失败，未执行写入"
            }
        }
        val rounded = kotlin.math.round(hz)
        val value = if (abs(hz - rounded) < 0.01f) rounded.toInt().toString() else hz.toString()
        blockedReason()?.let { return it }
        val result = RootCommands.refreshRatePolicy(listOf("apply", value))
        if (!result.success || !result.output.contains("applied")) {
            return "切换失败，请检查授权和系统策略"
        }
        if (!storage.edit().putString("target", hz.toString()).commit()) {
            return "无法保存目标档位"
        }
        delay(600)
        val actual = readDefaultPanel(context).hz
        return if (actual != null && samePanelRate(actual, hz)) null
        else "未确认 ${formatHz(hz)} Hz，请检查系统策略"
    }

    private suspend fun restore(): String? {
        val backup = storage.getString("backup", null) ?: return null
        val parts = backup.split('|')
        if (parts.size != 6) {
            return "备份数据损坏，无法自动恢复"
        }
        val result = RootCommands.refreshRatePolicy(listOf("restore") + parts)
        if (!result.success || !result.output.contains("restored")) {
            return "未能验证系统默认策略"
        }
        if (!storage.edit().remove("backup").remove("target").commit()) {
            return "无法清除本地策略备份"
        }
        delay(600)
        return null
    }
}
