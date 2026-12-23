package com.moqiu.monex.pulse.monitor

import android.content.Context
import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.ExecutionIdentity
import com.moqiu.monex.pulse.permissions.MonitorRead
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.permissions.backend

// SurfaceFlinger keeps old counters after -disable. An idempotent -enable only
// advances statsStart when it actually enables collection. Never clear counters.
internal fun ownsTimeStats(before: Long, start: Long, current: Long) =
    start > 0 && before != start && current == start

internal object TimeStatsGuard {
    private var active: MonitorChannel? = null
    private fun store(context: Context) = context.getSharedPreferences("timestats_owner", Context.MODE_PRIVATE)

    private fun epoch(channel: MonitorChannel): Long? {
        val status = channel.read(MonitorRead.TimeStatsStatus)
        if (!status.success) return null
        if (status.output.isBlank()) return 0
        return parseTimeStats(status.output).start
    }

    @Synchronized fun start(context: Context, channel: MonitorChannel): CommandResult {
        val prefs = store(context)
        val key = channel.owner.name
        if (active === channel) return channel.read(MonitorRead.TimeStats)
        if (active != null || !release(context, channel)) return channel.read(MonitorRead.TimeStats)
        val before = epoch(channel) ?: return CommandResult.failure("无法读取 TimeStats 原状态")
        if (!prefs.edit().putLong(key, before).commit()) return CommandResult.failure("TimeStats 备份失败")
        val result = channel.read(MonitorRead.TimeStatsStart)
        val after = epoch(channel) ?: epoch(channel) ?: return CommandResult.failure("TimeStats 回读失败")
        // -dump runs immediately before -enable. A race with another collector
        // must not transfer ownership of its session to us.
        val actualBefore = if (result.output.isBlank()) 0L else parseTimeStats(result.output).start
        if (!result.success && after != before) return result
        if (after == before || after == 0L || actualBefore != before) {
            prefs.edit().remove(key).commit()
        } else {
            active = channel
            if (!prefs.edit().putLong("$key.start", after).commit()) {
                stop(context, channel)
                return CommandResult.failure("TimeStats 凭据保存失败")
            }
        }
        return result
    }

    @Synchronized fun stop(context: Context, channel: MonitorChannel) {
        if (active !== channel) return
        active = null
        runCatching { release(context, channel) }
    }

    private fun release(context: Context, channel: MonitorChannel): Boolean {
        val prefs = store(context)
        val key = channel.owner.name
        if (!prefs.contains(key)) return true
        val current = epoch(channel) ?: return false
        val start = prefs.getLong("$key.start", 0)
        if (start == 0L && current != prefs.getLong(key, 0) && current != 0L) return false
        if (ownsTimeStats(prefs.getLong(key, 0), start, current)) {
            if (!channel.read(MonitorRead.TimeStatsStop, start.toString()).success) return false
            // AOSP retains the stopped epoch. A different epoch belongs to another client.
            epoch(channel) ?: return false
        }
        return prefs.edit().remove(key).remove("$key.start").commit()
    }

    @Synchronized fun recover(context: Context, mode: WorkMode, owner: ExecutionIdentity) {
        if (active != null || !store(context).contains(owner.name)) return
        runCatching {
            mode.backend()?.openMonitor { }?.let { session ->
                MonitorChannel(session).use { if (it.owner == owner) release(context, it) }
            }
        }
    }
}
