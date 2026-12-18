package com.moqiu.monex.pulse.monitor

internal enum class SamplingState { Clear, Uncertain, Interference }

internal data class ForegroundSnapshot(
    val focused: ForegroundApp?,
    val focusTitle: String,
    val visible: List<String>,
)

internal fun interface ForegroundDetector {
    fun inspect(): ForegroundSnapshot
}

private val panel = Regex("""(?i)\b(NotificationShade|NotificationPanel|ControlCenter|ControlPanelWindow|RecentsAnimation|RecentsActivity|GameToolbox|GameSidebar|GameAssistantPanel|GameBoosterPanel)\b""")
private val floating = Regex("""(?i)\b(freeform|pinned|smallwindow|mode=5|mode=2)\b""")
private val componentOwner = Regex("""\bu\d+\s+([\w.]+)/""")

internal fun foregroundSnapshot(output: String, visible: List<String>): ForegroundSnapshot {
    val display = focusedDisplay(output)
    val current = display.lines().filter { it.contains("mCurrentFocus=") }
    val focused = readForeground(display)
    val title = current.singleOrNull() ?: current.singleOrNull {
        focused != null && componentOwner.find(it)?.groupValues?.get(1) == focused.packageName
    }
    val primary = focusedDisplayId(output)?.let { it == "0" } ?: true
    return ForegroundSnapshot(focused, title.orEmpty(), if (primary) visible else emptyList())
}

// Only a named active panel, a visible foreign floating task or explicit foreign focus
// establishes interference. A missing layer, an empty focus and FPS never do.
internal fun ForegroundSnapshot.classify(target: String, own: String): SamplingState {
    val owner = componentOwner.find(focusTitle)?.groupValues?.get(1)
    if (owner == own && focused?.activity == "$own.MainActivity") return SamplingState.Interference
    if (owner != own && owner != target && !layerBelongsTo(focusTitle, own) && panel.containsMatchIn(focusTitle)) return SamplingState.Interference
    if (owner != null && owner != own && owner != target && focused?.packageName == owner)
        return SamplingState.Interference
    for (window in visible) {
        if (layerBelongsTo(window, own) || layerBelongsTo(window, target)) continue
        val external = componentOwner.containsMatchIn(window)
        if ((external && floating.containsMatchIn(window)) ||
            (!external && panel.containsMatchIn(window) && window.contains("onscreen=true")))
            return SamplingState.Interference
    }
    return if (owner == target && focused?.packageName == target) SamplingState.Clear else SamplingState.Uncertain
}

internal data class SamplingMark(val at: Long, val state: SamplingState)
internal data class SamplingBand(val from: Double, val to: Double, val state: SamplingState)

internal class SamplingTimeline {
    private val marks = mutableListOf<SamplingMark>()
    fun add(mark: SamplingMark): Boolean {
        val last = marks.lastOrNull()
        if (last != null && (last.state == mark.state || last.at >= mark.at)) return false
        marks += mark
        return true
    }

    // 0 retained, 1 entirely inside interference (raw only), 2 straddles a boundary.
    fun mask(from: Long, to: Long): Int {
        for (i in marks.indices.reversed()) {
            val mark = marks[i]
            if (mark.at >= to) continue
            if (mark.state == SamplingState.Interference)
                return if (mark.at <= from && (marks.getOrNull(i + 1)?.at ?: Long.MAX_VALUE) >= to) 1 else 2
            if (mark.at <= from) break
        }
        return 0
    }

    fun bands(start: Long, end: Long) = marks.mapIndexedNotNull { index, mark ->
        val until = minOf(end, marks.getOrNull(index + 1)?.at ?: end)
        if (until <= mark.at) null else SamplingBand((mark.at - start) / 1e9, (until - start) / 1e9, mark.state)
    }
}
