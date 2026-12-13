package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.device.DefaultPanel
import com.moqiu.monex.pulse.domain.PixelSize

/** DisplayManager's per-display preference, independent of SurfaceFlinger's debug mode IDs. */
internal data class PreferredPanelMode(val size: PixelSize, val hz: Double) {
    fun encoded() = "${size.width}x${size.height}@$hz"

    companion object {
        private val pattern = Regex("(-?[0-9]{1,5})x(-?[0-9]{1,5})@(-?[0-9]{1,4}(?:\\.[0-9]{1,8})?)")

        fun parse(raw: String): PreferredPanelMode? {
            val match = pattern.matchEntire(raw) ?: return null
            val (width, height, hz) = match.destructured
            val size = PixelSize(width.toInt(), height.toInt())
            val rate = hz.toDouble()
            if (size.width != -1 && size.width !in 1..16384) return null
            if (size.height != -1 && size.height !in 1..16384) return null
            if (rate != -1.0 && (rate <= 0.0 || rate > 1000.0)) return null
            if ((size.width == -1 || size.height == -1) && rate == -1.0) return null
            return PreferredPanelMode(size, rate)
        }
    }
}

internal fun preferredTarget(panel: DefaultPanel, hz: Float, current: String): String? {
    val size = panel.size ?: return null
    if (panel.modes.none { it.size == size && it.refreshHz == hz }) return null
    val prior = PreferredPanelMode.parse(current)
    if (current != "none" && prior?.size != size) return null
    // Use the same physical size and exact advertised rate; avoid widening Float representation.
    return PreferredPanelMode(size, hz.toString().toDouble()).encoded()
}
