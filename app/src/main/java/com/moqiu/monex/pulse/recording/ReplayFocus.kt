package com.moqiu.monex.pulse.recording

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import android.os.SystemClock
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal object ReplayFocus {
    @Volatile var observer: ((ForegroundSnapshot?, Long) -> Unit)? = null
}

internal fun Context.needsUsageAccess(): Boolean =
    PulsePreferences.currentMode(this) == WorkMode.Normal && usageDenied()

private fun Context.usageDenied() =
        getSystemService(AppOpsManager::class.java).checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) != AppOpsManager.MODE_ALLOWED

/** Reuse the live sampler. Only open a read-only fallback when monitoring is off. */
internal class GameWatch(private val app: Context, private val report: (Boolean, Long) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val home by lazy { app.homePackage() }
    private val usageStats by lazy { app.getSystemService(UsageStatsManager::class.java) }
    private val event = UsageEvents.Event()
    private val power = app.getSystemService(android.os.PowerManager::class.java)
    private val guard = app.getSystemService(android.app.KeyguardManager::class.java)
    private var cursor = System.currentTimeMillis() - 300_000
    private var resumed: ForegroundApp? = null
    @Volatile private var cached: Pair<String, Boolean>? = null
    private val observe: (ForegroundSnapshot?, Long) -> Unit = { view, time ->
        scope.launch { report(isGame(view?.smartForeground(app.packageName)), time) }
    }

    @Suppress("DEPRECATION")
    private fun isGame(target: ForegroundApp?): Boolean {
        if (target == null || !target.recordable(app.packageName, home)) return false
        val pkg = target.packageName
        return cached?.takeIf { it.first == pkg }?.second ?: runCatching {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            info.category == ApplicationInfo.CATEGORY_GAME || info.flags and ApplicationInfo.FLAG_IS_GAME != 0
        }.getOrDefault(false).also { cached = pkg to it }
    }

    private fun usage(): ForegroundApp? {
        if (app.usageDenied()) {
            resumed = null
            return null
        }
        val now = System.currentTimeMillis()
        val events = usageStats.queryEvents(cursor, now)
            ?: return null
        cursor = now
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED ->
                    resumed = ForegroundApp(event.packageName, event.className.orEmpty(), null)
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                    if (resumed?.packageName == event.packageName && resumed?.activity == event.className) resumed = null
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> resumed = null
            }
        }
        return resumed
    }

    fun start() {
        ReplayFocus.observer = observe
        scope.launch {
            var channel: MonitorSession? = null
            var previous: WorkMode? = null
            try {
                while (isActive) {
                    if (MonitorRuntime.state.value.running) {
                        channel?.close()
                        channel = null
                        MonitorRuntime.state.first { !it.running }
                        continue
                    }
                    val mode = PulsePreferences.currentMode(app)
                    if (mode != previous) {
                        channel?.close()
                        channel = null
                        previous = mode
                        resumed = null
                        cursor = System.currentTimeMillis() - 300_000
                    }
                    if (!power.isInteractive || guard.isKeyguardLocked) {
                        channel?.close()
                        channel = null
                        report(false, SystemClock.elapsedRealtimeNanos())
                    } else {
                        val at = SystemClock.elapsedRealtimeNanos()
                        val target = runCatching {
                            if (mode == WorkMode.Normal) usage()
                            else {
                                if (channel == null) channel = mode.backend()?.openMonitor {}
                                val focus = channel?.read(MonitorRead.Focus)
                                if (focus?.success == true)
                                    foregroundSnapshot(focus.output, emptyList()).smartForeground(app.packageName)
                                else {
                                    channel?.close()
                                    channel = null
                                    null
                                }
                            }
                        }.getOrNull()
                        report(isGame(target), at)
                    }
                    delay(950)
                }
            } finally { channel?.close() }
        }
    }

    fun stop() {
        if (ReplayFocus.observer === observe) ReplayFocus.observer = null
        scope.cancel()
    }
}
