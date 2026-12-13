package com.moqiu.monex.pulse.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.domain.ScreenMode

internal data class DefaultPanel(val size: PixelSize?, val hz: Float?, val modes: List<ScreenMode>)

internal fun Display.Mode.panelRate(): Float? = refreshRate.takeIf { it.isFinite() && it > 0f }

internal fun Display.Mode.panelSize(): PixelSize? =
    PixelSize(physicalWidth, physicalHeight).takeIf { it.width > 0 && it.height > 0 }

internal fun Display.panelModes(): List<ScreenMode> = supportedModes.mapNotNull { mode ->
    val size = mode.panelSize() ?: return@mapNotNull null
    val hz = mode.panelRate() ?: return@mapNotNull null
    ScreenMode(size, hz)
}.distinct().sortedWith(compareBy({ it.size.width }, { it.size.height }, { it.refreshHz }))

internal fun readDefaultPanel(context: Context): DefaultPanel {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        ?: return DefaultPanel(null, null, emptyList())
    val active = display.mode
    return DefaultPanel(active.panelSize(), active.panelRate(), display.panelModes())
}

internal fun defaultPanelRate(context: Context): Float? =
    context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.panelRate()
