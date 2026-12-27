package com.moqiu.monex.pulse.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import com.moqiu.monex.pulse.permissions.CommandResult

internal enum class PowerDirection(val label: String) {
    Discharging("放电"), Charging("充电"), Full("已充满"), NotCharging("未充电"), Unknown("状态未知")
}

internal data class PowerReading(
    val currentMa: Double? = null,
    val voltageV: Double? = null,
    val temperatureC: Double? = null,
    val direction: PowerDirection = PowerDirection.Unknown,
    val watts: Double? = null,
    val avgWatts: Double? = null,
    val peakWatts: Double? = null,
    val reason: String = "等待系统电池读数",
    val source: String? = null,
    val averagedSeconds: Int? = null,
    val currentSource: String? = null,
    val voltageSource: String? = null,
    val temperatureFromNode: Boolean = false,
    val currentAtNs: Long? = null,
    val voltageAtNs: Long? = null,
    val temperatureAtNs: Long? = null,
    val powerAtNs: Long? = null,
    val powerStartNs: Long? = null,
)

internal fun nodeMidpoint(start: Long, end: Long): Long? =
    if (start >= 0 && end - start in 0..600_000_000L) start + (end - start) / 2 else null

internal fun recentBatteryField(at: Long?, now: Long) = at != null && now - at in 0..SAMPLE_HOLD_NS

internal class BatteryPowerSampler(private val context: Context) : AutoCloseable {
    private val manager = context.getSystemService(BatteryManager::class.java)
    @Volatile private var battery: Pair<Intent, Long>? = null
    private var active = false
    private val counterAverage = ChargeCounterAverage()
    private class Totals(var sum: Double = 0.0, var count: Long = 0, var peak: Double = 0.0)
    private val statistics = mutableMapOf<PowerDirection, Totals>()
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { battery = intent to SystemClock.elapsedRealtimeNanos() }
    }

    fun start() {
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
            battery = it to SystemClock.elapsedRealtimeNanos()
        }
        active = true
    }

    fun read(query: CommandResult? = null, nodeAtNs: Long? = null): PowerReading {
        val broadcast = battery
        val intent = broadcast?.first
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val direction = when (intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> if (plugged > 0) PowerDirection.Charging else PowerDirection.Unknown
            BatteryManager.BATTERY_STATUS_DISCHARGING -> if (plugged == 0) PowerDirection.Discharging else PowerDirection.Unknown
            BatteryManager.BATTERY_STATUS_FULL -> PowerDirection.Full
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> PowerDirection.NotCharging
            else -> PowerDirection.Unknown
        }
        val current = runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrNull()
        val currentAt = SystemClock.elapsedRealtimeNanos()
        val fresh = intent.takeIf { recentBatteryField(broadcast?.second, currentAt) }
        val voltage = fresh?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Int.MIN_VALUE)
        val temperature = fresh?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val nodes = batteryNodeOutput(query.takeIf { recentBatteryField(nodeAtNs, currentAt) })
        val present = intent?.takeIf { it.hasExtra(BatteryManager.EXTRA_PRESENT) }
            ?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)
        val charge = runCatching { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) }.getOrNull()
        val gauges = readGauges(nodes)
        val counter = readChargeCounter(gauges, charge)
        val counterAt = if (counter?.source?.startsWith("/sys/") == true) nodeAtNs ?: currentAt else currentAt
        val sample = counterAverage.sample(counterAt / 1_000_000L, counter,
            resolveBattery(current, voltage, temperature, direction, gauges, present))
        val reading = if (query?.success == false && sample.source?.contains("/sys/class/power_supply/") == true) {
            sample.copy(reason = "${sample.reason} · 节点查询中断，采用已读完的字段")
        } else sample
        MonitorDiagnostics.deferred("power/raw", 9000) {
            "BatteryManager current_now=$current µA voltage=$voltage mV " +
            "temp=$temperature 0.1°C charge_counter=$charge µAh status=$direction plugged=$plugged present=$present\n" +
            describePowerNodes(nodes) + "\nselected=${reading.source ?: "-"} I=${reading.currentMa} mA " +
            "V=${reading.voltageV} V W=${reading.watts} ${reading.reason}"
        }
        reading.watts?.let {
            val stats = statistics.getOrPut(reading.direction, ::Totals)
            stats.sum += it
            stats.count++
            stats.peak = maxOf(stats.peak, it)
        }
        val stats = statistics[reading.direction]
        val currentTime = reading.currentMa?.let {
            if (reading.averagedSeconds != null) counterAt
            else if (reading.currentSource?.startsWith("/sys/") == true) nodeAtNs else currentAt
        }
        val voltageTime = reading.voltageV?.let {
            if (reading.voltageSource?.startsWith("/sys/") == true) nodeAtNs else broadcast?.second
        }
        val tempTime = reading.temperatureC?.let { if (reading.temperatureFromNode) nodeAtNs else broadcast?.second }
        val powerTime = reading.watts?.let {
            if (reading.source?.contains("/power_now") == true) nodeAtNs
            else currentTime?.let { maxOf(it, voltageTime ?: it) }
        }
        return reading.copy(avgWatts = stats?.let { it.sum / it.count }, peakWatts = stats?.peak,
            currentAtNs = currentTime, voltageAtNs = voltageTime, temperatureAtNs = tempTime, powerAtNs = powerTime)
    }

    override fun close() {
        if (active) runCatching { context.unregisterReceiver(receiver) }
        active = false
    }
}
