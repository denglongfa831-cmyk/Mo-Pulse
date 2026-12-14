package com.moqiu.monex.pulse.display

import android.content.Context
import android.os.Process
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.permissions.AdbCommands
import kotlinx.coroutines.delay

internal class AdbRatePolicy(private val context: Context) {
    private val prefs = context.getSharedPreferences("adb_refresh_policy", Context.MODE_PRIVATE)
    val receipt get() = prefs.contains("original")
    private val target get() = prefs.getString("target", null)?.toFloatOrNull()
    private data class Reading(val values: List<String>, val physical: Float?)

    private fun read(): Reading? {
        if (Process.myUid() / 100000 != 0) return null
        val result = AdbCommands.rate(emptyList())
        if (!result.success) return null
        val lines = result.output.lines()
        val policy = lines.singleOrNull { it.startsWith("policy|") }?.split('|')?.drop(1) ?: return null
        if (policy.size != 2) return null
        val size = readDefaultPanel(context).size
        val active = lines.filter { it.startsWith("active|") }.singleOrNull()?.split('|')
        val physical = if (size != null && active?.getOrNull(2) == "${size.width}x${size.height}")
            active.getOrNull(3)?.toFloatOrNull() else null
        return Reading(policy, physical)
    }

    fun probe(): RefreshRateState = try {
        observe()
    } catch (_: RuntimeException) {
        RefreshRateState(adb = true, writable = false, message = "无法核对面板或系统策略")
    }

    private fun observe(): RefreshRateState {
        val reading = read()
        val hz = target
        val actual = readDefaultPanel(context).hz
        val written = hz != null && reading != null && reading.values.all { it.toFloatOrNull() == hz }
        val matched = written && reading.physical?.let { samePanelRate(it, requireNotNull(hz)) } == true &&
            actual != null && samePanelRate(actual, requireNotNull(hz))
        val message = when {
            reading == null -> "无法确认 Shell 策略写入权限，已禁用"
            !receipt -> "可请求系统策略 · 物理模式由系统决定"
            !written -> "策略与写入凭据不符，未确认切换"
            matched -> "策略已回读 · 已确认当前物理模式 ${formatHz(requireNotNull(hz))} Hz"
            else -> "策略已回读 · 未确认目标物理模式"
        }
        return RefreshRateState(target = hz, hasReceipt = receipt, adb = true, writable = reading != null,
            applied = matched, message = message, confirmed = if (matched) RateChoice(hz) else null)
    }

    suspend fun change(hz: Float?): String? {
        if (hz == null && !receipt) return null
        val supported = eligibleRates(readDefaultPanel(context))
        if (hz != null && (supported.size < 2 || hz !in supported)) return "当前分辨率不支持此档位"
        val current = read()?.values ?: return "无法验证系统策略权限"
        val original = prefs.getString("original", null)?.split('|') ?: current
        if (original.size != 2) return "原始策略损坏"
        val previous = prefs.getString("target", null)
        val pending = prefs.getString("pending", null)
        if (hz != null && receipt && current.indices.any { current[it] != original[it] && current[it] != previous && current[it] != pending })
            return "系统策略已被其他程序修改，已停止写入"
        val desired = if (hz == null) restoreAdbFields(original, current, previous, pending) else List(2) { hz.toString() }
        if (pending != null && hz != null && current.contains(pending) && pending != hz.toString())
            return "上次写入未完成，请先恢复系统默认"
        val backup = prefs.edit().putString("original", original.joinToString("|"))
        if (hz != null) backup.putString("pending", hz.toString())
        if (!backup.commit())
            return "策略备份失败"
        val result = AdbCommands.rate(current + desired)
        if (!result.success || result.output != "verified") return "策略写入或回读失败，已保留恢复凭据"
        val edit = prefs.edit()
        if (hz == null) edit.clear() else edit.putString("target", hz.toString()).remove("pending")
        if (!edit.commit()) return "保存策略凭据失败"
        delay(600)
        return null
    }
}

// Preserve fields changed by the user, system or another tool after our last request.
internal fun restoreAdbFields(original: List<String>, current: List<String>, previous: String?, pending: String?) =
    current.mapIndexed { i, value -> if (value == previous || value == pending) original[i] else value }
