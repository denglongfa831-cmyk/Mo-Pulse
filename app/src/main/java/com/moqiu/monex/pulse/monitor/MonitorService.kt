package com.moqiu.monex.pulse.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collectLatest
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.device.defaultPanelRate
import com.moqiu.monex.pulse.permissions.MonitorRead
import com.moqiu.monex.pulse.permissions.CommandResult
import java.util.concurrent.atomic.AtomicReference
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.permissions.MONITOR_CHANNEL
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.preferences.PulsePreferences
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MonitorService : Service() {
    private val mode by lazy { PulsePreferences(this).state.value.mode }
    private val backend get() = requireNotNull(mode.backend())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferences: OverlayPreferences
    private var batteries: BatteryPowerSampler? = null
    private lateinit var windows: HudWindows
    private val quick = QuickWindow(this) { limit, session ->
        if (session == null) beginRecording(fromWindow = true, limitSeconds = limit)
        else scope.launch { CaptureRecorder.stop(false, expectedSession = session) }
    }
    private var quickRequested = false
    private var shadeRequested = false
    private var recordRequested = false
    private var gameRecordRequested = false
    private var stopping = false
    private val smart by lazy { SmartPreferences.get(this).state }
    private var smartOnly = false
    private var continuity = MonitorContinuity()
    private var frameTarget: ForegroundApp? = null
    private var frameName: String? = null
    private var frameLayer: String? = null
    private var priorFrameNs = 0L
    private val home by lazy { homePackage() }
    private var panelApp: Pair<ForegroundApp, Long>? = null
    private var shownNotice: QuickNotice? = null

    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            panelApp = null
            val capture = CaptureRecorder.state.value
            if (capture.active) scope.launch { CaptureRecorder.pause(capture, SamplingState.Interference) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenOff, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        preferences = OverlayPreferences.get(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(MONITOR_CHANNEL, "性能监测", NotificationManager.IMPORTANCE_LOW),
        )
        windows = HudWindows(this, preferences) {
            if (CaptureRecorder.state.value.active) scope.launch { CaptureRecorder.stop(false) }
            else beginRecording(fromWindow = true)
        }
        scope.launch {
            MonitorRuntime.overlaySuppressed.collect { if (it) quick.close() }
        }
        scope.launch {
            // A new session cancels the previous deadline. Never let a late timer stop its successor.
            CaptureRecorder.state.map { it.session }.distinctUntilChanged().collectLatest { id ->
                val capture = CaptureRecorder.state.value
                val limit = capture.limitSeconds ?: return@collectLatest
                if (id == null || id != capture.session) return@collectLatest
                delay((capture.startedAt + limit * 1000L - elapsedMs()).coerceAtLeast(0))
                CaptureRecorder.stop(false, expectedSession = id)
            }
        }
        scope.launch { preferences.state.drop(1).collect { renderWindows(true) } }
        scope.launch {
            combine(MonitorRuntime.overlaySuppressed, MonitorRuntime.tileWindowsHidden) { safety, user -> safety || user }
                .distinctUntilChanged().drop(1).collect { renderWindows(true) }
        }
        scope.launch {
            CaptureRecorder.state.map { it.session to it.seconds }.distinctUntilChanged().collect {
                renderWindows(false)
                if (MonitorRuntime.state.value.running) refreshNotice()
            }
        }
        scope.launch {
            var accessAt = 0L
            while (isActive) {
                delay(500)
                if (MonitorRuntime.state.value.running) {
                    if (elapsedMs() >= accessAt) {
                        if (!requiredAccess()) break
                        accessAt = elapsedMs() + 5000
                    }
                    // Coroutine delays use uptime. Reconcile elapsed realtime after sleep.
                    val capture = CaptureRecorder.state.value
                    if (capture.active && capture.expired(elapsedMs())) {
                        CaptureRecorder.stop(false, expectedSession = capture.session)
                    }
                    if (capture.smart && capture.active) reconcileSmart()
                    CaptureRecorder.clock()
                    launch { CaptureRecorder.checkpoint() }
                    publishVisible()
                }
            }
        }
    }

    private suspend fun reconcileSmart(foreground: ForegroundApp? = null, at: Long = elapsedMs()) {
        if (stopping) return
        val owner = MonitorRuntime.state.value.id ?: return
        CaptureRecorder.reconcile(this, owner, foreground, at)
        if (!stopping && smartOnly && !smart.value.watching && !CaptureRecorder.state.value.active &&
            preferences.state.value.values.none(HudProfile::visible)) {
            preferences.resumeWanted = false
            stopping = true
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val restart = intent == null && preferences.resumeWanted && smart.value.watching
        when (if (restart) START else intent?.action) {
            QUICK -> {
                if (MonitorRuntime.state.value.running) openQuick(true)
                else if (MonitorRuntime.state.value.initializing) {
                    quickRequested = true
                    shadeRequested = true
                } else stopSelf()
            }
            STOP -> {
                quick.close()
                preferences.resumeWanted = false
                if (!stopping) {
                    stopping = true
                    scope.launch { CaptureRecorder.stop(false); stopSelf() }
                }
            }
            UNLOCK -> {
                preferences.unlockAll()
                if (!MonitorRuntime.state.value.running) stopSelf()
            }
            RECORD_STOP -> {
                scope.launch { CaptureRecorder.stop(false) }
                if (!MonitorRuntime.state.value.running) stopSelf()
            }
            RECORD_START -> if (MonitorRuntime.state.value.running) beginRecording() else stopSelf()
            RECORD_GAME -> if (MonitorRuntime.state.value.running) beginRecording(fromWindow = true) else stopSelf()
            START -> {
                val state = MonitorRuntime.state.value
                if (!state.running && !state.initializing) smartOnly = restart || intent?.getBooleanExtra("smartOnly", false) == true
                if (intent?.getBooleanExtra("quick", false) == true) {
                    if (state.running) openQuick(false) else quickRequested = true
                }
                if (intent?.getBooleanExtra("record", false) == true) {
                    recordRequested = true
                    gameRecordRequested = intent.getBooleanExtra("fromGame", false)
                }
                if (!state.running && !state.initializing) {
                    try {
                        val notice = notification()
                        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                        else startForeground(NOTIFICATION, notice)
                        verifyAndBegin()
                    } catch (e: Exception) {
                        MonitorDiagnostics.event("service/start", "${e.javaClass.simpleName} ${e.message.orEmpty()}")
                        MonitorRuntime.set(MonitorRuntime.state.value.copy(message = "系统拒绝前台服务启动，请回到监测页重试"))
                        stopSelf()
                    }
                } else if (state.running && recordRequested) beginRecording(gameRecordRequested)
            }
            else -> stopSelf()
        }
        return if (!stopping && smart.value.watching) START_STICKY else START_NOT_STICKY
    }

    private fun openQuick(fromShade: Boolean) {
        if (stopping) return
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请允许 MoPulse 显示在其他应用上层", Toast.LENGTH_SHORT).show()
            return
        }
        if (!requiredAccess()) return
        if (MonitorRuntime.overlaySuppressed.value || getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) {
            Toast.makeText(this, "请解锁屏幕并完成显示确认后重试", Toast.LENGTH_SHORT).show()
            return
        }
        // Service PendingIntents do not collapse every vendor's shade. Never launch a trampoline.
        if (fromShade) scope.launch {
            val result = backend.collapseShade()
            if (!result.success) MonitorDiagnostics.event("quick/shade", "系统未允许收起通知栏")
        }
        quick.show()
    }

    private fun beginRecording(fromWindow: Boolean = false, limitSeconds: Long? = null) {
        val state = MonitorRuntime.state.value
        val owner = state.id ?: return
        if (stopping || !requiredAccess()) return
        smartOnly = false
        recordRequested = false
        // A tile or quick panel can disappear before the first recording probe runs.
        val prior = panelApp?.takeIf { fromWindow && elapsedMs() - it.second in 0..1500 }?.first
        scope.launch { CaptureRecorder.start(this@MonitorService, owner, fromWindow, limitSeconds, prior) }
    }

    private fun receiveFocus(capture: CaptureState, view: ForegroundSnapshot?, at: Long, name: String?) {
        // Database work is serialized by the recorder and never stalls the live frame reader.
        scope.launch {
            panelApp = view?.takeIf { it.shadeFocused(packageName) }
                ?.candidate(packageName, home, external = true)?.let { it to at / 1_000_000 }
            val layer = frameLayer.takeIf { frameTarget?.packageName == view?.focused?.packageName }
            if (capture.active) {
                if (view == null) CaptureRecorder.pause(capture, SamplingState.Interference, at)
                else CaptureRecorder.observe(capture, view, packageName, home, name, at)
            }
            if (smart.value.watching && view != null) {
                reconcileSmart(view.smartForeground(packageName, layer), at / 1_000_000)
            }
        }
    }

    private fun verifyAndBegin() {
        if (PulsePreferences(this).state.value.mode.admitsMonitor().not()) {
            failAndStop("未验证特权连接，未开启监测")
            return
        }
        if (!requiredAccess()) return
        MonitorRuntime.set(MonitorState(initializing = true))
        scope.launch(Dispatchers.IO) {
            MonitorDiagnostics.event("service/session", "开始新的 ${mode.label} 监测会话")
            val session = backend.openMonitor { MonitorDiagnostics.event("session/open", it) }
            if (session == null) {
                MonitorDiagnostics.checkpoint(this@MonitorService)
                withContext(Dispatchers.Main.immediate) { failAndStop("无法建立已授权的 ${mode.label} 连接，监测已停止") }
                return@launch
            }
            val active = withContext(Dispatchers.Main.immediate) {
                if (stopping) return@withContext false
                begin()
                preferences.resumeWanted = true
                renderWindows(true)
                refreshNotice(force = true)
                if (quickRequested) {
                    openQuick(shadeRequested)
                    quickRequested = false
                    shadeRequested = false
                }
                if (recordRequested) beginRecording(gameRecordRequested)
                true
            }
            if (active) collectFrames(MonitorChannel(session)) else session.close()
        }
    }

    private fun failAndStop(message: String) {
        stopping = true
        MonitorDiagnostics.event("service/stop", message)
        MonitorRuntime.set(MonitorRuntime.state.value.copy(message = message))
        stopSelf()
    }

    private fun requiredAccess(): Boolean {
        val checks = ProfessionalAccess.read(this)
        if (checks.confirmed && checks.systemReady && mode.admitsMonitor() && PulsePreferences(this).state.value.mode == mode) return true
        val problem = checks.missing().joinToString("、").ifEmpty { "专业模式确认" }
        failAndStop("请重新配置 $problem，监测已停止")
        return false
    }

    private suspend fun collectFrames(initial: MonitorChannel) {
        var next: MonitorChannel? = initial
        var failures = 0
        while (scope.isActive) {
            val channel = next
            next = null
            if (channel != null) {
                try {
                    FrameSampler(this, channel).run(::receiveFocus) { pulse ->
                        val at = SystemClock.elapsedRealtimeNanos()
                        scope.launch { receiveFrames(pulse, at) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val capture = CaptureRecorder.state.value
                    if (capture.active) runCatching {
                        CaptureRecorder.pause(capture, SamplingState.Uncertain)
                        if (capture.smart) CaptureRecorder.stop(true, expectedSession = capture.session)
                    }
                    MonitorDiagnostics.event("fps/reconnect", "${e.javaClass.simpleName} ${e.message.orEmpty()}", 3500)
                } finally {
                    channel.close()
                }
            }
            if (!mode.admitsMonitor()) {
                withContext(Dispatchers.Main.immediate) { failAndStop("连接已中断，请重新授权") }
                return
            }
            delay(1700)
            next = backend.openMonitor { MonitorDiagnostics.event("fps/session", it, 3500) }?.let(::MonitorChannel)
            failures = if (next == null) failures + 1 else 0
            if (failures >= 3 && smart.value.watching && !CaptureRecorder.state.value.active) {
                withContext(Dispatchers.Main.immediate) { failAndStop("${mode.label} 连接已失效，请重新授权") }
                return
            }
        }
        next?.close()
    }

    private fun receiveFrames(reading: FramePulse, at: Long) {
        val id = MonitorRuntime.state.value.id ?: return
        val sameTarget = reading.target == frameTarget
        val start = priorFrameNs.takeIf { sameTarget && it > 0 }
        priorFrameNs = at
        frameTarget = reading.target
        frameName = reading.name
        frameLayer = reading.layer
        continuity.frames(reading, at)
        publishVisible()
        publishSample(MonitorSample(id, at, reading.target, reading.name, reading.layer, reading.source,
            reading.stats.liveFps, reading.batch.intervalsMs, reading.batch.stutters, reading.batch.gap,
            reading.reason, null, PowerDirection.Unknown, null, null, "",
            powerAttempt = false, frameWindowStartNs = reading.batch.countWindowNs?.let {
                (reading.batch.countEndNs ?: at) - it
            } ?: start,
            countedWindowNs = reading.batch.countWindowNs, frameTimestampsNs = reading.batch.timestampsNs,
            frameElapsedOffsetNs = reading.batch.elapsedOffsetNs))
    }

    private fun receiveBattery(reading: PowerReading, at: Long) {
        val id = MonitorRuntime.state.value.id ?: return
        continuity.battery(reading, at)
        publishVisible()
        publishSample(MonitorSample(id, at, frameTarget, frameName, null, null,
            null, emptyList(), emptyList(), false, "", reading.watts, reading.direction, reading.temperatureC,
            reading.source, reading.reason, frameAttempt = false, currentMa = reading.currentMa,
            voltageV = reading.voltageV, averagedPowerSeconds = reading.averagedSeconds,
            currentAtNs = reading.currentAtNs, voltageAtNs = reading.voltageAtNs,
            temperatureAtNs = reading.temperatureAtNs, powerAtNs = reading.powerAtNs, powerStartNs = reading.powerStartNs))
    }

    private fun publishSample(sample: MonitorSample) {
        MonitorRuntime.add(sample)
        val session = CaptureRecorder.state.value.session ?: return
        scope.launch { CaptureRecorder.tick(session, sample) }
    }

    private fun publishVisible() {
        val previous = MonitorRuntime.state.value
        if (!previous.running) return
        val (frames, power) = continuity.visible(SystemClock.elapsedRealtimeNanos())
        val hz = defaultPanelRate(this)
        MonitorRuntime.set(previous.copy(seconds = (elapsedMs() - previous.startedAt) / 1000L,
            frames = frames, power = power, refreshHz = hz))
        renderWindows()
    }

    private fun begin() {
        val started = elapsedMs()
        val id = UUID.randomUUID().toString()
        MonitorRuntime.resetHistory()
        continuity = MonitorContinuity()
        MonitorRuntime.set(MonitorState(id, started))
        scope.launch { smart.collect { reconcileSmart() } }
        val battery = BatteryPowerSampler(this).also { batteries = it }
        runCatching { battery.start() }.onFailure { MonitorDiagnostics.event("power/register", "${it.javaClass.simpleName} ${it.message.orEmpty()}") }
        val freshNodes = AtomicReference<Pair<CommandResult, Long>?>(null)
        scope.launch(Dispatchers.IO) { readPowerNodes(freshNodes) }
        scope.launch(Dispatchers.IO) {
            var checkpointAt = 0L
            while (isActive) {
                val begin = elapsedMs()
                val reading = try {
                    val nodes = freshNodes.getAndSet(null)
                    battery.read(nodes?.first, nodes?.second)
                } catch (e: Exception) {
                    MonitorDiagnostics.event("power/failure", "${e.javaClass.simpleName} ${e.message.orEmpty()}", 4500)
                    PowerReading(reason = "电池采样失败")
                }
                val at = SystemClock.elapsedRealtimeNanos()
                withContext(Dispatchers.Main.immediate) { receiveBattery(reading, at) }
                if (elapsedMs() >= checkpointAt) {
                    MonitorDiagnostics.checkpoint(this@MonitorService)
                    checkpointAt = elapsedMs() + 5000
                }
                delay((900 - (elapsedMs() - begin)).coerceAtLeast(180))
            }
        }
    }

    private suspend fun readPowerNodes(results: AtomicReference<Pair<CommandResult, Long>?>) {
        while (scope.isActive) {
            val channel = backend.openMonitor { MonitorDiagnostics.event("power/session", it, 4500) }
                ?.let(::MonitorChannel)
            if (channel != null) {
                try {
                    while (scope.isActive) {
                        val started = elapsedMs()
                        val reading = channel.read(MonitorRead.Battery)
                        results.set(reading to SystemClock.elapsedRealtimeNanos())
                        val period = if (reading.success) 850 else 1500
                        delay((period - (elapsedMs() - started)).coerceAtLeast(200))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    MonitorDiagnostics.event("power/reconnect", "${e.javaClass.simpleName} ${e.message.orEmpty()}", 4500)
                } finally { channel.close() }
            }
            delay(2400)
        }
    }

    private fun renderWindows(force: Boolean = false) {
        val previous = MonitorRuntime.windows.value
        windows.reconcile(MonitorRuntime.state.value, MonitorRuntime.chart.value, CaptureRecorder.state.value,
            MonitorRuntime.overlaySuppressed.value || MonitorRuntime.tileWindowsHidden.value, force)
        if (previous.allowed != MonitorRuntime.windows.value.allowed) {
            MonitorDiagnostics.event("hud/permission", "系统悬浮窗授权 ${MonitorRuntime.windows.value.allowed}")
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        MonitorDiagnostics.event("service/task", "最近任务移除；悬浮窗授权=${Settings.canDrawOverlays(this)}")
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        renderWindows(true)
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        quick.close()
        scope.cancel()
        MonitorDiagnostics.event("service/closed", "监测服务已销毁；释放采样与悬浮窗")
        CoroutineScope(Dispatchers.IO).launch { MonitorDiagnostics.checkpoint(this@MonitorService) }
        batteries?.close()
        batteries = null
        windows.close()
        MonitorRuntime.state.value.id?.let { id ->
            CoroutineScope(Dispatchers.IO).launch { CaptureRecorder.stop(true, id) }
        }
        val current = MonitorRuntime.state.value
        MonitorRuntime.set(current.copy(id = null, initializing = false,
            frames = current.frames.copy(stats = current.frames.stats.copy(liveFps = null, liveMs = null), reason = "监测已停止"),
            power = PowerReading(reason = "监测已停止")))
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun refreshNotice(force: Boolean = false) {
        val presentation = quickNotice(MonitorRuntime.state.value, CaptureRecorder.state.value)
        if (!force && presentation == shownNotice) return
        shownNotice = presentation
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(presentation)) }
    }

    private fun notification(presentation: QuickNotice = quickNotice(MonitorRuntime.state.value, CaptureRecorder.state.value)): Notification {
        val panel = PendingIntent.getService(this, 105,
            Intent(this, MonitorService::class.java).setAction(QUICK), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, MONITOR_CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor_status).setContentTitle(presentation.title)
            .setContentText(presentation.text)
            .setContentIntent(panel).setOngoing(true).setOnlyAlertOnce(true)
            .setColor(0xff007aff.toInt()).setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        internal const val START = "com.moqiu.monex.pulse.monitor.START"
        internal const val STOP = "com.moqiu.monex.pulse.monitor.STOP"
        internal const val UNLOCK = "com.moqiu.monex.pulse.monitor.UNLOCK"
        internal const val RECORD_START = "com.moqiu.monex.pulse.monitor.RECORD_START"
        internal const val RECORD_STOP = "com.moqiu.monex.pulse.monitor.RECORD_STOP"
        internal const val RECORD_GAME = "com.moqiu.monex.pulse.monitor.RECORD_GAME"
        private const val QUICK = "com.moqiu.monex.pulse.monitor.QUICK"
        private const val NOTIFICATION = 3091
    }
}

internal data class QuickNotice(val title: String, val text: String, val recording: Boolean)

internal fun quickNotice(monitor: MonitorState, capture: CaptureState): QuickNotice {
    val status = when {
        capture.active -> "记录中 · ${elapsedLabel(capture.seconds)}"
        monitor.running -> "监测中"
        else -> "正在启动监测"
    }
    return QuickNotice("MoPulse", "$status  ·  轻点打开快捷控制", capture.active)
}
