package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.recording.*
import android.app.NotificationChannel
import android.app.NotificationManager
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import com.moqiu.monex.pulse.device.defaultPanelRate
import com.moqiu.monex.pulse.permissions.MonitorRead
import com.moqiu.monex.pulse.permissions.CommandResult
import kotlinx.coroutines.channels.Channel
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
    private val mode by lazy { PulsePreferences.currentMode(this) }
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
    private val smart by lazy { SmartPreferences.get(this).effective }
    private var smartOnly = false
    private var continuity = MonitorContinuity()
    @Volatile private var frameTarget: ForegroundApp? = null
    private var frameName: String? = null
    private var frameLayer: String? = null
    private var priorFrameNs = 0L
    private var runtimeAt = 0L
    private var runtimePkg: String? = null
    private var peakPss: Double? = null
    private var memoryPkg: String? = null
    private val home by lazy { homePackage() }
    private var panelApp: Pair<ForegroundApp, Long>? = null

    private val frameWake = Channel<Unit>(Channel.CONFLATED)
    private val interactive = MutableStateFlow(true)
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            interactive.value = intent.action != Intent.ACTION_SCREEN_OFF
            frameWake.trySend(Unit)
            if (interactive.value) return
            panelApp = null
            val capture = CaptureRecorder.state.value
            if (capture.active) scope.launch { CaptureRecorder.pause(capture, SamplingState.Interference) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        interactive.value = getSystemService(android.os.PowerManager::class.java).isInteractive
        registerReceiver(screenOff, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, RECEIVER_NOT_EXPORTED)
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
            }
        }
        scope.launch {
            var accessAt = 0L
            while (isActive) {
                if (!interactive.value && !CaptureRecorder.state.value.active) awaitMonitoring()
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
                    if (capture.active) {
                        CaptureRecorder.clock()
                        launch { CaptureRecorder.checkpoint() }
                    }
                    publishVisible()
                }
            }
        }
    }

    private suspend fun reconcileSmart(foreground: ForegroundApp? = null, at: Long = elapsedMs()) {
        if (stopping) return
        val owner = MonitorRuntime.state.value.id ?: return
        CaptureRecorder.reconcile(this, owner, foreground, at)
        if (!stopping && smartOnly && GameProfiles.all.value[GameProfiles.active.value]?.hud != true && !smart.value.watching && !CaptureRecorder.state.value.active &&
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
                        val notice = pulseNotification(true)
                        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTICE_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                        else startForeground(NOTICE_ID, notice)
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
        ReplayFocus.observer?.invoke(view, at)
        // Database work is serialized by the recorder and never stalls the live frame reader.
        scope.launch {
            panelApp = view?.takeIf { it.shadeFocused(packageName) }
                ?.candidate(packageName, home, external = true)?.let { it to at / 1_000_000 }
            val layer = frameLayer.takeIf { frameTarget?.packageName == view?.focused?.packageName }
            if (capture.active) {
                if (view == null) CaptureRecorder.pause(capture, SamplingState.Interference, at)
                else CaptureRecorder.observe(capture, view, packageName, home, name, at)
            }
            if ((smart.value.watching || capture.smart) && view != null) {
                reconcileSmart(view.smartForeground(packageName, layer), at / 1_000_000)
            }
        }
    }

    private fun verifyAndBegin() {
        if (PulsePreferences.currentMode(this).admitsMonitor().not()) {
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
                refreshNotice()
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
        if (checks.confirmed && checks.systemReady && mode.admitsMonitor() && PulsePreferences.currentMode(this) == mode) return true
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
                    FrameSampler(this, channel, interactive, frameWake).run(::receiveFocus) { pulse ->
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
        publishSample(MonitorSample(id, at, reading.target, reading.name, reading.layer, reading.source,
            reading.stats.liveFps, reading.batch.intervalsMs, reading.batch.stutters, reading.batch.gap,
            reading.reason, null, PowerDirection.Unknown, null, null, "",
            powerAttempt = false, frameWindowStartNs = reading.batch.countWindowNs?.let {
                (reading.batch.countEndNs ?: at) - it
            } ?: start,
            countedWindowNs = reading.batch.countWindowNs, frameTimestampsNs = reading.batch.timestampsNs,
            frameElapsedOffsetNs = reading.batch.elapsedOffsetNs))
        publishVisible()
    }

    private fun receiveBattery(reading: PowerReading, at: Long, hardware: Hardware?, energy: Long?) {
        val id = MonitorRuntime.state.value.id ?: return
        continuity.battery(reading, at)
        val pkg = frameTarget?.takeIf { it.recordable(packageName,home) }?.packageName
        val state = MonitorRuntime.state.value
        val sample = MonitorSample(id, at, frameTarget, frameName, null, null,
            null, emptyList(), emptyList(), false, "", reading.watts, reading.direction, reading.temperatureC,
            reading.source, reading.reason, frameAttempt = false, currentMa = reading.currentMa,
            voltageV = reading.voltageV, averagedPowerSeconds = reading.averagedSeconds,
            currentAtNs = reading.currentAtNs, voltageAtNs = reading.voltageAtNs,
            temperatureAtNs = reading.temperatureAtNs, powerAtNs = reading.powerAtNs, powerStartNs = reading.powerStartNs,
            hardware = hardware)
        val live = MonitorRuntime.chart.value + sample
        val efficiency = liveEfficiency(live,at,pkg)
        publishSample(sample.copy(perWatt = efficiency?.fpsW))
        if (memoryPkg != pkg) {
            memoryPkg = pkg
            peakPss = null
        }
        hardware?.pss?.takeIf { hardware.pkg == pkg }?.let { peakPss = maxOf(it,peakPss ?: it) }
        val recent = live.asReversed().asSequence().takeWhile { at-it.elapsedNs <= 12_000_000_000L }
            .mapNotNull { it.hardware }.filter { it.pkg == pkg }.toList()
        val h = recent.firstOrNull()?.takeIf { at-it.at < 4_000_000_000L }
        val visible = h?.copy(pss = recent.firstNotNullOfOrNull { it.pss }, self = recent.firstNotNullOfOrNull { it.self },
            cpuC = recent.firstNotNullOfOrNull { it.cpuC.takeIf { _ -> at-it.at < 5_000_000_000L } },
            gpuC = recent.firstNotNullOfOrNull { it.gpuC.takeIf { _ -> at-it.at < 5_000_000_000L } })
        val estimate = when {
            pkg == null || reading.direction != PowerDirection.Discharging || reading.watts == null -> {
                runtimeAt = 0L
                null
            }
            runtimePkg != pkg || at >= runtimeAt -> {
                runtimePkg = pkg
                runtimeAt = at + 12_000_000_000L
                forecast(live,energy,at)
            }
            else -> state.hours
        }
        // Keep a labelled, display-only snapshot while the user returns to the monitor.
        // Never put historical values into new samples, live overlays or exported statistics.
        val recentEnergy = when {
            reading.direction != PowerDirection.Discharging || reading.watts == null -> null
            pkg != null && efficiency != null -> RecentEnergy(at, frameName ?: pkg, efficiency, estimate)
            pkg == null -> state.recentEnergy?.takeIf { at - it.at in 0..60_000_000_000L }
            else -> null
        }
        MonitorRuntime.set(state.copy(hardware = visible, efficiency = efficiency, hours = estimate,
            recentEnergy = recentEnergy, peakPss = peakPss))
        publishVisible()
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
        val seconds = (elapsedMs() - previous.startedAt) / 1000L
        if (previous.seconds == seconds && previous.frames == frames && previous.power == power && previous.refreshHz == hz) return
        MonitorRuntime.set(previous.copy(seconds = seconds,
            frames = frames, power = power, refreshHz = hz))
        renderWindows()
    }

    private suspend fun awaitMonitoring() {
        combine(interactive, CaptureRecorder.state) { screen, capture -> screen || capture.active }.first { it }
    }

    private fun begin() {
        val started = elapsedMs()
        val id = UUID.randomUUID().toString()
        MonitorRuntime.resetHistory()
        continuity = MonitorContinuity()
        MonitorRuntime.set(MonitorState(id, started))
        scope.launch {
            GameProfiles.active.drop(1).collect {
                renderWindows(true)
                // The effective recording policy is updated by the same foreground transition.
                launch { delay(50); reconcileSmart() }
            }
        }
        scope.launch { smart.collect { reconcileSmart() } }
        val battery = BatteryPowerSampler(this).also { batteries = it }
        runCatching { battery.start() }.onFailure { MonitorDiagnostics.event("power/register", "${it.javaClass.simpleName} ${it.message.orEmpty()}") }
        scope.launch(Dispatchers.IO) {
            var channel: MonitorChannel? = null
            val hardware = HardwareSampler(this@MonitorService)
            val energyGauge = getSystemService(android.os.BatteryManager::class.java)
            var energy: Long? = null
            var nextEnergy = 0L
            var nextNode = 0L
            var checkpointAt = 0L
            try {
                while (isActive) {
                    if (!interactive.value && !CaptureRecorder.state.value.active) {
                        channel?.close()
                        channel = null
                        awaitMonitoring()
                    }
                    val begin = elapsedMs()
                    if (begin >= nextEnergy) {
                        energy = runCatching { energyGauge.getLongProperty(android.os.BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER) }.getOrNull()
                        nextEnergy = begin + 15000
                    }
                    val target = frameTarget?.takeIf { it.recordable(packageName, home) }?.packageName
                    val hw = try { channel?.let { hardware.sample(it, target) } }
                        catch (e: Exception) { channel?.close(); channel = null; null }
                    var result: CommandResult? = null
                    var midpoint: Long? = null
                    if (begin >= nextNode) {
                        try {
                            if (channel == null) channel = backend.openMonitor {
                                MonitorDiagnostics.event("power/session", it, 4500)
                            }?.let(::MonitorChannel)
                            val start = SystemClock.elapsedRealtimeNanos()
                            val nodes = channel?.read(MonitorRead.Battery)
                            midpoint = nodeMidpoint(start, SystemClock.elapsedRealtimeNanos())
                            if (midpoint != null) result = nodes
                            if (nodes?.success != true) nextNode = elapsedMs() + 1500
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            channel?.close()
                            channel = null
                            nextNode = elapsedMs() + 2400
                            MonitorDiagnostics.event("power/reconnect", e.javaClass.simpleName, 4500)
                        }
                    }
                    val reading = runCatching { battery.read(result, midpoint) }.getOrElse {
                        MonitorDiagnostics.event("power/failure", it.javaClass.simpleName, 4500)
                        PowerReading(reason = "电池采样失败")
                    }
                    val at = SystemClock.elapsedRealtimeNanos()
                    withContext(Dispatchers.Main.immediate) { receiveBattery(reading, at, hw, energy) }
                    if (elapsedMs() >= checkpointAt) {
                        MonitorDiagnostics.checkpoint(this@MonitorService)
                        checkpointAt = elapsedMs() + 5000
                    }
                    delay((850 - (elapsedMs() - begin)).coerceAtLeast(180))
                }
            } finally { channel?.close() }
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
        MonitorRuntime.set(current.copy(id = null, initializing = false, hardware = null, efficiency = null, hours = null, peakPss = null,
            frames = current.frames.copy(stats = current.frames.stats.copy(liveFps = null, liveMs = null), reason = "监测已停止"),
            power = PowerReading(reason = "监测已停止")))
        val recording = videoState.value.phase != Phase.Idle
        stopForeground(if (recording) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        if (recording) runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTICE_ID, pulseNotification(false))
        }
        super.onDestroy()
    }

    private fun refreshNotice() {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTICE_ID, pulseNotification(true)) }
    }

    companion object {
        internal const val START = "com.moqiu.monex.pulse.monitor.START"
        internal const val STOP = "com.moqiu.monex.pulse.monitor.STOP"
        internal const val UNLOCK = "com.moqiu.monex.pulse.monitor.UNLOCK"
        internal const val RECORD_START = "com.moqiu.monex.pulse.monitor.RECORD_START"
        internal const val RECORD_STOP = "com.moqiu.monex.pulse.monitor.RECORD_STOP"
        internal const val RECORD_GAME = "com.moqiu.monex.pulse.monitor.RECORD_GAME"
        internal const val QUICK = "com.moqiu.monex.pulse.monitor.QUICK"
    }
}
