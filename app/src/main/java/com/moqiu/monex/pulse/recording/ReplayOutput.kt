package com.moqiu.monex.pulse.recording

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore.Video.Media
import android.widget.Toast
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal data class SavedClip(val durationMs: Long, val at: Long)
@Volatile internal var savedClip: SavedClip? = null

internal class ReplayOutput(context: Context, val seconds: Long) : Closeable {
    private val app = context.applicationContext
    @Volatile var gamePackage: String? = null
    @Volatile var buffering = false
    fun bufferedUs() = ring.bufferedUs(true).takeIf { it > 0 } ?: previous?.bufferedUs(true) ?: 0L
    @Volatile private var ring = ReplayRing(app.cacheDir, seconds, requireFocus = true)
    @Volatile private var previous: ReplayRing? = null
    private var previousVideo: MediaFormat? = null
    private var previousAudio: MediaFormat? = null

    // Called before the first packet of each encoder generation.
    fun configure(bps: Int, gop: Int) {
        ring.close()
        ring = ReplayRing(app.cacheDir, seconds, VideoBudget.capacity(bps, seconds, gop),
            requireFocus = true, reserveExport = true) { app.cacheDir.usableSpace - reserved.get() }
    }

    fun changeFormat() {
        previous?.close()
        previous = ring
        previousVideo = videoFormat
        previousAudio = audioFormat
        ring = ReplayRing(app.cacheDir, seconds, requireFocus = true)
        videoFormat = null
        audioFormat = null
    }

    @JvmOverloads fun focus(game: Boolean, observedNs: Long = Long.MAX_VALUE): Long {
        val end = ring.focus(game, observedNs)
        if (game && previous != null && end > 0 && ring.bufferedUs() > 0) {
            previous?.close()
            previous = null
        }
        return end
    }
    @Volatile var videoFormat: MediaFormat? = null
    @Volatile var audioFormat: MediaFormat? = null
    @Volatile var failed = false
    @Volatile private var cancelled = false

    fun write(video: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        ring.append(data, info.presentationTimeUs, video, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0,
            android.os.SystemClock.elapsedRealtimeNanos())
    }

    private fun toast(message: String) = app.mainExecutor.execute {
        Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
    }

    fun save() {
        if (inFlight.get() >= 3) return toast("回放保存中，请稍后再试")
        val latest = ring.snapshot()
        val clip = latest ?: previous?.snapshot() ?: return toast("回放缓冲中")
        val video = (if (latest == null) previousVideo else videoFormat) ?: run {
            clip.close()
            return toast("回放缓冲中")
        }
        val audio = (if (latest == null) previousAudio else audioFormat)?.takeIf { clip.hasAudio }
        val cost = clip.sizeBytes * 103 / 100
        if (app.cacheDir.usableSpace < VideoBudget.margin + reserved.get() + cost * 2) {
            clip.close()
            return toast("存储空间不足，无法导出回放")
        }
        if (inFlight.incrementAndGet() > 3) {
            inFlight.decrementAndGet()
            clip.close()
            return toast("回放保存中，请稍后再试")
        }
        reserved.addAndGet(cost)
        val game = gamePackage
        exports.execute {
            try {
                clip.use {
                    if (cancelled) return@execute
                    val ms = publish(it, video, audio, game)
                    savedClip = SavedClip(ms, android.os.SystemClock.elapsedRealtime())
                    runCatching { vibrate() }
                    toast("已保存 ${ms / 1000} 秒回放至相册")
                }
            } catch (e: Exception) {
                android.util.Log.w("MoPulse", "Replay export failed", e)
                if (!cancelled) toast(when {
                    e is SecurityException -> "无法写入相册"
                    e.message == "Low storage" -> "存储空间不足"
                    else -> "回放写入失败"
                })
            } finally {
                reserved.addAndGet(-cost)
                inFlight.decrementAndGet()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        if (android.provider.Settings.System.getInt(app.contentResolver,
                android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return
        app.getSystemService(android.os.VibratorManager::class.java).defaultVibrator.vibrate(
            android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_TICK),
            android.os.VibrationAttributes.createForUsage(android.os.VibrationAttributes.USAGE_TOUCH))
    }

    private fun publish(clip: ReplayRing.Clip, video: MediaFormat, audio: MediaFormat?, game: String?): Long {
        if (Environment.getExternalStorageDirectory().usableSpace < clip.sizeBytes * 103 / 100 + VideoBudget.margin) throw IOException("Low storage")
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            val suffix = game?.let { "_$it" }.orEmpty()
            put(Media.DISPLAY_NAME, "MoPulse_Replay_${System.currentTimeMillis()}$suffix.mp4")
            put(Media.MIME_TYPE, "video/mp4")
            put(Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MoPulse")
            put(Media.IS_PENDING, 1)
        }
        val pending = app.getSharedPreferences("replay_pending", 0)
        val uri = checkNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, values))
        try {
            check(pending.edit().putString("uri", uri.toString()).commit())
            checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { fd ->
                val muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val v = muxer.addTrack(video)
                    val a = audio?.let { muxer.addTrack(it) }
                    muxer.start()
                    val data = exportBuffer(maxOf(128 * 1024, clip.largest))
                    val info = MediaCodec.BufferInfo()
                    clip.readSamples(data) { frame, offset ->
                        if (cancelled) throw IOException("Task removed")
                        val track = if (frame.video) v else a ?: return@readSamples
                        info.set(offset, frame.size, frame.pts - clip.origin,
                            if (frame.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(track, data, info)
                    }
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            }
            val duration = android.media.MediaMetadataRetriever().use {
                it.setDataSource(app, uri)
                it.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
            check(duration != null && duration > 0)
            values.clear()
            values.put(Media.IS_PENDING, 0)
            check(!cancelled && resolver.update(uri, values, null, null) == 1)
            return duration
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        } finally {
            pending.edit().remove("uri").apply()
        }
    }

    fun cancel() { cancelled = true }
    override fun close() {
        previous?.close()
        ring.close()
    }

    companion object {
        // Serialize pending-row recovery and exports across successive sessions.
        private val exports = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS,
            LinkedBlockingQueue()).apply { allowCoreThreadTimeOut(true) }

        // Accessed only on the serial exporter. Idle thread expiry frees its scratch space.
        private val scratch = ThreadLocal<ByteBuffer>()
        private fun exportBuffer(size: Int): ByteBuffer {
            scratch.get()?.let { if (it.capacity() >= size) return it }
            return ByteBuffer.allocateDirect(size).also {
                if (size <= 1024 * 1024) scratch.set(it)
            }
        }
        private val inFlight = AtomicInteger()
        private val reserved = java.util.concurrent.atomic.AtomicLong()

        fun recover(context: Context) {
            val app = context.applicationContext
            exports.execute {
                runCatching {
                    val pending = app.getSharedPreferences("replay_pending", 0)
                    val uri = pending.getString("uri", null) ?: return@execute
                    app.contentResolver.delete(Uri.parse(uri),
                        "${Media.IS_PENDING}=1 AND ${Media.OWNER_PACKAGE_NAME}=?", arrayOf(app.packageName))
                    pending.edit().remove("uri").apply()
                }
            }
        }
    }
}
