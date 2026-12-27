package com.moqiu.monex.pulse.monitor

internal data class ForegroundApp(val packageName: String, val activity: String, val task: Int?)

private val topRecord = Regex(
    """\bu\d+\s+([\w.]+)/([^\s\}\]\)]+)(?:(?:\}\s*|\s+)t(\d+))?""",
)
private val layerDisqualifier = Regex(
    """(?i)^(?:Background|Dim|ColorLayer|Input|NavigationBar|StatusBar|Bounds|ActivityRecord|Task=)|StartingWindow|Splash Screen|snapshot|leash|performance overlay|InputSink""",
)
private val topMarker = Regex("""(?i)\b(m?topResumedActivity|m?ResumedActivity)\s*[:=]""")
private val topOnlyMarker = Regex("""(?i)\bm?topResumedActivity\s*[:=]""")
private val focusMarker = Regex("""\b(mCurrentFocus|mFocusedApp)\s*[:=]""")
private val currentFocusMarker = Regex("""\bmCurrentFocus\s*[:=]""")
private val displayMarker = Regex("""\bmDisplayId\s*[:=]\s*(\d+)""")
private val displaySection = Regex("""(?i)\bdisplay\s+#(\d+)""")
private val focusedDisplayMarker = Regex("""\bmTopFocusedDisplayId\s*[:=]\s*(\d+)""")

internal fun readForeground(output: String): ForegroundApp? {
    fun candidates(marker: Regex): List<ForegroundApp> = output.lineSequence().mapNotNull { line ->
        val hit = marker.find(line) ?: return@mapNotNull null
        val groups = topRecord.find(line, hit.range.last + 1)?.groupValues ?: return@mapNotNull null
        val pkg = groups[1]
        val activity = if (groups[2].startsWith('.')) pkg + groups[2] else groups[2]
        ForegroundApp(pkg, activity, groups[3].toIntOrNull())
    }.distinctBy { it.packageName to it.activity }.toList()

    for (marker in listOf(topOnlyMarker, topMarker, currentFocusMarker, focusMarker)) {
        val matches = candidates(marker)
        if (matches.isNotEmpty()) return matches.singleOrNull()
    }
    return null
}

internal fun readWindowFocus(output: String): ForegroundApp? = readForeground(focusedDisplay(output))

internal fun focusedDisplayId(output: String) = focusedDisplayMarker.find(output)?.groupValues?.get(1)

internal fun focusedDisplay(output: String): String {
    val focusedId = focusedDisplayId(output) ?: return output
    var displayId: String? = null
    val lines = output.lineSequence().filter { line ->
        (displayMarker.find(line) ?: displaySection.find(line))?.let { displayId = it.groupValues[1] }
        displayId == focusedId
    }.toList()
    return if (lines.isEmpty()) output else lines.joinToString("\n")
}

private val layerComponent = Regex("""(?<![\w.])([a-zA-Z][\w]*(?:\.[\w]+)+)/""")

internal fun foreignComponent(name: String, packageName: String) =
    layerComponent.findAll(name).any { it.groupValues[1] != packageName }

internal fun layerBelongsTo(name: String, packageName: String): Boolean =
    !foreignComponent(name, packageName) &&
    Regex("""(?<![\w.])${Regex.escape(packageName)}(?![\w.])""").containsMatchIn(name)

internal fun isNativeLayer(name: String): Boolean =
    name.contains("SurfaceView", ignoreCase = true) ||
        name.contains("BLAST Consumer", ignoreCase = true) ||
        name.startsWith("SurfaceTexture", ignoreCase = true)

internal fun isRenderLayer(name: String): Boolean = name.length in 1..400 && !layerDisqualifier.containsMatchIn(name)

internal fun renderLayerGroups(output: String, target: ForegroundApp): List<List<String>> {
    val pkg = Regex.escape(target.packageName)
    val full = Regex.escape(target.activity)
    val short = target.activity.takeIf { it.startsWith(target.packageName + ".") }
        ?.removePrefix(target.packageName)?.let(Regex::escape)
    val component = Regex("""(?:^|[\s\[])$pkg/(?:$full${short?.let { "|$it" }.orEmpty()})(?:$|[\s\]#(])""")
    val names = output.lineSequence().map(::seriaLayerName)
        .filter { isRenderLayer(it) && layerBelongsTo(it, target.packageName) }.distinct().take(40).toList()
    val exact = names.filter { component.containsMatchIn(it) }
    // Vendor SurfaceView names can identify the package without an activity. Keep those even when
    // the focused activity's own window is listed, while excluding named sibling activities.
    val generic = names.filter { isNativeLayer(it) && !it.contains(target.packageName + "/") }
    val candidates = if (exact.isNotEmpty()) (exact + generic).distinct()
        else names.filter { isNativeLayer(it) || it.startsWith(target.packageName) }
    return candidates.groupBy { name ->
        when {
            isNativeLayer(name) && name.contains("BLAST", ignoreCase = true) -> 0
            isNativeLayer(name) -> 1
            name.startsWith(target.packageName + "/") || component.containsMatchIn(name) -> 2
            else -> 3
        }
    }.toSortedMap().filterKeys { it < 3 }.values.toList()
}

/** HWUI is a fallback only for attributable windows with actual display-present timestamps. */
internal fun uiPresentTimes(output: String, target: ForegroundApp, nowNs: Long, anchor: Long = 0): List<Long> {
    var ownedWindow = false
    var index = -1
    val windows = linkedMapOf<String, MutableList<Long>>()
    var window = ""
    for (line in output.lineSequence()) {
        when {
            line.startsWith("Window:") -> {
                window = line.substringAfter(':').trim()
                ownedWindow = layerBelongsTo(window, target.packageName) && isRenderLayer(window)
                index = -1
            }
            line.startsWith("Flags,") -> index = line.split(',').indexOf("DisplayPresentTime")
            ownedWindow && index > 0 && line.startsWith("0,") -> {
                val time = line.split(',').getOrNull(index)?.toLongOrNull() ?: continue
                if (time > 0 && (time == anchor || time in (nowNs - 15_000_000_000)..(nowNs))) {
                    windows.getOrPut(window) { mutableListOf() }.add(time)
                }
            }
        }
    }
    return windows.values.filter { it.size >= 2 || anchor in it }.singleOrNull()?.distinct()?.sorted().orEmpty()
}

internal data class StutterEvent(val presentedAtMonotonicNs: Long, val frameMs: Float, val thresholdMs: Float)
internal data class FrameStats(
    val liveFps: Double? = null,
    val avgFps: Double? = null,
    val maxFps: Double? = null,
    val minFps: Double? = null,
    val lowFps: Double? = null,
    val liveMs: Float? = null,
    val avgMs: Double? = null,
    val stutters: Long? = null,
)
internal data class FrameBatch(val intervalsMs: List<Float>, val stutters: List<StutterEvent>, val gap: Boolean,
                              val countWindowNs: Long? = null, val timestampsNs: List<Long> = emptyList(), val elapsedOffsetNs: Long? = null,
                              val countEndNs: Long? = null)
internal data class FramePulse(
    val target: ForegroundApp? = null,
    val name: String? = null,
    val layer: String? = null,
    val source: String? = null,
    val stats: FrameStats = FrameStats(),
    val batch: FrameBatch = FrameBatch(emptyList(), emptyList(), false),
    val reason: String = "等待监测",
)

internal class FrameAccumulator {
    private val recent by lazy(LazyThreadSafetyMode.NONE) { FrameHistory() }
    private val window = FloatArray(MAX_BATCH)
    private val windowTimes = LongArray(MAX_BATCH)
    private var pending = 0
    private var head = 0
    private val events = ArrayDeque<StutterEvent>()
    private var closedLoop = false
    private var last = 0L
    private var count = 0L
    private var sum = 0.0
    private var stutterCount = 0L
    private var maxFps: Double? = null
    private var minFps: Double? = null
    private var liveFps: Double? = null
    private var liveMs: Float? = null
    private var gap = false
    val hasPending get() = pending > 0

    val readyForFirst get() = count == pending.toLong() && pending >= 6

    fun seed(times: List<Long>) {
        last = times.lastOrNull()?.takeIf { it in 1 until Long.MAX_VALUE } ?: 0
        closedLoop = false
    }

    fun disconnect() {
        seed(emptyList())
        clearWindow()
        events.clear()
        gap = true
        liveFps = null
        liveMs = null
    }

    fun add(times: List<Long>) {
        if (times.isEmpty()) return
        if (last == 0L) { seed(times); return }
        // If no previous time survived in a full FrameTracker buffer, the missing intervals are unknown.
        if (times.size >= 126 && times.first() > last && times.first() != Long.MAX_VALUE) {
            last = times.first()
            closedLoop = true
            gap = true
        }
        for (now in times) {
            if (now <= last || now == Long.MAX_VALUE) continue
            val ms = (now - last) / 1_000_000f
            last = now
            if (ms <= 0f) {
                clearWindow()
                closedLoop = false
                gap = true
                continue
            }
            // The first new event after discovery establishes the start of an observed interval.
            if (!closedLoop) { closedLoop = true; continue }
            recent.append(ms)
            if (pending == MAX_BATCH) {
                if (events.firstOrNull()?.presentedAtMonotonicNs == windowTimes[head]) events.removeFirst()
                head = (head + 1) % MAX_BATCH
                pending--
                gap = true
            }
            val slot = (head + pending++) % MAX_BATCH
            windowTimes[slot] = now
            window[slot] = ms
            sum += ms
            count++
            if (ms >= STUTTER_MS) {
                stutterCount++
                if (events.size == MAX_BATCH) events.removeFirst()
                events.addLast(StutterEvent(now, ms, STUTTER_MS))
            }
        }
    }

    fun addRing(times: List<Long>) {
        if (last == 0L) {
            seed(times)
            return
        }
        val firstNew = times.indexOfFirst { it > last && it != Long.MAX_VALUE }
        if (firstNew < 0) return
        if (firstNew == 0 || times[firstNew - 1] != last) {
            // A re-created or overwritten ring cannot establish the missing inter-frame interval.
            gap = true
            last = times[firstNew]
            closedLoop = true
        }
        add(times)
    }

    fun addWindow(times: List<Long>) {
        if (times.size < 2) return
        val first = times.firstOrNull { it > last && it != Long.MAX_VALUE } ?: return
        if (last != 0L) gap = true
        last = first
        closedLoop = true
        add(times)
    }

    fun tick(): Pair<FrameStats, FrameBatch> {
        val intervals = FloatArray(pending) { window[(head + it) % MAX_BATCH] }.asList()
        val times = LongArray(pending) { windowTimes[(head + it) % MAX_BATCH] }.asList()
        val average = if (count > 0) sum / count else null
        val fps = if (intervals.isNotEmpty()) 1000.0 * intervals.size / intervals.sumOf(Float::toDouble) else null
        liveFps = fps
        liveMs = intervals.lastOrNull()
        if (fps != null) {
            maxFps = maxOf(maxFps ?: fps, fps)
            minFps = minOf(minFps ?: fps, fps)
        }
        val low = if (count >= 100) recent.slowestPercent() else null
        val batch = FrameBatch(intervals, events.toList(), gap || fps == null, timestampsNs = times)
        clearWindow()
        events.clear()
        gap = false
        return FrameStats(liveFps, average?.let { 1000.0 / it }, maxFps, minFps, low, liveMs, average,
            stutterCount.takeIf { count > 0 }) to batch
    }

    private fun clearWindow() {
        head = 0
        pending = 0
    }

    private companion object {
        const val STUTTER_MS = 50f // Same definition as the historical report.
        const val MAX_BATCH = 512
    }
}
