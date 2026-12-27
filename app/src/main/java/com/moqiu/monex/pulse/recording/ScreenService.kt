package com.moqiu.monex.pulse.recording

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.MONITOR_CHANNEL
import com.moqiu.monex.pulse.ui.ScreenDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

internal data class ScreenOptions(val resolution: Int = 3, val fps: Int = 60, val seconds: Long = 0) {
    fun save(context: Context, replay: Boolean = false) {
        context.getSharedPreferences(if (replay) "screen_replay" else "screen_video", 0).edit()
            .putInt("resolution", resolution).putInt("fps", fps).putLong("limit", seconds).apply()
    }

    companion object {
        val rates = listOf(30, 60, 90, 120, 0)
        val windows = listOf(15L, 30L, 60L, 120L)
        fun read(context: Context, replay: Boolean = false) = with(context.getSharedPreferences(if (replay) "screen_replay" else "screen_video", 0)) {
            ScreenOptions(getInt("resolution", 3).coerceIn(1, 4),
                getInt("fps", 60).takeIf { it in rates } ?: 60,
                if (replay) getLong("limit", 60).takeIf { it in windows } ?: 60
                else getLong("limit", 0).coerceAtLeast(0))
        }
    }
}

internal enum class Phase { Idle, Starting, Recording, Paused, Saving, Replay }
internal data class VideoState(val phase: Phase = Phase.Idle, val seconds: Long = 0, val replay: Boolean = phase == Phase.Replay) {
    val active get() = phase == Phase.Recording || phase == Phase.Paused
    val subtitle get() = when (phase) {
        Phase.Idle -> ""
        Phase.Replay -> "高能回放待命中"
        else -> elapsedLabel(seconds)
    }
    val action get() = if (phase == Phase.Paused) "继续录制" else "暂停录制"
}

internal val videoState = MutableStateFlow(VideoState())
internal const val NOTICE_ID = 3091
internal const val START_VIDEO = "video.start"
internal const val START_REPLAY = "replay.start"
internal const val SAVE_REPLAY = "replay.save"
internal const val STOP_REPLAY = "replay.stop"
internal const val CANCEL_VIDEO = "video.cancel"
internal const val SAVE_VIDEO = "video.save"
internal const val PAUSE_VIDEO = "video.pause"
internal const val RESUME_VIDEO = "video.resume"

internal enum class NoticeButton(val label: String, val command: String? = null) {
    Record("录屏"), Replay("高能回放", START_REPLAY),
    Pause("暂停录制", PAUSE_VIDEO), Resume("继续录制", RESUME_VIDEO),
    Cancel("取消录制", CANCEL_VIDEO), Save("保存回放", SAVE_REPLAY), Close("关闭回放", STOP_REPLAY)
}

internal val VideoState.noticeText get() = when (phase) {
    Phase.Recording -> "已录制 $subtitle"
    Phase.Paused -> "已暂停 · $subtitle"
    else -> ""
}

internal val Phase.noticeButtons get() = when (this) {
    Phase.Recording -> NoticeButton.Pause to NoticeButton.Cancel
    Phase.Paused -> NoticeButton.Resume to NoticeButton.Cancel
    Phase.Replay -> NoticeButton.Save to NoticeButton.Close
    Phase.Idle, Phase.Starting, Phase.Saving -> NoticeButton.Record to NoticeButton.Replay
}

internal val VideoState.buttons get() = if (active && replay)
    phase.noticeButtons.first to NoticeButton.Save else phase.noticeButtons

internal fun Context.controlVideo(action: String) {
    startService(Intent(this, ScreenService::class.java).setAction(action))
}

internal fun Context.pulseNotification(monitoring: Boolean): Notification {
    val state = videoState.value
    val dialog = PendingIntent.getActivity(this, 3100, Intent(this, ScreenDialog::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
    val panel = if (monitoring && (state.phase == Phase.Idle || Settings.canDrawOverlays(this))) {
        PendingIntent.getService(this, 105, Intent(this, MonitorService::class.java)
            .setAction(MonitorService.QUICK), PendingIntent.FLAG_IMMUTABLE)
    } else dialog
    val builder = Notification.Builder(this, MONITOR_CHANNEL)
        .setSmallIcon(R.drawable.ic_monitor_status).setContentTitle("MoPulse")
        .setContentText(state.noticeText).setContentIntent(panel).setOngoing(true).setOnlyAlertOnce(true)
        .setColor(0xff007aff.toInt()).setShowWhen(false).setCategory(Notification.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    fun addButton(button: NoticeButton) {
        val target = when (button) {
            NoticeButton.Record -> dialog
            NoticeButton.Replay -> PendingIntent.getActivity(this, 3102,
                Intent(this, com.moqiu.monex.pulse.ui.ReplayConsent::class.java)
                    .setAction(START_REPLAY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            else -> PendingIntent.getService(this, 3101,
                Intent(this, ScreenService::class.java).setAction(button.command), PendingIntent.FLAG_IMMUTABLE)
        }
        builder.addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?,
            button.label, target).build())
    }
    val (left, right) = state.buttons
    addButton(left)
    addButton(right)
    return builder.build()
}

class ScreenService : Service() {
    private val worker = HandlerThread("MoPulse-Video")
    private lateinit var queue: Handler
    private val main = Handler(Looper.getMainLooper())
    private var session: RecordingSession? = null
    private var limitMs = 0L
    private var begun = false
    private var replay: ReplayOutput? = null
    private var replayFps = 0
    private var watch: GameWatch? = null
    private var lastFocus = 0L
    private var game = false
    private var contentVisible = true
    private var movie = false
    private var paused = false
    private var started = 0L
    private var elapsed = 0L
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val unlocked get() = power.isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private val heat = ThermalPolicy()
    private var battery: Int? = null
    private var status = 0
    private val thermal = PowerManager.OnThermalStatusChangedListener { value ->
        queue.post { status = value; adjust() }
    }
    private val events = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            queue.post {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                    battery = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                    adjust()
                } else {
                    lastFocus = SystemClock.elapsedRealtimeNanos()
                    game = false
                    route()
                    if (movie) tick.run()
                }
            }
        }
    }
    private val cool = Runnable { adjust() }

    private fun adjust() {
        val current = session ?: return
        queue.removeCallbacks(cool)
        val level = heat.update(status, battery, SystemClock.elapsedRealtime())
        current.adapt(level, if (movie && !paused) -1 else replayFps)
        if (level > 0) queue.postDelayed(cool, 30_000)
    }

    private val stale = Runnable { game = false; route() }

    private fun route() {
        val current = session ?: return
        val visible = unlocked
        val record = movie && !paused && visible
        val cache = replay != null && game && visible && contentVisible
        if (record && started == 0L) started = SystemClock.elapsedRealtime()
        if (!record && started != 0L) {
            elapsed += SystemClock.elapsedRealtime() - started
            started = 0
        }
        runCatching { current.route(record, cache) }.onFailure { end("录屏连接已断开") }
    }

    private fun watchGame() {
        val owner = replay ?: return
        lastFocus = SystemClock.elapsedRealtimeNanos()
        watch = GameWatch(applicationContext) { active, at ->
            queue.post {
                if (owner !== replay || at <= lastFocus || SystemClock.elapsedRealtimeNanos() - at > 2_500_000_000L)
                    return@post
                lastFocus = at
                queue.removeCallbacks(stale)
                queue.postDelayed(stale, 2500)
                val playing = active && unlocked
                if (playing) session?.confirmGame()
                if (playing != game) {
                    game = playing
                    route()
                }
            }
        }.also { it.start() }
    }

    private fun createReplay(): ReplayOutput {
        ReplayOutput.recover(this)
        val options = ScreenOptions.read(this, true)
        replayFps = options.fps
        return ReplayOutput(this, options.seconds)
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        worker.start()
        queue = Handler(worker.looper)
        registerReceiver(events, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }, RECEIVER_NOT_EXPORTED)
        power.addThermalStatusListener(thermal)
    }

    private fun encoderSettings(options: ScreenOptions): EncoderSettings {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val bounds = createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
            .getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val max = display.supportedModes.maxOf { it.refreshRate }.roundToInt().coerceAtLeast(1)
        val target = if (options.fps == 0) max else minOf(options.fps, max)
        return EncoderSettings(bounds.width(), bounds.height(), options.resolution, target,
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val grant = intent?.getParcelableExtra("projection", Intent::class.java)
        if (!begun && grant != null) {
            begun = true
            try {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(MONITOR_CHANNEL, "性能监测", NotificationManager.IMPORTANCE_LOW))
                videoState.value = VideoState(Phase.Starting)
                startForeground(NOTICE_ID, pulseNotification(MonitorRuntime.state.value.running),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                val standby = intent.action == START_REPLAY
                val options = ScreenOptions.read(this, standby)
                val config = encoderSettings(options)
                queue.post {
                    movie = !standby
                    if (standby) replay = createReplay() else limitMs = options.seconds * 1000
                    begin(grant, config)
                }
            } catch (e: Exception) {
                finish("无法启动录屏，请重新授权")
            }
        } else if (!begun) stopSelf(startId)
        else queue.post {
            val current = session ?: return@post
            when (intent?.action) {
                SAVE_REPLAY -> return@post replay?.save() ?: Unit
                START_REPLAY -> if (replay == null) {
                    replay = createReplay()
                    current.setReplay(replay)
                    watchGame()
                }
                STOP_REPLAY -> return@post closeReplay()
                START_VIDEO -> if (!movie) {
                    val options = ScreenOptions.read(this)
                    try { current.preferMovie(encoderSettings(options)) } catch (_: Exception) {
                        return@post end("无法切换录屏画质，请重新授权")
                    }
                    try { current.startMovie() } catch (_: Exception) {
                        refresh()
                        message("无法创建录屏，请检查存储空间")
                        return@post
                    }
                    limitMs = options.seconds * 1000
                    elapsed = 0
                    movie = true
                    paused = false
                }
                SAVE_VIDEO, CANCEL_VIDEO -> return@post stopMovie(intent.action == CANCEL_VIDEO)
                PAUSE_VIDEO -> if (movie) paused = true
                RESUME_VIDEO -> if (movie) paused = false
            }
            refresh()
        }
        return START_NOT_STICKY
    }

    private fun begin(data: Intent, config: EncoderSettings) {
        try {
            val projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data))
            val current = RecordingSession(this, projection, config, replay)
            session = current
            current.setVisibilityListener { visible ->
                contentVisible = visible
                if (!visible) game = false
                route()
            }
            current.setListener { queue.post { end("系统已结束屏幕共享") } }
            current.setFailureHandlers({ stopMovie(true, "录屏写入失败") }, { closeReplay("回放缓存失败，请检查存储空间") })
            current.start()
            if (replay != null) watchGame()
            refresh()
        } catch (e: Exception) {
            android.util.Log.e("MoPulse", "Screen capture failed", e)
            watch?.stop()
            session?.stop() ?: replay?.close()
            session = null
            replay = null
            main.post { finish("录屏失败，请检查授权、存储空间或降低画质") }
        }
    }

    private fun refresh() {
        route()
        adjust()
        tick.run()
    }

    private val tick = object : Runnable {
        override fun run() {
            queue.removeCallbacks(this)
            if (session == null) return
            if (!movie) return publish(VideoState(Phase.Replay))
            val ms = elapsed + if (started == 0L) 0 else SystemClock.elapsedRealtime() - started
            if (limitMs > 0 && ms >= limitMs) return stopMovie()
            publish(VideoState(if (paused) Phase.Paused else Phase.Recording, ms / 1000, replay != null))
            if (started != 0L) queue.postDelayed(this, 1000 - ms % 1000)
        }
    }

    private fun publish(state: VideoState) {
        main.post {
            if (!begun || state == videoState.value) return@post
            videoState.value = state
            runCatching { getSystemService(NotificationManager::class.java)
                .notify(NOTICE_ID, pulseNotification(MonitorRuntime.state.value.running)) }
        }
    }

    private fun message(text: String) {
        main.post { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }

    private fun stopMovie(discard: Boolean = false, error: String? = null) {
        val current = session ?: return
        if (!movie) return
        if (replay == null && !discard) return end()
        movie = false
        route()
        val saved = current.finishMovie(discard)
        val text = error ?: when {
            discard -> "已取消录制"
            saved -> "录屏已保存至相册"
            else -> "未能保存录屏"
        }
        if (replay == null) end(text) else { message(text); refresh() }
    }

    private fun closeReplay(text: String = "高能回放已关闭") {
        if (replay == null) return
        if (!movie) return end(text)
        watch?.stop()
        watch = null
        game = false
        replay = null
        queue.removeCallbacks(stale)
        session?.setReplay(null)
        message(text)
        refresh()
    }

    private fun end(reason: String? = null) {
        val current = session ?: return
        session = null
        watch?.stop()
        watch = null
        replay = null
        queue.removeCallbacks(tick)
        if (movie) publish(VideoState(Phase.Saving))
        current.stop()
        val result = if (!movie) null else if (current.outputUri != null) "录屏已保存至相册" else "未能保存录屏"
        main.post { finish(listOfNotNull(reason, result).joinToString(" · ")) }
    }

    private fun finish(message: String) {
        if (!begun) return
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val removed = rootIntent?.component?.className
        if (removed != ScreenDialog::class.java.name && removed != com.moqiu.monex.pulse.ui.ReplayConsent::class.java.name) {
            queue.post { replay?.cancel(); closeReplay() }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        unregisterReceiver(events)
        power.removeThermalStatusListener(thermal)
        queue.post { watch?.stop(); session?.stop(); session = null }
        worker.quitSafely()
        if (begun) {
            begun = false
            videoState.value = VideoState()
            val monitor = MonitorRuntime.state.value
            val keep = monitor.running || monitor.initializing
            stopForeground(if (keep) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
            if (keep) runCatching {
                getSystemService(NotificationManager::class.java).notify(NOTICE_ID, pulseNotification(true))
            }
        }
        super.onDestroy()
    }
}
