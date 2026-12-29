package com.moqiu.monex.pulse.recording

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.*
import android.provider.Settings
import android.widget.Toast
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.MONITOR_CHANNEL
import com.moqiu.monex.pulse.ui.ScreenDialog
import kotlinx.coroutines.flow.MutableStateFlow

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

@Volatile internal var currentReplay: ReplayOutput? = null
private const val WATCH_CHANNEL = "replay_games"
private const val CONSENT_CHANNEL = "replay_consent"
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
                    if (!unlocked) GameProfiles.leave(applicationContext)
                    watch?.screenChanged()
                    lastFocus = SystemClock.elapsedRealtimeNanos()
                    pauseGame()
                    expireIfNeeded()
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
        current.adapt(level, if (movie) -1 else replayFps)
        if (level > 0) queue.postDelayed(cool, 30_000)
    }

    private val stale = Runnable { pauseGame(); clearPrompt() }

    private fun route() {
        val current = session ?: return
        val visible = unlocked
        val record = movie && !paused && visible
        val cache = replay != null && game && visible && contentVisible
        replay?.buffering = cache
        currentReplay = replay
        if (record && started == 0L) started = SystemClock.elapsedRealtime()
        if (!record && started != 0L) {
            elapsed += SystemClock.elapsedRealtime() - started
            started = 0
        }
        runCatching { current.route(record, cache) }.onFailure { end("录屏连接已断开") }
    }

    private val policy = ReplayPolicy()
    private var autoSession = false
    private var config = ReplayConfig()
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val expire = Runnable { expireIfNeeded() }

    private fun expireIfNeeded(): Boolean {
        if (!policy.expired(SystemClock.elapsedRealtime())) return false
        closeReplay("")
        return true
    }

    private fun pauseGame() {
        if (!game) return
        game = false
        route()
        policy.pause(SystemClock.elapsedRealtime())
        queue.removeCallbacks(expire)
        queue.postDelayed(expire, HOLD_MS)
    }

    private fun clearPrompt() {
        if (ReplaySettings.pending != null) {
            ReplaySettings.pending?.let { policy.retry(it) }
            ReplaySettings.pending = null
            notifications.cancel(REQUEST_ID)
        }
    }

    private fun requestConsent(pkg: String, launch: Boolean = true) {
        ReplaySettings.pending = pkg
        val intent = Intent(this, com.moqiu.monex.pulse.ui.ReplayConsent::class.java)
            .putExtra(AUTO_GAME, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        main.post {
            if (ReplaySettings.pending != pkg) return@post
            if (!unlocked || videoState.value.phase != Phase.Idle) {
                queue.post { if (ReplaySettings.pending == pkg) clearPrompt() }
                return@post
            }
            // Background launches may be silently ignored. The notification opens the activity directly.
            if (launch) runCatching { startActivity(intent) }
            main.postDelayed({
                if (ReplaySettings.pending == pkg && unlocked && videoState.value.phase == Phase.Idle) {
                    val tap = PendingIntent.getActivity(this, REQUEST_ID, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    runCatching {
                        notifications.notify(REQUEST_ID, Notification.Builder(this, CONSENT_CHANNEL)
                            .setSmallIcon(R.drawable.ic_tile_replay).setContentTitle("开启高能回放")
                            .setContentText("点按授权屏幕共享").setContentIntent(tap)
                            .setAutoCancel(true).setOnlyAlertOnce(true).build())
                    }
                }
            }, 900)
        }
    }

    private fun attachReplay(automatic: Boolean) {
        val current = session ?: return
        if (replay != null) return
        autoSession = automatic
        replay = createReplay()
        current.setReplay(replay)
        watchGame()
        refresh()
    }

    private fun watchGame() {
        if (watch != null) return
        lastFocus = SystemClock.elapsedRealtimeNanos()
        watch = GameWatch(applicationContext) { pkg, obscured, at ->
            queue.post {
                if (watch == null || at <= lastFocus || SystemClock.elapsedRealtimeNanos() - at > 2_500_000_000L)
                    return@post
                lastFocus = at
                queue.removeCallbacks(stale)
                queue.postDelayed(stale, 2500)
                if (expireIfNeeded()) return@post
                val target = pkg?.takeIf { unlocked && contentVisible && (!config.enabled || it in config.games) }
                val stable = policy.observe(target, SystemClock.elapsedRealtime(), obscured || !unlocked)
                if (!unlocked || !obscured && ReplaySettings.pending != target) clearPrompt()
                if (target == null || policy.owner != target) pauseGame()
                if (target == null) return@post
                if (replay == null) {
                    if (!stable || !config.enabled || target !in config.games || ReplaySettings.requesting) return@post
                    if (ReplaySettings.failedRequest == target) {
                        ReplaySettings.failedRequest = null
                        requestConsent(target, launch = false)
                        return@post
                    }
                    if (!policy.request(target)) return@post
                    if (session == null) {
                        requestConsent(target)
                        return@post
                    }
                    attachReplay(true)
                }
                if (policy.owner != target && !stable) return@post
                queue.removeCallbacks(expire)
                if (policy.resume(target)) {
                    // Detach both format generations and reset the keyframe clock before switching games.
                    if (!movie && GameProfiles.all.value.isNotEmpty()) {
                        val options = GameProfiles.options(this,true,target)
                        try {
                            session?.preferMovie(encoderSettings(options))
                            replayFps = options.target.fps
                        } catch (_: Exception) {
                            closeReplay("切换游戏画质失败，请重新开启回放")
                            return@post
                        }
                    }
                    val replacement = ReplayOutput(this, checkNotNull(replay).seconds)
                    session?.setReplay(replacement)
                    replay = replacement
                }
                replay?.gamePackage = target
                if (game) session?.confirmGame(at)
                else {
                    game = true
                    route()
                }
            }
        }.also { it.start() }
    }

    private fun stopWatching() {
        clearPrompt()
        watch?.stop()
        watch = null
        queue.removeCallbacks(stale)
        queue.removeCallbacks(expire)
    }

    private fun releaseBuffer() {
        game = false
        replay = null
        currentReplay = null
        autoSession = false
        policy.release()
        queue.removeCallbacks(expire)
        if (!config.watching) stopWatching()
    }

    private fun waiting() {
        notifications.createNotificationChannel(NotificationChannel(WATCH_CHANNEL, "指定游戏回放", NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(CONSENT_CHANNEL, "回放授权", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(this, WATCH_ID, Intent(this, com.moqiu.monex.pulse.MainActivity::class.java)
            .setAction("replay.settings"), PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(this, WATCH_CHANNEL).setSmallIcon(R.drawable.ic_tile_replay)
            .setContentTitle("MoPulse").setContentText("等待游戏").setOngoing(true)
            .setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(WATCH_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(WATCH_ID, notice)
    }

    private fun syncGames(startId: Int) {
        val settings = GameProfiles.replay(this).let { if (needsUsageAccess()) ReplayConfig() else it }
        if (!begun) {
            if (settings.watching) waiting() else stopSelf(startId)
        }
        queue.post {
            if (config != settings) {
                config = settings
                clearPrompt()
                ReplaySettings.failedRequest = null
                lastFocus = SystemClock.elapsedRealtimeNanos()
                if (autoSession && !settings.watching || settings.enabled && policy.owner?.let { it !in settings.games } == true)
                    closeReplay("")
            }
            if (settings.watching || replay != null) watchGame() else stopWatching()
        }
    }

    private fun createReplay(): ReplayOutput {
        ReplayOutput.recover(this)
        val options = GameProfiles.options(this, true)
        replayFps = options.target.fps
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == SYNC_GAMES) {
            try {
                syncGames(startId)
            } catch (error: RuntimeException) {
                android.util.Log.w("MoPulse", "Game recognition unavailable", error)
                if (!begun) stopSelf(startId)
                return START_NOT_STICKY
            }
            return if (GameProfiles.replay(this).watching) START_STICKY else START_NOT_STICKY
        }
        val grant = intent.getParcelableExtra("projection", Intent::class.java)
        if (!begun && grant != null) {
            begun = true
            try {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(MONITOR_CHANNEL, "性能监测", NotificationManager.IMPORTANCE_LOW))
                videoState.value = VideoState(Phase.Starting)
                startForeground(NOTICE_ID, pulseNotification(MonitorRuntime.state.value.running),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                notifications.cancel(WATCH_ID)
                val standby = intent.action == START_REPLAY
                val options = GameProfiles.options(this, standby, intent.getStringExtra(AUTO_GAME) ?: GameProfiles.active.value)
                val encoding = encoderSettings(options)
                queue.post {
                    config = GameProfiles.replay(this)
                    val requested = intent.getStringExtra(AUTO_GAME)
                    autoSession = standby && requested != null
                    if (standby && requested != null) {
                        policy.resume(requested)
                        policy.pause(SystemClock.elapsedRealtime())
                        queue.postDelayed(expire, HOLD_MS)
                    }
                    clearPrompt()
                    contentVisible = true
                    elapsed = 0
                    started = 0
                    paused = false
                    movie = !standby
                    if (standby) replay = createReplay() else limitMs = options.seconds * 1000
                    begin(grant, encoding)
                }
            } catch (e: Exception) {
                finish("无法启动录屏，请重新授权")
            }
        } else if (!begun) syncGames(startId)
        else queue.post {
            val current = session ?: return@post
            when (intent.action) {
                SAVE_REPLAY -> { if (!expireIfNeeded()) replay?.save() ?: message("回放已关闭"); return@post }
                START_REPLAY -> return@post attachReplay(intent.hasExtra(AUTO_GAME))
                STOP_REPLAY -> return@post closeReplay()
                START_VIDEO -> if (!movie) {
                    val options = GameProfiles.options(this)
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
        return if (GameProfiles.replay(this).watching) START_STICKY else START_NOT_STICKY
    }

    private fun begin(data: Intent, encoding: EncoderSettings) {
        try {
            val projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data))
            val current = RecordingSession(this, projection, encoding, replay)
            session = current
            current.setVisibilityListener { visible ->
                if (session !== current) return@setVisibilityListener
                contentVisible = visible
                if (!visible) pauseGame()
                route()
            }
            current.setListener { queue.post { if (session === current) end("系统已结束屏幕共享") } }
            current.setFailureHandlers({ if (session === current) stopMovie(true, "录屏写入失败") },
                { if (session === current) closeReplay("回放缓存失败，请检查存储空间") })
            current.start()
            if (replay != null || config.watching) watchGame()
            refresh()
        } catch (e: Exception) {
            android.util.Log.e("MoPulse", "Screen capture failed", e)
            session?.stop() ?: replay?.close()
            session = null
            releaseBuffer()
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
        if (replay == null) end(text) else {
            message(text)
            try {
                current.preferMovie(encoderSettings(GameProfiles.options(this, true)))
                refresh()
            } catch (_: Exception) { end("无法恢复回放画质，请重新开启") }
        }
    }

    private fun closeReplay(text: String = "高能回放已关闭") {
        if (replay == null) return
        if (!movie) return end(text)
        releaseBuffer()
        session?.setReplay(null)
        if (text.isNotBlank()) message(text)
        refresh()
    }

    private fun end(reason: String? = null) {
        val current = session ?: return
        session = null
        releaseBuffer()
        queue.removeCallbacks(cool)
        queue.removeCallbacks(tick)
        if (movie) publish(VideoState(Phase.Saving))
        current.stop()
        val result = if (!movie) null else if (current.outputUri != null) "录屏已保存至相册" else "未能保存录屏"
        main.post { finish(listOfNotNull(reason, result).joinToString(" · ")) }
    }

    private fun finish(message: String) {
        if (!begun) return
        if (message.isNotBlank()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        if (GameProfiles.replay(this).watching && !needsUsageAccess()) {
            begun = false
            videoState.value = VideoState()
            waiting()
            restoreNotice()
            queue.post { contentVisible = true; watchGame() }
        } else stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val removed = rootIntent?.component?.className
        if (removed != ScreenDialog::class.java.name && removed != com.moqiu.monex.pulse.ui.ReplayConsent::class.java.name) {
            queue.post { replay?.cancel(); closeReplay() }
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun restoreNotice() {
        val monitor = MonitorRuntime.state.value
        if (monitor.running || monitor.initializing) runCatching {
            notifications.notify(NOTICE_ID, pulseNotification(true))
        } else notifications.cancel(NOTICE_ID)
    }

    override fun onDestroy() {
        GameProfiles.leave(applicationContext)
        unregisterReceiver(events)
        power.removeThermalStatusListener(thermal)
        queue.post { stopWatching(); session?.stop(); session = null; currentReplay = null }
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
