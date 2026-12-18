package com.moqiu.monex.pulse.monitor

import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.MAX_TRACE_BYTES
import java.util.Base64

internal data class TraceFrames(
    val surfaces: Int,
    val displays: Int,
    val ends: Int,
    val matchingSurfaces: Int,
    val layers: Map<String, List<Long>>,
    val failure: String? = null,
)

/** A cleanup timeout can happen after a complete capture; a truncated payload is never parsed. */
internal fun decodeTracePayload(result: CommandResult): ByteArray? {
    if (!result.success && result.exitCode != 124 && result.exitCode != 137) return null
    val header = result.output.substringBefore('\n')
    if (!header.startsWith("PULSE_TRACE_BYTES=")) return null
    val size = header.substringAfter('=').trim().toIntOrNull()?.takeIf { it in 1..MAX_TRACE_BYTES } ?: return null
    val encoded = result.output.substringAfter('\n', "").filterNot(Char::isWhitespace)
    if (encoded.length != (size + 2) / 3 * 4) return null
    return runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()?.takeIf { it.size == size }
}

/**
 * Reads the public Perfetto TracePacket / FrameTimelineEvent wire format.
 * A target buffer must be attached to an actual DisplayFrame with a valid present type and
 * matching end cookie. The surface's completion time, expected timeline and VSYNC are excluded.
 */
internal fun parseFrameTrace(bytes: ByteArray, target: ForegroundApp, pids: Set<Int>, nowBootNs: Long): TraceFrames {
    data class Start(val cookie: Long, val token: Long, val start: Long, val layer: String = "")
    val displays = ArrayList<Start>()
    val surfaces = ArrayList<Start>()
    val endTimes = HashMap<Long, Long>()
    val owned = HashMap<String, Boolean>()
    var surfaceCount = 0
    var displayCount = 0
    try {
        Proto(bytes).fields { outer, _, packet ->
            if (outer != 1 || packet == null) return@fields
            var time = 0L
            var clock = 6L // Perfetto's default Android trace clock is BOOTTIME.
            var event: Proto? = null
            packet.fields { field, value, payload ->
                when (field) {
                    8 -> time = value
                    58 -> clock = value
                    76 -> event = payload
                }
            }
            if (clock != 6L || time !in (nowBootNs - 10_000_000_000L)..(nowBootNs + 100_000_000L)) return@fields
            event?.fields eventField@{ kind, _, body ->
                if (body == null || kind !in intArrayOf(2, 4, 5)) return@eventField
                var cookie: Long? = null
                var token = 0L
                var pid = 0
                var type = 0
                var isBuffer: Boolean? = null
                var layer = ""
                body.fields { field, value, text ->
                    when (field) {
                        1 -> cookie = value
                        2 -> if (kind == 2) token = value
                        3 -> if (kind == 4) token = value
                        4 -> if (kind == 2) type = value.toInt() else pid = value.toInt()
                        5 -> if (kind == 4) layer = text?.shortString().orEmpty()
                        6 -> if (kind == 4) type = value.toInt()
                        11 -> if (kind == 4) isBuffer = value != 0L
                    }
                }
                val key = cookie ?: return@eventField
                when (kind) {
                    2 -> {
                        displayCount++
                        if (type in 1..3 && token > 0) displays.add(Start(key, token, time))
                    }
                    4 -> {
                        surfaceCount++
                        val belongs = owned.getOrPut(layer) { layerBelongsTo(layer, target.packageName) }
                        if (type != 4 && token > 0 && isBuffer != false && isRenderLayer(layer) &&
                            (belongs || (pid in pids && isBuffer == true && !foreignComponent(layer, target.packageName)))
                        ) surfaces.add(Start(key, token, time, layer))
                    }
                    5 -> endTimes[key] = time
                }
            }
        }
    } catch (_: IllegalArgumentException) {
        return TraceFrames(surfaceCount, displayCount, endTimes.size, surfaces.size, emptyMap(), "FrameTimeline protobuf 截断或格式未知")
    }
    val presents = displays.mapNotNull { display ->
        endTimes[display.cookie]?.takeIf { it > display.start }?.let { display.token to it }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, times) -> times.distinct().singleOrNull() }
    val layers = surfaces.mapNotNull { surface ->
        if (endTimes[surface.cookie]?.let { it >= surface.start } != true) return@mapNotNull null
        presents[surface.token]?.takeIf { it >= surface.start }?.let { surface.layer to it }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, times) -> times.distinct().sorted() }
    return TraceFrames(surfaceCount, displayCount, endTimes.size, surfaces.size, layers)
}

/** Reads only wire types used by TracePacket. All slices share the bounded input array. */
private class Proto(private val bytes: ByteArray, private var next: Int = 0, private val end: Int = bytes.size) {
    fun shortString() = if (end - next <= 500) bytes.decodeToString(next, end) else ""

    fun fields(visit: (Int, Long, Proto?) -> Unit) {
        while (next < end) {
            val tag = varint().toInt()
            val field = tag ushr 3
            require(field > 0)
            when (tag and 7) {
                0 -> visit(field, varint(), null)
                1 -> skip(8)
                2 -> {
                    val length = varint()
                    require(length in 0..(end - next).toLong())
                    val until = next + length.toInt()
                    val payload = Proto(bytes, next, until)
                    next = until
                    visit(field, 0, payload)
                }
                5 -> skip(4)
                else -> throw IllegalArgumentException("Unsupported wire type")
            }
        }
    }

    private fun skip(size: Int) {
        require(end - next >= size)
        next += size
    }

    private fun varint(): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            require(next < end)
            val byte = bytes[next++].toInt() and 255
            if (shift == 63) require(byte <= 1)
            value = value or ((byte and 127).toLong() shl shift)
            if (byte and 128 == 0) return value
        }
        throw IllegalArgumentException("Unterminated varint")
    }
}
