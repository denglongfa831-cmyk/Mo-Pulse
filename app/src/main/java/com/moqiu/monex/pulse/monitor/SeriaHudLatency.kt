package com.moqiu.monex.pulse.monitor

// Adapted from SeriaHud MonitorManager.kt (MIT), Copyright (c) 2026 seriaTvT.
// bbccf9bc81a52fb7e6bf31c7083d8bf174d2d5f9. See assets/opensource/SeriaHud-LICENSE.txt.
private val requestedLayer = Regex("""RequestedLayerState\{(.*?) (parentId|relativeParentId|z)=""")
private val latencySeparator = Regex("""\s+""")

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
    return lines.asSequence().take(512).mapNotNull { line ->
        val cols = line.trim().split(latencySeparator, limit = 4)
        if (cols.size != 3 || cols[0].toLongOrNull() == null || cols[2].toLongOrNull() == null) return@mapNotNull null
        val timestamp = cols[1].toLongOrNull() ?: 0L
        timestamp.takeIf { it > 0 && it != Long.MAX_VALUE && (it == anchor || it in (nowNs - 15_000_000_000L)..(nowNs + 100_000_000)) }
    }.distinct().sorted().toList()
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
