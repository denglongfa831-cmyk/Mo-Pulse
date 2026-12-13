package com.moqiu.monex.pulse.monitor

import android.app.Notification
import android.app.ActivityOptions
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
import com.moqiu.monex.pulse.MainActivity
import com.moqiu.monex.pulse.QuickControlActivity
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.device.defaultPanelRate
import com.moqiu.monex.pulse.permissions.RootCommands
import com.moqiu.monex.pulse.permissions.MonitorRead
import com.moqiu.monex.pulse.permissions.CommandResult
import java.util.concurrent.atomic.AtomicReference
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.permissions.MONITOR_CHANNEL
import com.moqiu.monex.pulse.permissions.WorkMode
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferences: OverlayPreferences
    private var batteries: BatteryPowerSampler? = null
    private lateinit var windows: HudWindows
    private var recordRequested = false
    private var gameRecordRequested = false
    private var stopping = false
    private var continuity = MonitorContinuity()
    private var frameTarget: ForegroundApp? = null
    private var frameName: String? = null
    private var priorFrameNs = 0L
    private var lastExternal = FramePulse()
    private var lastExternalAt = 0L
    private var shownNotice: QuickNotice? = null
    private var noticeAt = 0L

    override fun onCreate() {
        super.onCreate()
        preferences = OverlayPreferences.get(this)
        windows = HudWindows(this, preferences) {
            if (CaptureRecorder.state.value.active) scope.launch { CaptureRecorder.stop(false) }
            else beginRecording(fromWindow = true)
        }
        scope.launch { preferences.state.drop(1).collect { renderWindows(true) } }
        scope.launch {
            combine(MonitorRuntime.overlaySuppressed, MonitorRuntime.tileWindowsHidden) { safety, user -> safety || user }
                .distinctUntilChanged().drop(1).collect { renderWindows(true) }
        }
        scope.launch {
            var wasRecording = false
            CaptureRecorder.state.collect { state ->
                renderWindows(false)
                if (MonitorRuntime.state.value.running && wasRecording != state.active) {
                    wasRecording = state.active
                    refreshNotice(force = true)
                }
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
                    CaptureRecorder.clock()
                    launch { CaptureRecorder.checkpoint() }
                    publishVisible()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> {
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
                if (intent.getBooleanExtra("record", false)) {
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
        return START_NOT_STICKY
    }

    private fun beginRecording(fromWindow: Boolean = false) {
        val state = MonitorRuntime.state.value
        val owner = state.id ?: return
        if (stopping || !requiredAccess()) return
        recordRequested = false
        val source = lastExternal.takeIf { fromWindow && elapsedMs() - lastExternalAt < 12_000 }
        scope.launch { CaptureRecorder.start(this@MonitorService, owner, source?.target, source?.name) }
    }

    private fun verifyAndBegin() {
        if (PulsePreferences(this).state.value.mode != WorkMode.Root) {
            failAndStop("当前不是 Root 模式，未开启监测")
            return
        }
        if (!requiredAccess()) return
        MonitorRuntime.set(MonitorState(initializing = true))
        scope.launch(Dispatchers.IO) {
            MonitorDiagnostics.event("service/session", "开始新的 Root 监测会话")
            val session = RootCommands.openMonitor { MonitorDiagnostics.event("root/open", it) }
            if (session == null) {
                MonitorDiagnostics.checkpoint(this@MonitorService)
                withContext(Dispatchers.Main.immediate) { failAndStop("无法建立已授权的 Root 连接，监测已停止") }
                return@launch
            }
            val active = withContext(Dispatchers.Main.immediate) {
                if (stopping) return@withContext false
                begin()
                preferences.resumeWanted = true
                renderWindows(true)
                refreshNotice(force = true)
                if (recordRequested) beginRecording(gameRecordRequested)
                true
            }
            if (active) collectFrames(MonitorChannel(session)) else session.close()
        }
    }

    private fun failAndStop(message: String) {
        MonitorDiagnostics.event("service/stop", message)
        MonitorRuntime.set(MonitorRuntime.state.value.copy(message = message))
        stopSelf()
    }

    private fun requiredAccess(): Boolean {
        val checks = ProfessionalAccess.read(this)
        if (checks.confirmed && checks.systemReady && PulsePreferences(this).state.value.mode == WorkMode.Root) return true
        val problem = checks.missing().joinToString("、").ifEmpty { "专业模式确认" }
        failAndStop("请重新配置 $problem，监测已停止")
        return false
    }

    private suspend fun collectFrames(initial: MonitorChannel) {
        var next: MonitorChannel? = initial
        while (scope.isActive) {
            val root = next
            next = null
            if (root != null) {
                try {
                    FrameSampler(this, root).run { pulse ->
                        val at = SystemClock.elapsedRealtimeNanos()
                        scope.launch { receiveFrames(pulse, at) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    MonitorDiagnostics.event("fps/reconnect", "${e.javaClass.simpleName} ${e.message.orEmpty()}", 3500)
                } finally {
                    root.close()
                }
            }
            delay(1700)
            next = RootCommands.openMonitor { MonitorDiagnostics.event("fps/root", it, 3500) }?.let(::MonitorChannel)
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
        continuity.frames(reading, at)
        if (reading.target != null) {
            lastExternal = reading
            lastExternalAt = at / 1_000_000
        }
        publishVisible()
        publishSample(MonitorSample(id, at, reading.target, reading.name, reading.layer, reading.source,
            reading.stats.liveFps, reading.batch.intervalsMs, reading.batch.stutters, reading.batch.gap,
            reading.reason, null, PowerDirection.Unknown, null, null, "",
            powerAttempt = false, frameWindowStartNs = reading.batch.countWindowNs?.let { at - it } ?: start,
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
            temperatureAtNs = reading.temperatureAtNs, powerAtNs = reading.powerAtNs))
    }

    private fun publishSample(sample: MonitorSample) {
        MonitorRuntime.add(sample)
        if (CaptureRecorder.state.value.active) scope.launch { CaptureRecorder.tick(sample) }
    }

    private fun publishVisible() {
        val previous = MonitorRuntime.state.value
        if (!previous.running) return
        val (frames, power) = continuity.visible(SystemClock.elapsedRealtimeNanos())
        val hz = defaultPanelRate(this)
        MonitorRuntime.set(previous.copy(seconds = (elapsedMs() - previous.startedAt) / 1000L,
            frames = frames, power = power, refreshHz = hz))
        renderWindows()
        refreshNotice()
    }

    private fun begin() {
        val started = elapsedMs()
        val id = UUID.randomUUID().toString()
        MonitorRuntime.resetHistory()
        continuity = MonitorContinuity()
        MonitorRuntime.set(MonitorState(id, started))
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
            val channel = RootCommands.openMonitor { MonitorDiagnostics.event("power/root", it, 4500) }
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
        if (presentation == shownNotice || (!force && elapsedMs() - noticeAt < 900)) return
        shownNotice = presentation
        noticeAt = elapsedMs()
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(presentation)) }
    }

    private fun notification(presentation: QuickNotice = quickNotice(MonitorRuntime.state.value, CaptureRecorder.state.value)): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(MONITOR_CHANNEL, "性能监测", NotificationManager.IMPORTANCE_LOW),
        )
        val launch = PendingIntent.getActivity(this, 101,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun action(code: Int, event: String, title: String): Notification.Action {
            val pending = PendingIntent.getService(this, code, Intent(this, MonitorService::class.java).setAction(event),
                PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, title, pending).build()
        }
        val launchOptions = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS).toBundle()
        else if (Build.VERSION.SDK_INT >= 35) ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
        else null
        val panel = PendingIntent.getActivity(this, 105, QuickControlActivity.intent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, launchOptions)
        return Notification.Builder(this, MONITOR_CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor_status).setContentTitle(presentation.title)
            .setContentText(presentation.text).setStyle(Notification.BigTextStyle().bigText(presentation.text))
            .setContentIntent(launch).setOngoing(true).setOnlyAlertOnce(true)
            .setColor(0xff007aff.toInt()).setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "快捷控制", panel).build())
            .addAction(if (presentation.recording) action(104, RECORD_STOP, "结束性能记录") else action(106, RECORD_GAME, "开始性能记录"))
            .addAction(action(103, UNLOCK, "解锁悬浮监视窗"))
            .build()
    }

    companion object {
        internal const val START = "com.moqiu.monex.pulse.monitor.START"
        internal const val STOP = "com.moqiu.monex.pulse.monitor.STOP"
        internal const val UNLOCK = "com.moqiu.monex.pulse.monitor.UNLOCK"
        internal const val RECORD_START = "com.moqiu.monex.pulse.monitor.RECORD_START"
        internal const val RECORD_STOP = "com.moqiu.monex.pulse.monitor.RECORD_STOP"
        internal const val RECORD_GAME = "com.moqiu.monex.pulse.monitor.RECORD_GAME"
        private const val NOTIFICATION = 3091
    }
}

internal data class QuickNotice(val title: String, val text: String, val recording: Boolean)

internal fun quickNotice(monitor: MonitorState, capture: CaptureState): QuickNotice {
    val fps = monitor.frames.stats.liveFps.number(1) ?: "—"
    val watts = monitor.power.watts.number(2)?.let { "$it W" } ?: "—"
    val power = if (monitor.power.direction == PowerDirection.Charging) "充电" else "功耗"
    val status = if (monitor.running) "监测中" else "正在启动监测"
    val record = if (capture.active) "记录中 · ${elapsedLabel(capture.seconds)}" else "未录制"
    val headline = if (capture.active) "MoPulse · 记录中" else "MoPulse · $status"
    val readings = "FPS $fps · $power $watts"
    return QuickNotice(headline, if (capture.active) "$record\n$readings" else "$readings · $record", capture.active)
}
