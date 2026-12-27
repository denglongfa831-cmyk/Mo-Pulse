package com.moqiu.monex.pulse.monitor

// Adapted from SeriaHud MonitorManager.kt (MIT), Copyright (c) 2026 seriaTvT.
// bbccf9bc81a52fb7e6bf31c7083d8bf174d2d5f9. See assets/opensource/SeriaHud-LICENSE.txt.
private val requestedLayer = Regex("""RequestedLayerState\{(.*?) (parentId|relativeParentId|z)=""")
// Parse exactly three numeric columns without a regex, per-row list or substrings.
private fun actualPresent(line: String): Long {
    var i = 0
    var stamp = 0L
    for (column in 0..2) {
        while (i < line.length && line[i].isWhitespace()) i++
        if (i < line.length && line[i] == '-' && column != 1) i++
        val start = i
        var value = 0L
        while (i < line.length && line[i] in '0'..'9') {
            val digit = line[i++] - '0'
            if (value > (Long.MAX_VALUE - digit) / 10) return 0
            value = value * 10 + digit
        }
        if (start == i || i < line.length && !line[i].isWhitespace()) return 0
        if (column == 1) stamp = value
    }
    while (i < line.length && line[i].isWhitespace()) i++
    return if (i == line.length) stamp else 0
}

internal fun seriaLayerName(line: String): String {
    val value = line.trim()
    val match = requestedLayer.find(value)
    return when {
        match != null -> match.groupValues[1].trim()
        value.startsWith("RequestedLayerState{") ->
            value.removePrefix("RequestedLayerState{").substringBefore("}").trim()
        else -> value
    }
}

/** SeriaHud's actual-present column and sentinels, with a bounded reader and a session clock check. */
internal fun presentTimes(output: String, nowNs: Long, anchor: Long = 0): List<Long> {
    val lines = output.lineSequence().dropWhile { it.isBlank() }.iterator()
    // Header is refresh metadata. It is never a presentation sample.
    if (!lines.hasNext() || lines.next().trim().toLongOrNull()?.let { it == 0L || it in 100_000..2_000_000_000 } != true) return emptyList()
    var stamps = LongArray(128)
    var count = 0
    var sorted = true
    var remaining = 512
    while (remaining-- > 0 && lines.hasNext()) {
        val stamp = actualPresent(lines.next())
        if (stamp <= 0 || stamp == Long.MAX_VALUE || stamp > nowNs ||
            stamp != anchor && nowNs - stamp > 15_000_000_000L) continue
        if (count > 0 && stamp < stamps[count - 1]) sorted = false
        if (count == stamps.size) stamps = stamps.copyOf(count * 2)
        stamps[count++] = stamp
    }
    if (count == 0) return emptyList()
    if (!sorted) stamps.sort(0, count)
    var unique = 1
    for (i in 1 until count) if (stamps[i] != stamps[unique - 1]) stamps[unique++] = stamps[i]
    return stamps.asList().subList(0, unique)
}

internal data class LayerReply(val code: Int, val raw: String)

internal fun latencyBatch(output: String, size: Int): List<LayerReply> {
    val parts = ArrayList<LayerReply>(size)
    val raw = StringBuilder()
    for (line in output.lineSequence()) {
        val code = line.takeIf { it.startsWith("PULSE_LAYER_END=") }?.substringAfter('=')?.toIntOrNull()
        if (code != null) {
            parts += LayerReply(code, raw.toString())
            raw.clear()
            if (parts.size == size) break
        } else raw.appendLine(line)
    }
    return parts
}
