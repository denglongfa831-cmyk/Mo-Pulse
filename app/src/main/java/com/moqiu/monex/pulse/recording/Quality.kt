package com.moqiu.monex.pulse.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager
import kotlin.math.roundToInt

internal data class VideoTarget(val resolution: Int, val fps: Int, val mbps: Int)

internal enum class Quality(val title: String, val spec: VideoTarget?) {
    Eco("节能", VideoTarget(4, 30, 0)),
    Smooth("帧率优先", VideoTarget(3, 0, 0)),
    Clear("画质优先", VideoTarget(2, 60, 16)),
    Ultra("极致", VideoTarget(1, 0, 50)),
    Custom("自定义", null)
}

internal data class ScreenOptions(val resolution: Int = 3, val fps: Int = 60, val seconds: Long = 0,
    val preset: Quality = Quality.Custom, val auto: Boolean = true, val mbps: Int = 16) {
    val target get() = preset.spec ?: VideoTarget(resolution, fps, if (auto) 0 else mbps.coerceIn(2, 80))

    fun save(context: Context, replay: Boolean = false) {
        context.getSharedPreferences(if (replay) "screen_replay" else "screen_video", 0).edit()
            .putInt("resolution", resolution).putInt("fps", fps).putLong("limit", seconds)
            .putString("preset", preset.name).putBoolean("autoRate", auto).putInt("mbps", mbps).apply()
    }

    companion object {
        val rates = listOf(30, 60, 90, 120, 0)
        val windows = listOf(15L, 30L, 60L, 120L)
        fun read(context: Context, replay: Boolean = false) = with(context.getSharedPreferences(if (replay) "screen_replay" else "screen_video", 0)) {
            ScreenOptions(getInt("resolution", 3).coerceIn(1, 4),
                getInt("fps", 60).takeIf { it in rates } ?: 60,
                if (replay) getLong("limit", 60).takeIf { it in windows } ?: 60
                else getLong("limit", 0).coerceAtLeast(0),
                Quality.entries.find { it.name == getString("preset", null) } ?: Quality.Custom,
                getBoolean("autoRate", true), getInt("mbps", 16).coerceIn(2, 80))
        }
    }
}

internal fun Context.encoderSettings(input: ScreenOptions): EncoderSettings {
    val options = input.target
    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val bounds = createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
        .getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    val max = display.supportedModes.maxOf { it.refreshRate }.roundToInt().coerceAtLeast(1)
    val target = if (options.fps == 0) max else minOf(options.fps, max)
    return EncoderSettings(bounds.width(), bounds.height(), options.resolution, target,
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, options.mbps * 1_000_000)
}


internal data class VideoEstimate(val bps: Int, val audio: Boolean)

internal fun Context.estimateVideo(input: ScreenOptions): VideoEstimate {
    val encoder = encoderSettings(input.copy(preset = Quality.Custom, resolution = input.target.resolution,
        fps = input.target.fps, auto = true))
    return VideoEstimate(encoder.estimatedBps(), encoder.audioSource != 0)
}

internal object VideoBudget {
    const val margin = 64L shl 20
    fun estimate(bps: Int, seconds: Long, audio: Boolean) =
        (bps.toLong() + if (audio) 128_000 else 0) * seconds * 102 / 800

    // Two GOPs, focus confirmation latency and 35% sustained VBR headroom.
    fun capacity(bps: Int, seconds: Long, gop: Int) =
        estimate(bps, seconds + 2 * gop + 3, true) * 135 / 100 + (8L shl 20)
}
