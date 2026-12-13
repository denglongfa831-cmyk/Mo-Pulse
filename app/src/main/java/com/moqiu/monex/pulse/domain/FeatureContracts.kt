package com.moqiu.monex.pulse.domain

import kotlinx.coroutines.flow.Flow
import java.io.OutputStream
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.display.DisplayChange
import com.moqiu.monex.pulse.monitor.MonitorSample

data class PixelSize(val width: Int, val height: Int) {
    override fun toString() = "$width × $height"
}

data class ScreenMode(val size: PixelSize, val refreshHz: Float)
data class RecordingSummary(val id: String, val durationMillis: Long)

/** Only the independent privileged transaction may mutate or restore display parameters. */
internal interface DisplayControl {
    fun apply(change: DisplayChange, display: DisplaySnapshot)
    fun confirm()
    fun revert()
    fun recover()
}

internal interface PerformanceMonitor {
    val samples: Flow<MonitorSample>
}

interface PerformanceRecords {
    suspend fun start()
    suspend fun stop(): RecordingSummary
    suspend fun history(): List<RecordingSummary>
    suspend fun export(ids: List<String>, destination: OutputStream)
}
