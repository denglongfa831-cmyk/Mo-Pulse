package com.moqiu.monex.pulse.monitor

// Section parser adapted from FPS Meter Android SurfaceFlingerFpsMonitor.kt (MIT),
// Copyright (c) 2026 Romel Brosas, d51f6ebd28b51b08426f51af2ee3caff7730f4ea.
// See assets/opensource/FPS-Meter-Android-LICENSE.txt.
internal data class TimeStatsBucket(val display: String, val render: String, val uid: Int?, val game: String)
internal data class TimeStatsLayer(
    val name: String,
    val owner: String?,
    val buckets: Map<TimeStatsBucket, Long>,
)
internal data class TimeStatsDump(val start: Long?, val layers: Map<String, TimeStatsLayer>)
internal data class CountedFrames(val layer: String, val count: Long, val durationNs: Long) {
    val fps: Double get() = count * 1_000_000_000.0 / durationNs
}

/** Reads layer sections only. Top-level totals, averageFPS and refresh buckets are not FPS readings. */
internal fun parseTimeStats(output: String): TimeStatsDump {
    class Layer(val owners: MutableSet<String> = linkedSetOf(), val buckets: MutableMap<TimeStatsBucket, Long> = linkedMapOf())
    val layers = linkedMapOf<String, Layer>()
    var start: Long? = null
    var currentLayer: String? = null
    var owner: String? = null
    var display = ""
    var render = ""
    var uid: Int? = null
    var game = ""

    for (line in output.lineSequence()) {
        val key = line.substringBefore('=').trim()
        val value = line.substringAfter('=', "").trim()
        when (key) {
            "statsStart" -> start = value.toLongOrNull()?.takeIf { it > 0 }
            "displayRefreshRate" -> {
                display = value
                render = ""
                uid = null
            }
            "renderRate" -> render = value
            "uid" -> uid = value.toIntOrNull()
            "layerName" -> {
                currentLayer = seriaLayerName(value).takeIf(::isRenderLayer)
                owner = null
                game = ""
            }
            "packageName" -> owner = value.takeIf(String::isNotBlank)
            "gameMode" -> game = value
            "totalFrames" -> {
                val name = currentLayer ?: continue
                currentLayer = null
                val count = value.toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE } ?: continue
                val entry = layers.getOrPut(name) { Layer() }
                owner?.let(entry.owners::add)
                val bucket = TimeStatsBucket(display, render, uid, game)
                // Some vendors repeat a section. Equal keys describe the same cumulative counter.
                entry.buckets.merge(bucket, count, ::maxOf)
            }
        }
    }
    return TimeStatsDump(start, layers.mapNotNull { (name, layer) ->
        if (layer.owners.size > 1) null else name to TimeStatsLayer(name, layer.owners.singleOrNull(), layer.buckets)
    }.toMap())
}

internal fun timeStatsDeltas(
    before: TimeStatsDump,
    after: TimeStatsDump,
    durationNs: Long,
    app: ForegroundApp,
): List<CountedFrames> {
    if (before.start != after.start || durationNs !in 400_000_000L..4_000_000_000L) return emptyList()
    return after.layers.values.mapNotNull { next ->
        val old = before.layers[next.name] ?: return@mapNotNull null
        if (old.owner != null && old.owner != app.packageName || foreignComponent(next.name, app.packageName))
            return@mapNotNull null
        val owner = next.owner ?: old.owner
        if (owner != null && owner != app.packageName) return@mapNotNull null
        if (owner == null && !layerBelongsTo(next.name, app.packageName)) return@mapNotNull null
        if (next.buckets.keys.containsAll(old.buckets.keys).not() || old.buckets.any { (key, count) ->
                next.buckets.getValue(key) < count
            }) return@mapNotNull null
        val frames = next.buckets.values.sum() - old.buckets.values.sum()
        CountedFrames(next.name, frames, durationNs).takeIf { it.count > 0 }
    }
}

internal class CounterFrameStats {
    private var frames = 0L
    private var observedNs = 0L
    private var minimum: Double? = null
    private var maximum: Double? = null
    private var live: Double? = null

    fun add(window: CountedFrames) {
        val fps = window.fps
        live = fps
        frames += window.count
        observedNs += window.durationNs
        minimum = minOf(minimum ?: fps, fps)
        maximum = maxOf(maximum ?: fps, fps)
    }

    fun tick(): FrameStats {
        val result = FrameStats(live, (frames * 1_000_000_000.0 / observedNs).takeIf { observedNs > 0 },
            maximum, minimum)
        live = null
        return result
    }
}
