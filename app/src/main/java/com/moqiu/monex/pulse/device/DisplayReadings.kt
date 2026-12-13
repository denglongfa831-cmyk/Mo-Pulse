package com.moqiu.monex.pulse.device

import com.moqiu.monex.pulse.domain.PixelSize
import java.util.Locale

private val initialSize = Regex("""(?im)^\h*Physical size:\h*(\d+)\h*x\h*(\d+)\h*\r?$""")
private val initialDensity = Regex("""(?im)^\h*Physical density:\h*(\d+)\h*\r?$""")

internal fun parseOriginalSize(output: String): PixelSize? {
    val match = initialSize.find(output) ?: return null
    val width = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val height = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return PixelSize(width, height)
}

internal fun parseOriginalDensity(output: String): Int? =
    initialDensity.find(output)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

internal fun Float.decimal(): String =
    String.format(Locale.ROOT, "%.2f", this).trimEnd('0').trimEnd('.')
