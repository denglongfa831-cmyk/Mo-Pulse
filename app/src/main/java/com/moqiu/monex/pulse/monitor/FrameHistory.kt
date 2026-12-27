package com.moqiu.monex.pulse.monitor

/** Primitive circular history. The min-heap holds only the slowest ceil(N/100) values. */
internal class FrameHistory {
    private val ring = FloatArray(12000)
    private val scratch = FloatArray(120)
    private var size = 0
    private var write = 0
    private var dirty = false
    private var low: Double? = null

    fun append(ms: Float) {
        ring[write] = ms
        if (++write == ring.size) write = 0
        if (size < ring.size) size++
        dirty = true
    }

    fun slowestPercent(): Double? {
        if (size < 100 || !dirty) return low
        val n = (size + 99) / 100
        scratch.fill(0f, 0, n)
        for (i in 0 until size) {
            val ms = ring[i]
            if (ms <= scratch[0]) continue
            var hole = 0
            while (true) {
                var child = hole * 2 + 1
                if (child >= n) break
                if (child + 1 < n && scratch[child + 1] < scratch[child]) child++
                if (scratch[child] >= ms) break
                scratch[hole] = scratch[child]
                hole = child
            }
            scratch[hole] = ms
        }
        var sum = 0.0
        for (i in 0 until n) sum += scratch[i]
        dirty = false
        low = 1000.0 * n / sum
        return low
    }
}
