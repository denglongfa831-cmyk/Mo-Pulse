package com.moqiu.monex.pulse.recording

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Append-only blocks. DELETE_ON_CLOSE unlinks each file on Android at open,
 * so even a killed process leaves no playable recording or cache to restore. */
internal class ReplayRing(
    private val directory: File,
    seconds: Long,
    private val capacity: Long = VideoBudget.capacity(16_000_000, seconds, 1),
    private val blockSize: Int = 4 shl 20,
    private val requireFocus: Boolean = false,
    private val reserveExport: Boolean = false,
    private val freeSpace: () -> Long = { directory.usableSpace },
) : Closeable {
    private val windowUs = seconds * 1_000_000
    private val frames = ArrayDeque<Frame>()
    private var bytes = 0L
    private var latestUs = 0L
    private var firstConfirmedKey: Long? = null
    private var closed = false
    private var unconfirmed = 0

    // Do not export the tail between the last two focus observations.
    @Synchronized fun focus(game: Boolean, observedNs: Long = Long.MAX_VALUE): Long {
        if (game && unconfirmed > 0) {
            // The foreground query may have waited on a shell or on the video queue.
            // Only seal packets that already existed when the focus was observed.
            while (unconfirmed > 0) {
                val frame = frames[frames.size - unconfirmed]
                if (frame.writtenNs > observedNs) break
                if (firstConfirmedKey == null && frame.video && frame.key) firstConfirmedKey = frame.pts
                unconfirmed--
            }
            return latestUs
        }
        if (!game && unconfirmed > 0) {
            repeat(unconfirmed) {
                val frame = frames.removeLast()
                bytes -= frame.size
                frame.block.release()
            }
            latestUs = maxOf(frames.lastOrNull { it.video }?.pts ?: 0,
                frames.lastOrNull { !it.video }?.pts ?: 0)
        }
        unconfirmed = 0
        return latestUs
    }

    class Block(directory: File) {
        private val channel = FileChannel.open(File(directory, "replay-${UUID.randomUUID()}").toPath(),
            CREATE_NEW, READ, WRITE, DELETE_ON_CLOSE)
        private val refs = AtomicInteger()
        var end = 0L
            private set

        fun retain() { refs.incrementAndGet() }
        fun release() { if (refs.decrementAndGet() == 0) runCatching { channel.close() } }

        fun append(data: ByteBuffer) {
            while (data.hasRemaining()) {
                val n = channel.write(data, end)
                if (n <= 0) throw IOException("Replay cache write failed")
                end += n
            }
        }

        fun read(target: ByteBuffer, offset: Long) {
            while (target.hasRemaining()) {
                if (channel.read(target, offset + target.position()) <= 0) throw IOException("Incomplete replay")
            }
        }
    }

    class Frame(val block: Block, val offset: Long, val size: Int, val pts: Long,
                     val video: Boolean, val key: Boolean, val writtenNs: Long) {
        fun read(buffer: ByteBuffer) {
            buffer.clear()
            buffer.limit(size)
            block.read(buffer, offset)
            buffer.flip()
        }
    }

    class Clip(val frames: List<Frame>, val origin: Long, val sizeBytes: Long,
               val largest: Int, val hasAudio: Boolean) : Closeable {
        private val blocks = LinkedHashSet<Block>()
        init {
            var previous: Block? = null
            for (frame in frames) {
                if (frame.block === previous) continue
                previous = frame.block
                if (blocks.add(frame.block)) frame.block.retain()
            }
        }
        // Read only contiguous, selected packets. Never bridge a discarded focus interval.
        inline fun readSamples(buffer: ByteBuffer, consume: (Frame, Int) -> Unit) {
            require(buffer.capacity() >= largest)
            var i = 0
            while (i < frames.size) {
                val first = frames[i]
                var end = i + 1
                var bytes = first.size
                while (end < frames.size) {
                    val next = frames[end]
                    if (next.block !== first.block || next.offset != first.offset + bytes ||
                        next.size > buffer.capacity() - bytes) break
                    bytes += next.size
                    end++
                }
                buffer.clear()
                buffer.limit(bytes)
                first.block.read(buffer, first.offset)
                buffer.flip()
                while (i < end) {
                    val frame = frames[i++]
                    consume(frame, (frame.offset - first.offset).toInt())
                }
            }
        }

        @Synchronized override fun close() {
            blocks.forEach { it.release() }
            blocks.clear()
        }
    }

    private fun evict() {
        if (unconfirmed == frames.size) unconfirmed--
        val old = frames.removeFirst()
        bytes -= old.size
        old.block.release()
    }

    @Synchronized fun append(data: ByteBuffer, pts: Long, video: Boolean, key: Boolean, writtenNs: Long = 0) {
        check(!closed)
        val size = data.remaining()
        if (size == 0) return
        if (size > capacity) throw IOException("Replay frame exceeds cache")
        latestUs = maxOf(latestUs, pts)
        val retention = windowUs + if (requireFocus) 3_000_000 else 0
        while (frames.isNotEmpty() && frames.first().pts < latestUs - retention) evict()
        while (bytes + size > capacity || frames.size >= 48_000) {
            if (reserveExport && frames.first().pts >= latestUs - windowUs)
                throw IOException("Replay bitrate exceeded budget")
            evict()
        }
        val block = frames.lastOrNull()?.block?.takeIf { it.end + size <= blockSize } ?: run {
            val reserve = if (reserveExport) maxOf(capacity - bytes, 0) + capacity * 103 / 100 else 0L
            if (freeSpace() < VideoBudget.margin + reserve + size) throw IOException("Low storage")
            Block(directory)
        }
        val frame = Frame(block, block.end, size, pts, video, key, writtenNs)
        block.retain()
        try {
            block.append(data)
        } catch (e: Exception) {
            block.release()
            throw e
        }
        frames.addLast(frame)
        if (requireFocus) unconfirmed++
        bytes += size
    }

    // RecorderX guarantees monotonic timestamps per track, but audio can arrive
    // before the corresponding key frame. Trim both tracks on the same timeline.
    @Synchronized fun ready(): Boolean {
        val start = frames.firstOrNull { it.video && it.key } ?: return false
        return (frames.lastOrNull { it.video }?.pts ?: 0) > start.pts
    }

    @Synchronized fun bufferedUs(showFullWindow: Boolean = false): Long {
        val confirmed = frames.size - unconfirmed
        var last = confirmed - 1
        while (last >= 0 && !frames[last].video) last--
        for (i in 0 until last) {
            val f = frames[i]
            if (f.video && f.key && f.pts >= frames[last].pts - windowUs) {
                val span = frames[last].pts - f.pts
                val elapsed = frames[last].pts - (firstConfirmedKey ?: f.pts)
                // The sync-frame boundary can be slightly inside a full rolling window.
                if (showFullWindow && elapsed >= windowUs && span >= windowUs - 2_000_000) return windowUs
                return span
            }
        }
        return 0
    }

    @Synchronized fun snapshot(): Clip? {
        val count = frames.size - unconfirmed
        var last = count - 1
        while (last >= 0 && !frames[last].video) last--
        if (last < 0) return null
        val end = frames[last].pts
        var v = 0
        while (v < last) {
            val f = frames[v]
            if (f.video && f.key && f.pts >= end - windowUs) break
            v++
        }
        if (v == last || frames[v].pts >= end) return null
        val start = frames[v].pts

        // Two monotonic tracks. Audio may precede the first video packet in file order.
        val ordered = ArrayList<Frame>(count)
        var a = 0
        var sizeBytes = 0L
        var largest = 0
        var hasAudio = false
        while (true) {
            while (a < count && (frames[a].video || frames[a].pts < start)) a++
            while (v <= last && !frames[v].video) v++
            val audio = a < count && frames[a].pts <= end
            val next = when {
                v <= last && (!audio || frames[v].pts <= frames[a].pts) -> frames[v++]
                audio -> frames[a++]
                else -> break
            }
            ordered.add(next)
            hasAudio = hasAudio || !next.video
            sizeBytes += next.size
            largest = maxOf(largest, next.size)
        }
        return Clip(ordered, start, sizeBytes, largest, hasAudio)
    }

    @Synchronized override fun close() {
        closed = true
        while (frames.isNotEmpty()) evict()
    }
}
