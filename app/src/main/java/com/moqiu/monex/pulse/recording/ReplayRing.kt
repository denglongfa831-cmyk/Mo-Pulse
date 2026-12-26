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
    private val capacity: Long = 256L shl 20,
    private val blockSize: Int = 4 shl 20,
    private val requireFocus: Boolean = false,
) : Closeable {
    private val windowUs = seconds * 1_000_000
    private val frames = ArrayDeque<Frame>()
    private var bytes = 0L
    private var latestUs = 0L
    private var closed = false
    private var unconfirmed = 0

    // Do not export the tail between the last two focus observations.
    @Synchronized fun focus(game: Boolean): Long {
        if (!game) {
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

    data class Frame(val block: Block, val offset: Long, val size: Int, val pts: Long,
                     val video: Boolean, val key: Boolean) {
        fun read(buffer: ByteBuffer) {
            buffer.clear()
            buffer.limit(size)
            block.read(buffer, offset)
            buffer.flip()
        }
    }

    class Clip(val frames: List<Frame>, val origin: Long) : Closeable {
        private val blocks = frames.mapTo(mutableSetOf()) { it.block }
        init { blocks.forEach { it.retain() } }
        override fun close() = blocks.forEach { it.release() }
    }

    private fun evict() {
        if (unconfirmed == frames.size) unconfirmed--
        val old = frames.removeFirst()
        bytes -= old.size
        old.block.release()
    }

    @Synchronized fun append(data: ByteBuffer, pts: Long, video: Boolean, key: Boolean) {
        check(!closed)
        val size = data.remaining()
        if (size == 0) return
        if (size > capacity) throw IOException("Replay frame exceeds cache")
        latestUs = maxOf(latestUs, pts)
        while (frames.isNotEmpty() && (frames.first().pts < latestUs - windowUs ||
                bytes + size > capacity || frames.size >= 48_000)) evict()
        val block = frames.lastOrNull()?.block?.takeIf { it.end + size <= blockSize } ?: run {
            if (directory.usableSpace < (32L shl 20) + size) throw IOException("Low storage")
            Block(directory)
        }
        val frame = Frame(block, block.end, size, pts, video, key)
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

    @Synchronized fun snapshot(): Clip? {
        val confirmed = if (unconfirmed == 0) frames else frames.dropLast(unconfirmed)
        val end = confirmed.lastOrNull { it.video }?.pts ?: return null
        val start = confirmed.firstOrNull { it.video && it.key && it.pts >= latestUs - windowUs }?.pts ?: return null
        if (end <= start) return null
        return Clip(confirmed.filter { it.pts in start..end }.sortedBy { it.pts }, start)
    }

    @Synchronized override fun close() {
        closed = true
        while (frames.isNotEmpty()) evict()
    }
}
