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

internal fun Context.usageDenied() =
        getSystemService(AppOpsManager::class.java).checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) != AppOpsManager.MODE_ALLOWED

/** Reuse the live sampler. Only open a read-only fallback when monitoring is off. */
internal class GameWatch(private val app: Context, private val report: (String?, Boolean, Long) -> Unit) {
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
        scope.launch { emitFocus(view?.smartForeground(app.packageName), time) }
    }

    private fun emitFocus(target: ForegroundApp?, at: Long) {
        val pkg = target?.packageName
        val valid = target != null && target.recordable(app.packageName, home) &&
            GameProfiles.replay(app).accepts(target.packageName, isGame(target))
        val obscured = pkg == null || pkg.endsWith(".systemui") || pkg == app.packageName &&
            target?.activity?.endsWith("ReplayConsent") == true
        GameProfiles.observe(app, pkg, obscured || pkg == app.packageName &&
            target?.activity?.endsWith("ScreenDialog") == true || pkg?.endsWith(".permissioncontroller") == true, at)
        report(pkg?.takeIf { valid }, obscured, at)
    }

    @Suppress("DEPRECATION")
    private fun isGame(target: ForegroundApp?): Boolean {
        if (target == null || !target.recordable(app.packageName, home)) return false
        val pkg = target.packageName
        return cached?.takeIf { it.first == pkg }?.second ?: runCatching {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            info.isReplayGame()
        }.getOrDefault(false).also { cached = pkg to it }
    }

    private fun usage(sampleAt: Long): ForegroundApp? {
        var interrupted = false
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
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (resumed != null && resumed?.packageName != event.packageName) interrupted = true
                    resumed = ForegroundApp(event.packageName, event.className.orEmpty(), null)
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                    if (resumed?.packageName == event.packageName && resumed?.activity == event.className) { interrupted = true; resumed = null }
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> resumed = null
            }
        }
        // A quick out-and-back between samples must invalidate the entire tentative tail.
        if (interrupted) report(null, true, sampleAt - 1)
        return resumed
    }

    private var retry = ChannelRetry()
    private var reconnectAt = 0L

    private suspend fun connect(mode: WorkMode, now: Long): MonitorSession? {
        if (mode == WorkMode.Adb) {
            if (AdbCommands.link.value.verified) return AdbCommands.openMonitor {}
            if (now >= reconnectAt) {
                reconnectAt = now + 120_000
                withContext(Dispatchers.Main) { AdbSession.reconnect(app) }
            }
        }
        if (mode != WorkMode.Root || !retry.ready(now)) return null
        if (!RootCommands.hasSu()) {
            retry.failed(now)
            return null
        }
        var rejected = false
        val session = RootCommands.openMonitor { reason ->
            if (!reason.startsWith("启动 ")) rejected = true
        }
        if (session == null) retry.failed(now, rejected) else retry = ChannelRetry()
        return session
    }

    private val wake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    fun screenChanged() { wake.trySend(Unit) }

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
                        retry = ChannelRetry()
                        reconnectAt = 0
                        if (mode == WorkMode.Adb) AdbCommands.watchShizuku(true)
                        resumed = null
                        cursor = System.currentTimeMillis() - 300_000
                    }
                    if (!power.isInteractive || guard.isKeyguardLocked) {
                        channel?.close()
                        channel = null
                        report(null, true, SystemClock.elapsedRealtimeNanos())
                    } else {
                        val at = SystemClock.elapsedRealtimeNanos()
                        val target = runCatching {
                            if (channel == null) channel = connect(mode, SystemClock.elapsedRealtime())
                            val focus = channel?.read(MonitorRead.Focus)
                            if (focus?.success == true)
                                foregroundSnapshot(focus.output, emptyList()).smartForeground(app.packageName)
                            else {
                                if (channel != null && mode == WorkMode.Root) retry.failed(SystemClock.elapsedRealtime())
                                channel?.close()
                                channel = null
                                null
                            }
                        }.getOrNull() ?: runCatching { usage(at) }.getOrNull()
                        emitFocus(target, at)
                    }
                    if (!power.isInteractive || guard.isKeyguardLocked) {
                        withTimeoutOrNull(60_000) { wake.receive() }
                    } else delay(if (videoState.value.replay) 950 else 1500)
                }
            } finally { channel?.close() }
        }
    }

    fun stop() {
        if (ReplayFocus.observer === observe) ReplayFocus.observer = null
        scope.cancel()
    }
}

@Suppress("DEPRECATION")
internal fun ApplicationInfo.isReplayGame() =
    category == ApplicationInfo.CATEGORY_GAME || flags and ApplicationInfo.FLAG_IS_GAME != 0
