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
internal data class VideoState(val phase: Phase = Phase.Idle, val seconds: Long = 0) {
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
    val (left, right) = state.phase.noticeButtons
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
    private var standby = false
    private var replay: ReplayOutput? = null

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        worker.start()
        queue = Handler(worker.looper)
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
                standby = intent?.action == START_REPLAY
                val options = ScreenOptions.read(this, standby)
                val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                val bounds = createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
                    .getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                val max = display.supportedModes.maxOf { it.refreshRate }.roundToInt().coerceAtLeast(1)
                val target = if (options.fps == 0) max else minOf(options.fps, max)
                val config = EncoderSettings(bounds.width(), bounds.height(), options.resolution, target,
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                if (standby) {
                    ReplayOutput.recover(this)
                    replay = ReplayOutput(this, options.seconds)
                } else limitMs = options.seconds * 1000
                queue.post { begin(grant, config) }
            } catch (e: Exception) {
                finish("无法启动录屏，请重新授权")
            }
        } else if (!begun) stopSelf(startId)
        else queue.post {
            val current = session ?: return@post
            if (standby) {
                when (intent?.action) {
                    SAVE_REPLAY -> replay?.save()
                    STOP_REPLAY -> stopVideo()
                }
                return@post
            }
            when (intent?.action) {
                SAVE_VIDEO -> stopVideo()
                CANCEL_VIDEO -> stopVideo(discard = true)
                PAUSE_VIDEO -> { current.pause(); tick.run() }
                RESUME_VIDEO -> { current.resume(); tick.run() }
            }
        }
        return START_NOT_STICKY
    }

    private fun begin(data: Intent, config: EncoderSettings) {
        try {
            val projection = requireNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, data))
            val current = RecordingSession(this, projection, config, replay)
            session = current
            current.setListener { queue.post { stopVideo() } }
            current.start()
            if (standby) publish(VideoState(Phase.Replay)) else tick.run()
        } catch (e: Exception) {
            android.util.Log.e("MoPulse", "Screen capture failed", e)
            session?.stop()
            session = null
            main.post { finish("录屏失败，请检查授权、存储空间或降低画质") }
        }
    }

    // All session transitions and the time limit share one worker and one monotonic clock.
    private val tick = object : Runnable {
        override fun run() {
            queue.removeCallbacks(this)
            val current = session ?: return
            val ms = current.activeDurationMs.coerceAtLeast(0)
            if (limitMs > 0 && ms >= limitMs) return stopVideo()
            publish(VideoState(if (current.isPaused) Phase.Paused else Phase.Recording, ms / 1000))
            if (!current.isPaused) queue.postDelayed(this, 1000 - ms % 1000)
        }
    }

    private fun publish(state: VideoState) {
        main.post {
            if (!begun) return@post
            videoState.value = state
            runCatching { getSystemService(NotificationManager::class.java)
                .notify(NOTICE_ID, pulseNotification(MonitorRuntime.state.value.running)) }
        }
    }

    private fun stopVideo(discard: Boolean = false) {
        val current = session ?: return
        session = null
        queue.removeCallbacks(tick)
        if (standby) {
            current.stop()
            main.post { finish(if (replay?.failed == true) "回放缓存失败，请检查存储空间" else "高能回放已关闭") }
            return
        }
        publish(VideoState(Phase.Saving, current.activeDurationMs / 1000))
        // Remove only this session's pending row before stop() can publish it.
        val pending = if (discard) current.outputUri else null
        val removed = pending != null && runCatching {
            contentResolver.delete(pending, "is_pending=1", null) == 1
        }.getOrDefault(false)
        current.stop()
        if (discard) {
            val saved = current.outputUri
            val cancelled = removed || saved == null || runCatching {
                contentResolver.delete(saved, null, null) == 1
            }.getOrDefault(false)
            main.post { finish(if (cancelled) "已取消录制" else "录制已结束，视频删除失败") }
            return
        }
        main.post { finish(if (current.outputUri == null) "未能保存录屏" else "录屏已保存至相册") }
    }

    private fun finish(message: String) {
        if (!begun) return
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (standby && rootIntent?.component?.className !in listOf(ScreenDialog::class.java.name,
                com.moqiu.monex.pulse.ui.ReplayConsent::class.java.name)) {
            replay?.cancel()
            queue.post { stopVideo() }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        queue.post { session?.stop(); session = null }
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
