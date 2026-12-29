package com.moqiu.monex.pulse.recording

internal const val HOLD_MS = 30_000L

/** Runs on the video queue. An obscured window is never proof of a new play session. */
internal class ReplayPolicy {
    private var candidate: String? = null
    private var since = 0L
    private var prompted: String? = null
    private var away: Long? = null
    var owner: String? = null
        private set
    var deadline: Long? = null
        private set

    fun observe(pkg: String?, now: Long, obscured: Boolean): Boolean {
        if (pkg != candidate) {
            candidate = pkg
            since = now
        }
        if (pkg == null) {
            if (obscured) away = null
            else {
                val left = away ?: now.also { away = it }
                if (now - left >= HOLD_MS) prompted = null
            }
            return false
        }
        away = null
        return now - since >= 900
    }

    fun request(pkg: String): Boolean {
        if (prompted == pkg) return false
        prompted = pkg
        return true
    }

    fun retry(pkg: String) {
        if (prompted == pkg) prompted = null
    }

    fun resume(pkg: String): Boolean {
        val replace = owner != null && owner != pkg
        owner = pkg
        prompted = pkg
        deadline = null
        return replace
    }

    fun pause(now: Long) {
        if (owner != null && deadline == null) deadline = now + HOLD_MS
    }

    fun expired(now: Long) = deadline?.let { now >= it } == true

    fun release() {
        owner = null
        deadline = null
    }
}

internal data class ReplayConfig(val enabled: Boolean = false, val games: Set<String> = emptySet(), val profiles: Boolean = false) {
    val watching get() = profiles || enabled && games.isNotEmpty()
    fun accepts(pkg: String, systemGame: Boolean) = if (enabled) pkg in games else systemGame
}

internal class ChannelRetry {
    private var failures = 0
    private var after = 0L
    fun ready(now: Long) = failures < 5 && now >= after
    fun failed(now: Long, denied: Boolean = false) {
        if (denied) failures = 5
        else {
            after = now + (3000L shl failures)
            failures++
        }
    }
}
