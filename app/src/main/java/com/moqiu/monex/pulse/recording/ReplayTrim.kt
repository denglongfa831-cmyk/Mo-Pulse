package com.moqiu.monex.pulse.recording

import android.content.Context
import android.media.*
import android.media.MediaCodec.*
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore.Video.Media
import kotlinx.coroutines.*
import java.nio.ByteBuffer

private inline fun <T> Context.extract(uri: Uri, block: (MediaExtractor) -> T): T {
    val input = MediaExtractor()
    try {
        input.setDataSource(this, uri, null)
        return block(input)
    } finally {
        input.release()
    }
}

private fun MediaExtractor.track(prefix: String) = (0 until trackCount).firstOrNull {
    getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
}

private fun MediaFormat.int(key: String, fallback: Int) = getNumber(key, fallback).toInt()

private val trimWorker = Dispatchers.IO.limitedParallelism(1)

internal suspend fun Context.previousSync(uri: Uri, timeMs: Int): Int = withContext(trimWorker) {
    extract(uri) { input ->
        input.selectTrack(checkNotNull(input.track("video/")))
        input.seekTo(timeMs * 1000L + 999, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        check(input.sampleTime >= 0 && input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
        (input.sampleTime / 1000L).toInt()
    }
}

internal suspend fun Context.trimReplay(uri: Uri, range: ClipRange, progress: (Int) -> Unit): Uri =
    withContext(trimWorker) {
        val job = currentCoroutineContext().job
        val game = contentResolver.query(uri, arrayOf(Media.DISPLAY_NAME), null, null, null)?.use {
            check(it.moveToFirst())
            replayIdentity(it.getString(0))?.second
        }
        extract(uri) { video ->
            val index = checkNotNull(video.track("video/"))
            val format = video.getTrackFormat(index)
            video.selectTrack(index)
            video.seekTo(range.startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val copy = range.canCopy(video.sampleTime) && video.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            if (!copy) video.seekTo(range.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val fileRate = contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                (it.length * 8000L / range.duration).coerceIn(0, 120_000_000).toInt()
            } ?: 0
            val bitrate = (format.int(MediaFormat.KEY_BIT_RATE, 0).takeIf { it > 0 }
                ?: fileRate.takeIf { it > 0 } ?: 16_000_000).coerceIn(1_000_000, 120_000_000)
            val estimate = (bitrate + 256_000L) * range.length / 8000
            ReplayFiles.publish(this@trimReplay, game, estimate, { job.ensureActive() }) { muxer ->
                muxer.setOrientationHint(format.int(MediaFormat.KEY_ROTATION, 0))
                extract(uri) { audio ->
                    val output = ClipWriter(muxer, audio, range, progress)
                    if (copy) {
                        output.start(format, video.sampleTime)
                        while (video.sampleTime in 0 until range.endUs) {
                            job.ensureActive()
                            output.copyFrame(video)
                            if (!video.advance()) break
                        }
                    } else {
                        var decoderName = ""
                        try {
                            encodeSelection(video, format, bitrate, range, output, job, null) { decoderName = it }
                        } catch (failure: MediaCodec.CodecException) {
                            // Retry at most once, while the muxer and audio extractor are untouched.
                            job.ensureActive()
                            if (output.started || decoderName.isEmpty()) throw failure
                            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
                            val fallback = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                                .codecInfos.firstOrNull { info ->
                                    !info.isEncoder && info.isSoftwareOnly && !info.isAlias &&
                                        info.canonicalName != decoderName && info.supportedTypes.any { it == mime }
                                } ?: throw failure
                            video.seekTo(range.startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                            encodeSelection(video, format, bitrate, range, output, job, fallback.name) {}
                        }
                    }
                    job.ensureActive()
                    output.finish()
                }
            }.first
        }
    }

/** Interleave the untouched AAC packets with either copied or newly encoded video.
 * Both tracks use the first retained video PTS, including when the first AAC packet is later. */
private class ClipWriter(
    private val muxer: MediaMuxer, private val audio: MediaExtractor,
    private val range: ClipRange, private val progress: (Int) -> Unit,
) {
    private var videoTrack = -1
    private var audioTrack = -1
    private lateinit var timeline: ClipTimeline
    val started get() = this::timeline.isInitialized
    private val origin get() = timeline.origin
    private var percent = -1
    private var packet = ByteBuffer.allocateDirect(128 * 1024)
    private val info = BufferInfo()

    fun start(format: MediaFormat, firstUs: Long) {
        timeline = ClipTimeline(firstUs, range.endUs)
        videoTrack = muxer.addTrack(format)
        audio.track("audio/")?.let {
            audio.selectTrack(it)
            audio.seekTo(origin, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (audio.sampleTime in 0 until origin && audio.advance()) { /* skip partial AAC */ }
            if (audio.sampleTime in origin until range.endUs) audioTrack = muxer.addTrack(audio.getTrackFormat(it))
        }
        muxer.start()
    }

    private fun copy(input: MediaExtractor, track: Int) {
        val bytes = input.sampleSize
        check(bytes in 1..(16L shl 20))
        if (packet.capacity() < bytes) packet = ByteBuffer.allocateDirect(bytes.toInt())
        packet.clear()
        check(input.readSampleData(packet, 0) == bytes.toInt())
        info.set(0, bytes.toInt(), timeline.offset(input.sampleTime),
            if (input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) BUFFER_FLAG_KEY_FRAME else 0)
        muxer.writeSampleData(track, packet, info)
    }

    private fun pumpAudio(untilUs: Long) {
        if (audioTrack < 0) return
        while (audio.sampleTime in origin until minOf(untilUs, range.endUs)) {
            copy(audio, audioTrack)
            if (!audio.advance()) break
        }
    }

    private fun beforeFrame(pts: Long) {
        val now = timeline.video(pts)
        pumpAudio(pts)
        if (percent != now) {
            percent = now
            progress(now)
        }
    }

    fun copyFrame(video: MediaExtractor) {
        beforeFrame(video.sampleTime)
        copy(video, videoTrack)
    }

    fun encoded(buffer: ByteBuffer, frame: BufferInfo) {
        val pts = timeline.sourceTime(frame.presentationTimeUs)
        beforeFrame(pts)
        frame.presentationTimeUs = timeline.offset(pts)
        frame.flags = frame.flags and BUFFER_FLAG_KEY_FRAME
        muxer.writeSampleData(videoTrack, buffer, frame)
    }

    fun finish() {
        check(percent >= 0)
        pumpAudio(range.endUs)
        // MPEG-4 muxer uses a zero-sized EOS packet to set the last sample's duration.
        info.set(0, 0, range.endUs - origin, BUFFER_FLAG_END_OF_STREAM)
        muxer.writeSampleData(videoTrack, packet, info)
    }
}

private inline fun <T> MediaCodec.managed(block: (MediaCodec) -> T): T {
    try { return block(this) } finally { release() }
}

private fun encodeSelection(
    video: MediaExtractor, format: MediaFormat, bitrate: Int, range: ClipRange, output: ClipWriter, job: Job,
    preferredDecoder: String?, onDecoder: (String) -> Unit,
) {
    val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
    val width = format.getInteger(MediaFormat.KEY_WIDTH)
    val height = format.getInteger(MediaFormat.KEY_HEIGHT)
    fun target(type: String) = MediaFormat.createVideoFormat(type, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, format.int(MediaFormat.KEY_FRAME_RATE, 60).coerceIn(1, 240))
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        for (key in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER))
            if (format.containsKey(key)) setInteger(key, format.getInteger(key))
    }
    // Preserve orientation in the MP4 matrix only. The decoder must not rotate pixels as well.
    // Supply parameter sets in-band with the first sync sample. This bypasses
    // automatic CSD queuing, which can fail before the first input slot on API 37.
    val headers = listOf("csd-0", "csd-1", "csd-2").mapNotNull { format.getByteBuffer(it)?.duplicate() }
    val source = MediaFormat.createVideoFormat(mime, width, height).apply {
        setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
        val size = format.int(MediaFormat.KEY_MAX_INPUT_SIZE, 0)
        if (size > 0) setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.addExact(size, headers.sumOf { it.remaining() }))
    }
    fun openEncoder(type: String): MediaCodec {
        val config = target(type)
        val encoder = MediaCodec.createEncoderByType(type)
        try {
            encoder.configure(config, null, null, CONFIGURE_FLAG_ENCODE)
            return encoder
        } catch (e: Exception) {
            encoder.release()
            throw e
        }
    }
    val codec = try {
        openEncoder(mime)
    } catch (e: Exception) {
        if (mime != MediaFormat.MIMETYPE_VIDEO_HEVC) throw e
        openEncoder(MediaFormat.MIMETYPE_VIDEO_AVC)
    }
    codec.managed { encoder ->
        val surface = encoder.createInputSurface()
        try {
            encoder.start()
            TrimSurface().use { bridge ->
                val destination = bridge.connect(surface, width, height)
                val instance = if (preferredDecoder == null) MediaCodec.createDecoderByType(mime)
                    else MediaCodec.createByCodecName(preferredDecoder)
                instance.managed { decoder ->
                    onDecoder(decoder.canonicalName)
                    decoder.configure(source, destination, null, 0)
                    decoder.start()
                    transcode(video, range, decoder, encoder, bridge, output, job, headers)
                }
            }
        } finally {
            surface.release()
        }
    }
}

private fun transcode(
    video: MediaExtractor, range: ClipRange, decoder: MediaCodec, encoder: MediaCodec,
    bridge: TrimSurface, output: ClipWriter, job: Job, headers: List<ByteBuffer>,
) {
    val decoded = BufferInfo()
    val encoded = BufferInfo()
    var firstInput = true
    var exhausted = false
    var drained = false
    var started = false
    var firstUs = -1L
    var pendingFrames = 0
    var activity = SystemClock.elapsedRealtime()
    while (true) {
        job.ensureActive()
        check(SystemClock.elapsedRealtime() - activity < 15_000) { "Codec timeout" }
        val out = encoder.dequeueOutputBuffer(encoded, if (drained) 5_000L else 0L)
        if (out >= 0) {
            val eos = encoded.flags and BUFFER_FLAG_END_OF_STREAM != 0
            try {
                if (encoded.size > 0 && encoded.flags and BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (!started) {
                        check(encoded.flags and BUFFER_FLAG_KEY_FRAME != 0)
                        output.start(encoder.outputFormat, firstUs)
                        started = true
                    }
                    output.encoded(checkNotNull(encoder.getOutputBuffer(out)), encoded)
                    pendingFrames--
                }
            } finally {
                encoder.releaseOutputBuffer(out, false)
            }
            activity = SystemClock.elapsedRealtime()
            if (eos) {
                check(pendingFrames == 0 && started) { "Incomplete video" }
                return
            }
            continue
        }
        if (drained) continue
        if (!exhausted) {
            val slot = decoder.dequeueInputBuffer(0)
            if (slot >= 0) {
                val pts = video.sampleTime
                if (pts !in 0 until range.endUs) {
                    decoder.queueInputBuffer(slot, 0, 0, 0, BUFFER_FLAG_END_OF_STREAM)
                    exhausted = true
                } else {
                    val input = checkNotNull(decoder.getInputBuffer(slot))
                    if (firstInput) {
                        headers.forEach { input.put(it) }
                        firstInput = false
                    }
                    val prefix = input.position()
                    val size = video.readSampleData(input, prefix)
                    check(size > 0)
                    decoder.queueInputBuffer(slot, 0, prefix + size, pts, 0)
                    video.advance()
                }
                activity = SystemClock.elapsedRealtime()
            }
        }
        val frame = decoder.dequeueOutputBuffer(decoded, 2_000)
        if (frame >= 0) {
            val pts = decoded.presentationTimeUs
            if (decoded.size > 0 && pts in range.startUs until range.endUs) {
                if (firstUs == -1L) firstUs = pts
                decoder.releaseOutputBuffer(frame, true)
                bridge.draw(pts, job)
                pendingFrames++
            } else decoder.releaseOutputBuffer(frame, false)
            if (decoded.flags and BUFFER_FLAG_END_OF_STREAM != 0) {
                drained = true
                encoder.signalEndOfInputStream()
            }
            activity = SystemClock.elapsedRealtime()
        }
    }
}
