package com.moqiu.monex.pulse.device

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.domain.ScreenMode
import com.moqiu.monex.pulse.permissions.PrivilegedCommands
import com.moqiu.monex.pulse.permissions.ReadCommand
import com.moqiu.monex.pulse.permissions.runReadProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class Reported<T>(val value: T? = null, val reason: String = "") {
    fun text(format: (T) -> String = { it.toString() }): String = value?.let(format) ?: "不可用"
}

data class DeviceIdentity(
    val brand: String = Build.BRAND,
    val model: String = Build.MODEL,
    val version: String = Build.VERSION.RELEASE,
    val api: Int = Build.VERSION.SDK_INT,
    val abi: String = Build.SUPPORTED_ABIS.joinToString(" / "),
)

data class DisplaySnapshot(
    val logicalSize: Reported<PixelSize> = Reported(reason = "Android 尚未报告活动显示器"),
    val logicalDpi: Reported<Int> = Reported(reason = "Android 尚未报告逻辑密度"),
    val physicalSize: Reported<PixelSize> = Reported(reason = "Android 尚未报告活动显示模式"),
    val physicalDpi: Reported<Pair<Float, Float>> = Reported(reason = "Android 未报告有效的物理像素密度"),
    val refreshHz: Reported<Float> = Reported(reason = "Android 未报告活动刷新率"),
    val modes: List<ScreenMode> = emptyList(),
    val displayId: Int? = null,
    val rotation: Int = Surface.ROTATION_0,
) {
    val naturalLogicalSize: PixelSize? get() = logicalSize.value?.let {
        if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) PixelSize(it.height, it.width) else it
    }
}

data class OriginalDisplay(
    val size: Reported<PixelSize> = Reported(reason = "尚未读取 WindowManager 初始值"),
    val density: Reported<Int> = Reported(reason = "尚未读取 WindowManager 初始值"),
)

data class BatterySnapshot(
    val percent: Reported<Int> = Reported(reason = "电池广播未提供有效电量"),
    val temperatureC: Reported<Float> = Reported(reason = "电池广播未提供温度"),
    val voltageMv: Reported<Int> = Reported(reason = "电池广播未提供有效电压"),
)

class DeviceReader(private val activity: Activity) {
    val identity = DeviceIdentity()
    private val manager = activity.getSystemService(DisplayManager::class.java)
    private val displayState = MutableStateFlow(DisplaySnapshot())
    private val batteryState = MutableStateFlow(BatterySnapshot())
    val display = displayState.asStateFlow()
    val battery = batteryState.asStateFlow()
    private var observing = false
    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refreshDisplay()
        override fun onDisplayRemoved(displayId: Int) = refreshDisplay()
        override fun onDisplayChanged(displayId: Int) = refreshDisplay()
    }
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateBattery(intent)
    }

    fun start() {
        refreshDisplay()
        if (observing) return
        observing = true
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        // This protected system broadcast needs no app permission.
        activity.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::updateBattery)
    }

    fun stop() {
        if (!observing) return
        observing = false
        activity.unregisterReceiver(batteryReceiver)
        manager.unregisterDisplayListener(listener)
    }

    fun refreshDisplay() {
        val active = activity.display
        if (active == null) {
            displayState.value = DisplaySnapshot()
            return
        }
        val metrics = DisplayMetrics()
        active.getRealMetrics(metrics)
        val logicalSize = Reported(
            PixelSize(metrics.widthPixels, metrics.heightPixels).takeIf { it.width > 0 && it.height > 0 },
            "Android 未报告有效的逻辑分辨率",
        )
        val physical = active.mode
        displayState.value = DisplaySnapshot(
            logicalSize = logicalSize,
            logicalDpi = Reported(metrics.densityDpi.takeIf { it > 0 }, "Android 未报告有效的逻辑 DPI"),
            physicalSize = Reported(
                physical.panelSize(),
                "Android 未报告有效的物理显示模式",
            ),
            physicalDpi = Reported(
                (metrics.xdpi to metrics.ydpi).takeIf { (x, y) -> x > 0 && y > 0 && x.isFinite() && y.isFinite() },
                "Android 未报告有效的物理像素密度",
            ),
            refreshHz = Reported(physical.panelRate(), "Android 未报告活动刷新率"),
            modes = active.panelModes(),
            displayId = active.displayId,
            rotation = active.rotation,
        )
    }

    private fun updateBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        batteryState.value = BatterySnapshot(
            Reported(if (scale > 0 && level in 0..scale) (level * 100.0 / scale).toInt() else null, "系统未报告有效电量"),
            Reported(temperature.takeIf { it != Int.MIN_VALUE && intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) }
                ?.div(10f), "系统未报告电池温度"),
            Reported(voltage.takeIf { it > 0 }, "系统未报告电池电压"),
        )
    }

    suspend fun originals(displayId: Int?, privileged: PrivilegedCommands?): OriginalDisplay {
        val reason = when (displayId) {
            null -> "当前显示器不可用"
            Display.DEFAULT_DISPLAY -> "WindowManager 未返回初始值，可能需要已验证的 Root"
            else -> "此版本仅读取内置默认显示器的 WindowManager 初始值"
        }
        if (displayId != Display.DEFAULT_DISPLAY) return OriginalDisplay(Reported(reason = reason), Reported(reason = reason))
        suspend fun query(command: ReadCommand) = withContext(Dispatchers.IO) {
            val public = runReadProcess(command)
            if (public.success && public.output.contains("Physical ", ignoreCase = true)) public
            else privileged?.execute(command) ?: public
        }
        val size = query(ReadCommand.DisplaySize)
        val density = query(ReadCommand.DisplayDensity)
        return OriginalDisplay(
            Reported(
                parseOriginalSize(size.output).takeIf { size.success },
                if (privileged != null && !size.success) "读取初始分辨率失败，可在权限管理中重新验证" else reason,
            ),
            Reported(
                parseOriginalDensity(density.output).takeIf { density.success },
                if (privileged != null && !density.success) "读取初始 DPI 失败，可在权限管理中重新验证" else reason,
            ),
        )
    }

}
