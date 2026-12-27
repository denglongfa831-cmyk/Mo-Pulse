package com.moqiu.monex.pulse.monitor

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/** A resume can also mean multi-window. Always confirm with WindowManager. */
internal class FocusEvents(private val context: Context) {
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private val event = UsageEvents.Event()
    private var cursor = System.currentTimeMillis()
    private var retry = 0L
    private var allowed = false

    fun changed(now: Long): Boolean {
        if (now < retry && !allowed) return false
        return runCatching {
            if (now >= retry) {
                retry = now + 60_000
                allowed = context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
                ) == AppOpsManager.MODE_ALLOWED
            }
            if (!allowed) return false
            val end = System.currentTimeMillis()
            val start = maxOf(cursor, end - 1500)
            cursor = end
            if (start >= end) return false
            val events = usage.queryEvents(start, end) ?: return false
            while (events.getNextEvent(event)) {
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.KEYGUARD_HIDDEN) return true
            }
            false
        }.getOrElse { allowed = false; retry = now + 60_000; false }
    }
}

internal class SampleSchedule {
    private var until = 0L
    fun accelerate(now: Long) { until = now + 1500 }
    fun rebuild(now: Long) {
        if (now >= until + 3000) accelerate(now)
    }
    fun fast(now: Long) = now < until
    fun readDelay(now: Long) = if (fast(now)) 135L else 330L
    fun layerDelay(now: Long) = if (fast(now)) 350L else 3000L
}
