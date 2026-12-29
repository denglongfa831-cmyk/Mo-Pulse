package com.moqiu.monex.pulse.display

import android.content.Context
import android.os.Process
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.permissions.AdbCommands
import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.ExecutionIdentity
import com.moqiu.monex.pulse.permissions.RootCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

// Keep both existing stores. Only the verified owner may extend or restore a receipt.
internal class RatePolicy(private val context: Context, private val owner: ExecutionIdentity, game: Boolean = false) {
    private val adb = owner != ExecutionIdentity.Su
    private val prefs = context.getSharedPreferences(if (game) "game_rate_${owner.name}" else if (adb) "adb_refresh_policy" else "simple_refresh_lock", Context.MODE_PRIVATE)
    private val key = if (adb) "original" else "backup"
    val receipt get() = prefs.contains(key)
    private val savedOwner get() = prefs.getString("owner", null)
    val conflict get() = receipt && savedOwner != null && savedOwner != owner.name
    val target get() = prefs.getString("target", null)?.toFloatOrNull().takeUnless { conflict }

    private suspend fun run(args: List<String>): CommandResult =
        if (adb) AdbCommands.rate(owner, args) else RootCommands.refreshRatePolicy(args)

    private suspend fun read(): RateReading {
        check(!adb || Process.myUid() / 100000 == 0) { "仅支持设备所有者" }
        val result = run(listOf("read"))
        check(result.success) {
            when (result.exitCode) {
                2 -> "前台用户不匹配"
                4 -> "Shell 未获系统设置写入权限"
                42 -> "执行身份已改变，请重新验证"
                else -> result.error?.takeUnless { it.contains("退出码") } ?: "无法读取完整刷新率策略"
            }
        }
        return checkNotNull(RateReading.parse(result.output, owner.root)) { "无法核对面板或系统策略" }
    }

    suspend fun probe(): RefreshRateState = try {
        val reading = read()
        val panel = readDefaultPanel(context)
        val hz = target
        val physical = reading.active?.split('@')
        val size = panel.size
        val written = hz != null && reading.fields.take(if (owner.root) 5 else 2).all { it.toFloatOrNull() == hz }
        val matched = written && size != null && physical?.get(1) == "${size.width}x${size.height}" &&
            samePanelRate(physical[2].toFloat(), requireNotNull(hz)) && panel.hz?.let { samePanelRate(it, hz) } == true
        val message = when {
            conflict -> "请使用原授权身份 $savedOwner 恢复系统默认"
            !receipt -> if (owner.root) "Root 策略已就绪" else "可请求系统策略 · 物理模式由系统决定"
            !written -> "策略与写入凭据不符，未确认切换"
            matched -> "策略已回读 · 已确认当前物理模式 ${formatHz(requireNotNull(hz))} Hz"
            else -> "策略已回读 · 未确认目标物理模式"
        }
        RefreshRateState(target = hz, hasReceipt = receipt, adb = true, writable = true,
            applied = matched, message = message, confirmed = if (matched) RateChoice(hz) else null)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (e: RuntimeException) {
        RefreshRateState(adb = true, writable = false, hasReceipt = receipt, message = e.message)
    }

    private fun load(reading: RateReading): RateReceipt? {
        val current = reading.fields
        val original = prefs.getString(key, null)?.split('|') ?: return RateReceipt(current, current)
        val pending = prefs.getString("pending", null)
        if (savedOwner != null) {
            val applied = prefs.getString("applied", null)?.split('|') ?: return null
            return RateReceipt(original, applied, pending?.split('|')).takeIf { it.valid(current.size) }
        }
        if (adb) {
            if (original.size != 2 || (target == null && pending == null)) return null
            val pair = restoreAdbFields(original, current.take(2), prefs.getString("target", null), pending)
            // Old Shizuku builds did not save secure/user/mode. Never invent those values.
            return RateReceipt(pair + current.drop(2), current).takeIf { it.valid(current.size) }
        }
        if (original.size != 6) return null
        val hz = target ?: return null
        val mode = when (val id = original.last()) {
            "-1" -> current.last()
            else -> reading.modes.singleOrNull { it.substringBefore('@') == id } ?: return null
        }
        val applied = List(5) { formatRate(hz) } + (reading.mode(hz) ?: return null)
        return RateReceipt(original.take(5) + mode, applied).takeIf { it.valid(6) }
    }

    private fun save(record: RateReceipt?, hz: Float?): Boolean {
        val edit = prefs.edit()
        if (record == null) edit.remove(key).remove("owner").remove("applied").remove("target").remove("pending")
        else edit.putString("owner", owner.name).putString(key, record.original.joinToString("|"))
            .putString("applied", record.applied.joinToString("|")).putString("pending", record.pending?.joinToString("|"))
            .putString("target", hz?.toString())
        return edit.commit()
    }

    suspend fun change(hz: Float?, stillAuthorized: () -> Boolean): String? {
        if (conflict) return "请使用原授权身份 $savedOwner 恢复系统默认"
        if (hz == null && !receipt) return null
        val panel = readDefaultPanel(context)
        val supported = eligibleRates(panel)
        if (hz != null && (supported.size < 2 || hz !in supported)) return "当前分辨率不支持此档位"
        val reading = read()
        val current = reading.fields
        val prior = load(reading) ?: return "原始策略不完整，已保留备份"
        if (hz != null && !prior.canChange(current)) return "策略已改变或上次写入未完成，请先恢复系统默认"
        val desired = when {
            hz == null -> prior.restore(current)
            !owner.root -> List(2) { hz.toString() }
            else -> {
                val mode = reading.mode(hz) ?: return "无法核对目标物理模式"
                val size = panel.size ?: return "无法核对当前物理分辨率"
                if (mode.split('@')[1] != "${size.width}x${size.height}") return "当前物理分辨率已改变"
                List(5) { if (adb) hz.toString() else formatRate(hz) } + mode
            }
        }
        if (!stillAuthorized()) return "授权身份已改变"
        val previousTarget = target
        val wasSaved = receipt
        // Retire external edits before restoring, even if the process dies mid-command.
        val journal = if (hz == null) prior.remaining(current) else RateReceipt(prior.original, current, desired)
        if (!save(journal, previousTarget)) return "策略备份失败"
        if (!stillAuthorized()) return "授权身份已改变，已保留恢复凭据"
        val op = if (!owner.root) "write" else if (hz == null) "restore" else "apply"
        val result = run(listOf(op) + current + desired)
        if (!result.success || result.output != "verified") {
            // A failed read or lost transport leaves the write-ahead record intact.
            // Only reconcile a completed command, never race a timed-out worker.
            if (result.exitCode in 2..8 && stillAuthorized()) {
                val actual = read().fields
                if (hz == null) {
                    save(journal.remaining(actual), previousTarget)
                } else if (actual == current || result.exitCode <= 5) {
                    save(prior.takeIf { wasSaved }, previousTarget)
                }
            }
            return when (result.exitCode) {
                4 -> "Shell 未获系统设置写入权限"
                5 -> "系统策略或物理模式已改变，已停止写入"
                42 -> "执行身份已改变，已保留恢复凭据"
                else -> if (receipt) "策略写入或回读失败，已保留恢复凭据" else "策略写入失败，已核对原值"
            }
        }
        delay(600)
        val verified = read().fields
        if (desired.indices.any { (hz != null || current[it] != desired[it]) && verified[it] != desired[it] }) {
            if (hz == null) save(journal.remaining(verified), previousTarget)
            return "策略回读不一致，已保留恢复凭据"
        }
        if (!save(hz?.let { RateReceipt(prior.original, desired) }, hz)) return "保存策略凭据失败"
        if (!adb && hz != null && readDefaultPanel(context).hz?.let { samePanelRate(it, hz) } != true)
            return "未确认 ${formatHz(hz)} Hz，请检查系统策略"
        return null
    }

    private fun formatRate(hz: Float) = if (kotlin.math.abs(hz - kotlin.math.round(hz)) < .01f)
        kotlin.math.round(hz).toInt().toString() else hz.toString()
}
