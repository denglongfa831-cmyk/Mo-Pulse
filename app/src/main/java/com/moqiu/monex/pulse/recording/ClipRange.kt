package com.moqiu.monex.pulse.recording

/** End is exclusive. A short recording can always be exported in its entirety. */
internal data class ClipRange(val duration: Int, val start: Int = 0, val end: Int = duration) {
    val length get() = end - start
    private val minimum get() = minOf(duration, 250)
    init { require(duration > 0 && start >= 0 && end <= duration && length >= minimum) }

    fun move(left: Boolean, ms: Int) = if (left) copy(start = ms.coerceIn(0, end - minimum))
        else copy(end = ms.coerceIn(start + minimum, duration))

    val startUs get() = start * 1000L
    val endUs get() = end * 1000L
    fun canCopy(syncUs: Long) = syncUs >= 0 && syncUs < endUs &&
        (kotlin.math.abs(syncUs - startUs) < 1000 || start == 0)
}

internal fun clipTime(ms: Int): String {
    fun Int.two() = toString().padStart(2, '0')
    return "${(ms / 60000).two()}:${(ms / 1000 % 60).two()}.${(ms % 1000).toString().padStart(3, '0')}"
}
