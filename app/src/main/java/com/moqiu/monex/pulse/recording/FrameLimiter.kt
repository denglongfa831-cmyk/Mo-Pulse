package com.moqiu.monex.pulse.recording

import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.media.ImageWriter
import android.os.Handler
import android.view.Surface
import java.io.Closeable

/** Only inserted while throttled. Transfer opaque hardware buffers without CPU pixel copies. */
internal class FrameLimiter(width: Int, height: Int, encoder: Surface, handler: Handler,
                            var fps: Int, failed: Runnable) : Closeable {
    private val gate = FrameGate()
    private val reader = ImageReader.newInstance(width, height, ImageFormat.PRIVATE, 3,
        HardwareBuffer.USAGE_VIDEO_ENCODE)
    private val writer = try { ImageWriter.newInstance(encoder, 2) }
        catch (e: Exception) { reader.close(); throw e }
    val surface: Surface get() = reader.surface
    private var closed = false

    init {
        reader.setOnImageAvailableListener({ source ->
            if (!closed) try {
                source.acquireLatestImage()?.use { frame ->
                    if (gate.accept(frame.timestamp, fps)) writer.queueInputImage(frame)
                }
            } catch (_: RuntimeException) { failed.run() }
        }, handler)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { reader.setOnImageAvailableListener(null, null) }
        runCatching { writer.close() }
        runCatching { reader.close() }
    }
}
