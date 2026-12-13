package com.moqiu.monex.pulse.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.OriginalDisplay
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.domain.PixelSize
import kotlin.math.roundToInt

internal class DisplayDraft {
    var preset by mutableStateOf<SizePreset?>(null)
    var custom by mutableStateOf<PixelSize?>(null)
    var lockRatio by mutableStateOf(true)
    var manualDpi by mutableStateOf<Int?>(null)
    var autoDpi by mutableStateOf(false)

    fun targets(display: DisplaySnapshot, original: OriginalDisplay): DisplayTargets {
        val selectedSize = custom ?: preset?.let { original.size.value?.let(it::size) }
        val size = selectedSize ?: display.naturalLogicalSize
        val matched = matchingDensity(original, size)
        val dpi = if (autoDpi) matched else manualDpi
        val issue = when {
            (preset != null || custom != null) && selectedSize?.validOverride() != true -> "目标分辨率超出允许范围或无法计算"
            (autoDpi || manualDpi != null) && dpi?.validDensity() != true -> "目标 DPI 超出允许范围或缺少原始参数"
            else -> null
        }
        return DisplayTargets(size, dpi ?: display.logicalDpi.value, matched,
            pendingDisplayChange(display, selectedSize, dpi), issue)
    }

    fun reset(item: DisplayRestore) {
        if (item == DisplayRestore.Resolution || item == DisplayRestore.All) {
            preset = null
            custom = null
        }
        if (item == DisplayRestore.Density || item == DisplayRestore.All) {
            manualDpi = null
            autoDpi = false
        }
    }

    companion object {
        val Saver = listSaver<DisplayDraft, Any>(
            save = {
                listOf(it.preset?.name.orEmpty(), it.custom?.width ?: 0, it.custom?.height ?: 0,
                    it.lockRatio, it.manualDpi ?: 0, it.autoDpi)
            },
            restore = { values ->
                DisplayDraft().apply {
                    preset = SizePreset.entries.find { it.name == values[0] }
                    val width = values[1] as Int
                    if (width > 0) custom = PixelSize(width, values[2] as Int)
                    lockRatio = values[3] as Boolean
                    manualDpi = (values[4] as Int).takeIf { it > 0 }
                    autoDpi = values[5] as Boolean
                }
            },
        )
    }
}

internal data class DisplayTargets(
    val size: PixelSize?,
    val dpi: Int?,
    val matchedDpi: Int?,
    val change: DisplayChange,
    val issue: String?,
)

internal enum class DisplayRestore(val label: String) {
    Resolution("恢复原始分辨率"), Density("恢复原始 DPI"),
    All("恢复分辨率与 DPI");

    fun change(): DisplayChange = DisplayChange(
        size = if (this == Resolution || this == All) Change.Reset else Change.Unchanged,
        dpi = if (this == Density || this == All) Change.Reset else Change.Unchanged,
    )
}

internal fun pendingDisplayChange(
    display: DisplaySnapshot, size: PixelSize?, dpi: Int?,
): DisplayChange = DisplayChange(
    size?.takeIf { it != display.naturalLogicalSize }?.let { Change.Set(it) } ?: Change.Unchanged,
    dpi?.takeIf { it != display.logicalDpi.value }?.let { Change.Set(it) } ?: Change.Unchanged,
)

internal fun matchingDensity(original: OriginalDisplay, size: PixelSize?): Int? {
    if (size == null || size.width <= 0 || size.height <= 0) return null
    val base = original.size.value ?: return null
    val dpi = original.density.value ?: return null
    return matchedDpi(dpi, base, size)
}

internal fun densitySliderRange(display: DisplaySnapshot, targetSize: PixelSize?, reference: Int?): IntRange? {
    val current = display.logicalDpi.value ?: return null
    val effectiveSize = display.naturalLogicalSize ?: return null
    val size = targetSize ?: effectiveSize
    if (!size.validOverride() || current <= 0) return null
    val referenceDpi = (reference ?: current).coerceIn(allowedDensity)
    val currentWidthDp = minOf(effectiveSize.width, effectiveSize.height) * 160.0 / current
    val minimumWidthDp = minOf(currentWidthDp, 320.0)
    val widthLimitDpi = (minOf(size.width, size.height) * 160.0 / minimumWidthDp).toInt()
    val upper = minOf((referenceDpi * 1.40).roundToInt(), widthLimitDpi, allowedDensity.last)
    val lower = (referenceDpi * .72).roundToInt().coerceAtLeast(allowedDensity.first)
    return if (upper > lower) lower..upper else null
}

internal fun DisplaySafety.canApplyDisplay() = !busy && !recoveryRequired && capability.canChangeSize
