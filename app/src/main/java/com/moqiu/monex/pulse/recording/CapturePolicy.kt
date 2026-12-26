package com.moqiu.monex.pulse.recording

/** Each consumer starts on its own sync frame. Never accept queued samples from a previous interval. */
internal class TrackClock {
    private var since = Long.MAX_VALUE
    private var origin = -1L
    private var base = 0L
    private var lastVideo = -1L
    private var lastAudio = -1L

    fun enable(nowUs: Long) {
        if (since != Long.MAX_VALUE) return
        since = nowUs
        origin = -1
        base = maxOf(0, lastVideo + 1, lastAudio + 1)
    }

    fun disable() { since = Long.MAX_VALUE }

    fun rewindTo(confirmed: Long) {
        disable()
        lastVideo = confirmed
        lastAudio = confirmed
    }

    fun timestamp(pts: Long, video: Boolean, key: Boolean): Long {
        if (pts < since) return -1
        if (origin < 0) {
            if (!video || !key) return -1
            origin = pts
        }
        if (pts < origin) return -1
        val out = maxOf(base + (pts - origin), (if (video) lastVideo else lastAudio) + 1)
        if (video) lastVideo = out else lastAudio = out
        return out
    }
}

internal class ThermalPolicy {
    var level = 0
        private set
    private var coolSince = -1L

    // Android MODERATE / SEVERE and battery temperature in tenths of a degree.
    fun update(status: Int, battery: Int?, now: Long): Int {
        val temp = battery?.takeIf { it in 1..800 } ?: 0
        val target = when {
            status >= 3 || temp >= 450 -> 2
            status >= 2 || temp >= 420 -> 1
            else -> 0
        }
        when {
            target >= level -> { level = target; coolSince = -1 }
            temp >= (if (level == 2) 430 else 400) -> coolSince = -1
            coolSince < 0 -> coolSince = now
            now - coolSince >= 60_000 -> { level--; coolSince = -1 }
        }
        return level
    }
}

internal class FrameGate {
    private var next = 0L
    fun accept(ns: Long, fps: Int): Boolean {
        val step = 1_000_000_000L / fps
        if (ns + 1_000_000 < next && next - ns < 1_000_000_000) return false
        next = if (next == 0L || kotlin.math.abs(ns - next) > step) ns + step else next + step
        return true
    }
}
