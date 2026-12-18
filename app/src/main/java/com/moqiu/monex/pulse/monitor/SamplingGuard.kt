package com.moqiu.monex.pulse.monitor

internal enum class SamplingState { Clear, Uncertain, Interference }

private val panel = Regex("""(?i)\b(NotificationShade|NotificationPanel|ControlCenter|ControlPanelWindow|RecentsAnimation|RecentsActivity|GameToolbox|GameSidebar|GameAssistantPanel|GameBoosterPanel)\b""")
private val floating = Regex("""(?i)\b(freeform|pinned|smallwindow|mode=5|mode=2)\b""")
private val activeShade = Regex("""(?i)\b(NotificationShade|NotificationPanel|ControlCenter|ControlPanelWindow)\b""")
private val componentOwner = Regex("""\bu\d+\s+([\w.]+)/""")
private fun String.isPulseWindow() = contains("MoPulse Quick") || contains("MoPulse ·")
private val systemPackages = setOf(
    "android", "com.android.systemui", "com.android.settings", "com.android.permissioncontroller",
    "com.google.android.permissioncontroller", "com.android.intentresolver", "com.miui.home",
    "com.huawei.android.launcher", "com.sec.android.app.launcher", "com.google.android.apps.nexuslauncher",
)

internal fun ForegroundApp.recordable(own: String, home: String?) =
    packageName != own && packageName != home && packageName !in systemPackages &&
        !packageName.endsWith(".systemui") && !packageName.endsWith(".launcher") &&
        !packageName.endsWith(".launcher3") && !activity.endsWith("RecentsActivity")

internal data class ForegroundSnapshot(
    val focused: ForegroundApp?,
    val focusTitle: String,
    val visible: List<String>,
    val underlying: ForegroundApp? = null,
    val windowsKnown: Boolean = true,
    val focusKnown: Boolean = true,
) {
    private val owner = componentOwner.find(focusTitle)?.groupValues?.get(1)
    private fun overlay(own: String) = focusTitle.isPulseWindow() ||
        (owner == own && focused?.activity != "$own.MainActivity")
    fun shadeFocused(own: String) = !overlay(own) && (owner?.endsWith(".systemui") == true || activeShade.containsMatchIn(focusTitle))
    private fun panelFocused(own: String) = !overlay(own) &&
        (owner?.endsWith(".systemui") == true || panel.containsMatchIn(focusTitle))

    // Activity behind a transient window is useful for a tile start, but never proves a clear interval.
    fun live(own: String): ForegroundApp? = when {
        overlay(own) || panelFocused(own) -> (underlying ?: focused)?.takeUnless { it.packageName == own || it.packageName.endsWith(".systemui") }
        else -> focused
    }

    fun candidate(own: String, home: String?, external: Boolean): ForegroundApp? {
        if (!focusKnown && !external) return null
        val app = live(own)?.takeIf { it.recordable(own, home) } ?: return null
        if (panelFocused(own)) return app.takeIf { external && shadeFocused(own) && !focusTitle.contains("Recents", true) }
        return app.takeIf { owner == it.packageName || overlay(own) || focusTitle.isBlank() }
    }

    // Null means no reliable change of foreground, including a transient panel.
    // A real launcher or MoPulse activity is exit evidence even though it cannot be recorded.
    fun smartForeground(own: String, renderLayer: String? = null): ForegroundApp? {
        if (!focusKnown || !windowsKnown || panelFocused(own) || overlay(own)) return null
        val app = focused ?: return null
        if (owner != null && owner != app.packageName) return null
        // Some ROMs expose a window title without a component. Require the
        // live sampler's bound layer to corroborate mFocusedApp in that case.
        if (owner == null && focusTitle.isNotBlank() &&
            (renderLayer == null || !layerBelongsTo(renderLayer, app.packageName))) return null
        if (visible.any { floating.containsMatchIn(it) && layerBelongsTo(it, app.packageName) }) return null
        return app
    }

    fun classify(target: String, own: String, guarded: Boolean = true): SamplingState {
        if (panelFocused(own)) return SamplingState.Interference
        val app = live(own)
        if (app != null && app.packageName != target) return SamplingState.Interference
        if (!focusKnown) return SamplingState.Uncertain
        if (guarded) {
            if (!windowsKnown) return SamplingState.Uncertain
            for (window in visible) {
                if (window.isPulseWindow() || layerBelongsTo(window, own) || layerBelongsTo(window, target)) continue
                if (floating.containsMatchIn(window) ||
                    (panel.containsMatchIn(window) && window.contains("onscreen=true")))
                    return SamplingState.Interference
            }
        }
        val confirmed = owner == target || overlay(own) || focusTitle.isBlank()
        return if (confirmed && app?.packageName == target) SamplingState.Clear else SamplingState.Uncertain
    }
}

internal fun foregroundSnapshot(output: String, visible: List<String>): ForegroundSnapshot {
    val display = focusedDisplay(output)
    val current = display.lines().filter { it.contains("mCurrentFocus=") }
    val focused = readForeground(display)
    val title = current.singleOrNull() ?: current.singleOrNull {
        focused != null && componentOwner.find(it)?.groupValues?.get(1) == focused.packageName
    }
    val underlying = readForeground(display.lines().filter { it.contains("mFocusedApp=") }.joinToString("\n"))
    val primary = focusedDisplayId(output)?.let { it == "0" } ?: true
    return ForegroundSnapshot(focused, title.orEmpty(), if (primary) visible else emptyList(), underlying)
}

internal data class SamplingMark(val at: Long, val state: SamplingState)
internal data class SamplingBand(val from: Double, val to: Double, val state: SamplingState)

// A battery observation between two focus probes is eligible only after the second probe.
// Close a clear range at the last confirmed instant if the next probe detects a switch.
internal class CaptureGate(start: Long) {
    var confirmed = start
        private set
    private var state = SamplingState.Uncertain

    fun observe(at: Long, next: SamplingState): List<SamplingMark> {
        if (at <= confirmed) return emptyList()
        val changes = buildList {
            if (state == SamplingState.Clear && at - confirmed > 4_000_000_000L) {
                add(SamplingMark(confirmed + 1, SamplingState.Uncertain))
                state = SamplingState.Uncertain
            }
            if (state != next) add(SamplingMark(if (state == SamplingState.Clear) confirmed + 1 else at, next))
        }
        state = next
        confirmed = at
        return changes
    }

    fun close(): SamplingMark? = if (state == SamplingState.Clear) SamplingMark(confirmed + 1, SamplingState.Uncertain) else null
}

internal class SamplingTimeline {
    private val marks = mutableListOf<SamplingMark>()
    fun add(mark: SamplingMark): Boolean {
        val last = marks.lastOrNull()
        if (last != null && (last.state == mark.state || last.at >= mark.at)) return false
        marks += mark
        return true
    }

    // Half-open ranges. Only an interval wholly inside one confirmed range is eligible.
    // 1 retains raw observations during a pause, 2 denotes a boundary or unknown origin.
    fun mask(from: Long, to: Long): Int {
        if (to <= from) return 2
        val pos = marks.binarySearchBy(from) { it.at }
        val index = if (pos >= 0) pos else -pos - 2
        if (index < 0 || (marks.getOrNull(index + 1)?.at ?: Long.MAX_VALUE) < to) return 2
        return if (marks[index].state == SamplingState.Clear) 0 else 1
    }

    fun bands(start: Long, end: Long) = marks.mapIndexedNotNull { index, mark ->
        val until = minOf(end, marks.getOrNull(index + 1)?.at ?: end)
        if (until <= mark.at) null else SamplingBand((mark.at - start) / 1e9, (until - start) / 1e9, mark.state)
    }
}

internal data class CaptureDecision(val pinned: ForegroundApp?, val state: SamplingState)

internal fun ForegroundSnapshot.decide(
    pinned: ForegroundApp?, own: String, home: String?, external: Boolean, guarded: Boolean,
): CaptureDecision {
    val target = pinned ?: candidate(own, home, external)
    val state = target?.let { classify(it.packageName, own, guarded) } ?: SamplingState.Uncertain
    return CaptureDecision(target, state)
}
