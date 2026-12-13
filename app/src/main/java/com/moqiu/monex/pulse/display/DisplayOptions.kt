package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.domain.ScreenMode
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class SizePreset(val label: String, val shortEdge: Int?) {
    Default("默认", null), P720("720P", 720), P1080("1080P", 1080),
    K15("1.5K", 1260), K2("2K", 1440), K4("4K", 2160);

    fun size(original: PixelSize): PixelSize {
        val edge = shortEdge ?: return original
        return if (original.width <= original.height) {
            PixelSize(edge, matchingEdge(edge, original.width, original.height))
        } else {
            PixelSize(matchingEdge(edge, original.height, original.width), edge)
        }
    }
}

internal fun matchingEdge(edge: Int, base: Int, pairedBase: Int): Int =
    (edge * pairedBase.toDouble() / base).roundToInt()

internal fun matchedDpi(originalDpi: Int, original: PixelSize, target: PixelSize): Int =
    (originalDpi * minOf(target.width, target.height).toDouble() / minOf(original.width, original.height)).roundToInt()

internal fun aspectChanged(original: PixelSize, target: PixelSize) =
    abs(target.width.toDouble() / target.height / (original.width.toDouble() / original.height) - 1) > .01

internal fun supportedRates(modes: List<ScreenMode>, active: PixelSize? = null): List<Float> =
    modes.asSequence().filter { active == null || it.size == active }.map { it.refreshHz }
        .filter { it in 1f..1000f }.sorted().distinctBy(Float::rateLabelKey).toList()

internal fun Float.rateLabelKey() = (this * 100).roundToInt()

internal fun PixelSize.validOverride() = width in 200..16384 && height in 200..16384
internal val allowedDensity = 72..1000
internal fun Int.validDensity() = this in allowedDensity

internal sealed interface Change<out T> {
    data object Unchanged : Change<Nothing>
    data object Reset : Change<Nothing>
    data class Set<T>(val value: T) : Change<T>
}

internal data class DisplayChange(
    val size: Change<PixelSize> = Change.Unchanged,
    val dpi: Change<Int> = Change.Unchanged,
) {
    val isEmpty get() = size == Change.Unchanged && dpi == Change.Unchanged
}

internal fun DisplayChange.arguments(): List<String> {
    val dimensions = when (size) {
        Change.Unchanged -> "-"
        Change.Reset -> "reset"
        is Change.Set -> size.value.let { "${it.width}x${it.height}" }
    }
    val density = when (dpi) {
        Change.Unchanged -> "-"
        Change.Reset -> "reset"
        is Change.Set -> dpi.value.toString()
    }
    // Keep the existing journal layout so pending transactions from older builds can recover.
    return listOf(dimensions, density, "-", "-")
}
