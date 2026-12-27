package com.moqiu.monex.pulse.monitor

import kotlin.math.abs
import com.moqiu.monex.pulse.permissions.CommandResult

private const val MIN_UNVERIFIED_CURRENT_UA = 10_000L
private const val MAX_CURRENT_UA = 50_000_000L
private val nodeName = Regex("[a-zA-Z0-9_.-]{1,120}")
private val knownGaugeNames = setOf("battery", "bms", "fg", "fuel_gauge", "oplus-gauge", "oplus_gauge")

// Each line comes from a completed, individual sysfs read. A blocked later node must not erase it.
internal fun batteryNodeOutput(result: CommandResult?): String = when {
    result == null -> ""
    result.success || result.exitCode == 124 || result.exitCode == 137 -> result.output
    else -> ""
}

internal data class Gauge(val name: String, val values: Map<String, String>) {
    val isPack get() = values["type"] == "Battery"
    val path get() = "/sys/class/power_supply/$name"
    val status get() = when (values["status"]?.lowercase()) {
        "charging" -> PowerDirection.Charging
        "discharging" -> PowerDirection.Discharging
        "full" -> PowerDirection.Full
        "not charging" -> PowerDirection.NotCharging
        else -> PowerDirection.Unknown
    }
    val present get() = values["present"] != "0"

    fun numeric(key: String) = values[key]?.toLongOrNull()
}

internal fun readGauges(output: String): List<Gauge> = output.lineSequence().take(240)
    .mapNotNull { line ->
        val part = line.split('|', limit = 3)
        if (part.size != 3 || !nodeName.matches(part[0]) || !nodeName.matches(part[1])) null else part
    }.groupBy { it[0] }.map { (name, lines) -> Gauge(name, lines.associate { it[1] to it[2].trim() }) }
    .filter { it.isPack || it.values["type"] == "BMS" || it.name in knownGaugeNames }
    .sortedByDescending { if (it.name == "battery") 2 else if (it.isPack) 1 else 0 }

internal fun describePowerNodes(output: String): String = readGauges(output).joinToString("\n") { gauge ->
    gauge.values.entries.joinToString(" ", prefix = "${gauge.path} ") { (key, raw) ->
        val unit = when (key) {
            "current_now", "current_now_ua" -> "µA"
            "current_now_ma" -> "mA"
            "voltage_now", "voltage_now_uv" -> "µV"
            "voltage_now_mv" -> "mV"
            "temp" -> "×0.1°C"
            "power_now", "power_now_uw" -> "µW"
            "charge_counter" -> "µAh"
            else -> ""
        }
        "$key=$raw$unit"
    }
}

private data class Measured(val value: Long, val path: String)

internal data class ChargeCounter(val microAmpHours: Long, val source: String)

internal fun readChargeCounter(gauges: List<Gauge>, api: Int?): ChargeCounter? {
    val sysfs = gauges.firstNotNullOfOrNull { gauge ->
        val charge = gauge.numeric("charge_counter")?.takeIf { it in 1..100_000_000 }
        if (gauge.isPack && gauge.present && charge != null) ChargeCounter(charge, "${gauge.path}/charge_counter") else null
    }
    return sysfs ?: api?.takeIf { it in 1..100_000_000 }?.let {
        ChargeCounter(it.toLong(), "BatteryManager.charge_counter")
    }
}

internal class ChargeCounterAverage {
    private data class Point(val at: Long, val charge: Long)
    private val points = ArrayDeque<Point>()
    private var source: String? = null
    private var direction: PowerDirection? = null

    fun sample(now: Long, reading: ChargeCounter?, power: PowerReading): PowerReading {
        val sign = when (power.direction) {
            PowerDirection.Charging -> 1
            PowerDirection.Discharging -> -1
            else -> 0
        }
        if (reading == null || direction != power.direction || source != reading.source ||
            (points.lastOrNull()?.let { now - it.at !in 1..5000 } == true)
        ) points.clear()
        direction = power.direction
        source = reading?.source
        if (reading == null || sign == 0) return power
        if (points.lastOrNull()?.let { (reading.microAmpHours - it.charge) * sign < 0 } == true) points.clear()
        points.addLast(Point(now, reading.microAmpHours))
        while (points.isNotEmpty() && (now - points.first().at > 18_000 || points.size > 30)) points.removeFirst()
        if (power.watts != null || power.voltageV == null || points.size < 3) return power
        val first = points.first()
        val elapsed = now - first.at
        if (elapsed < 8000 || points.none { it.charge != first.charge && it.charge != reading.microAmpHours }) return power
        val microAmps = (reading.microAmpHours - first.charge) * 3_600_000.0 / elapsed
        if (abs(microAmps) !in 1000.0..50_000_000.0 || microAmps * sign <= 0) return power
        val seconds = elapsed / 1000
        val kind = if (sign > 0) "充电功率 · 整机功耗暂不可用" else "电池侧放电功耗"
        return power.copy(currentMa = microAmps / 1000, watts = abs(microAmps) * power.voltageV / 1e6,
            reason = "$kind · 电量计实测 ${seconds} 秒平均",
            source = "${reading.source} × 电池电压", averagedSeconds = seconds.toInt(), powerStartNs = first.at * 1_000_000L)
    }
}

private fun Gauge.voltage(): Measured? = listOf("voltage_now_uv", "voltage_now", "voltage_now_mv").firstNotNullOfOrNull { key ->
    val raw = numeric(key) ?: return@firstNotNullOfOrNull null
    val voltage = if (key.endsWith("_mv")) {
        if (raw !in 1..30000) return@firstNotNullOfOrNull null
        raw * 1000
    } else raw
    if (voltage in 1_000_000..30_000_000) Measured(voltage, "$path/$key") else null
}

private fun Gauge.current(direction: PowerDirection, packState: PowerDirection): Measured? {
    if (status != PowerDirection.Unknown && status != direction) return null
    return listOf("current_now_ua", "current_now_ma", "current_now").firstNotNullOfOrNull { key ->
        val raw = numeric(key)?.takeIf { it in -MAX_CURRENT_UA..MAX_CURRENT_UA && it != 0L }
            ?: return@firstNotNullOfOrNull null
        if (key.endsWith("_ma") && abs(raw) > MAX_CURRENT_UA / 1000) return@firstNotNullOfOrNull null
        val micro = if (key.endsWith("_ma")) raw * 1000 else raw
        if (key == "current_now" && abs(micro) < MIN_UNVERIFIED_CURRENT_UA) return@firstNotNullOfOrNull null
        val reportedDirection = if (micro > 0) PowerDirection.Charging else PowerDirection.Discharging
        // Some vendor gauges invert signed current. Normalize only with a corroborating pack state.
        if (reportedDirection != direction && status != direction && packState != direction) return@firstNotNullOfOrNull null
        val signed = if (direction == PowerDirection.Charging) abs(micro) else -abs(micro)
        Measured(signed, "$path/$key")
    }
}

internal fun resolveBattery(
    apiCurrentUa: Int?,
    apiVoltageMv: Int?,
    apiTemperatureDeciC: Int?,
    apiStatus: PowerDirection,
    nodes: String,
    present: Boolean?,
): PowerReading {
    return resolveBattery(apiCurrentUa, apiVoltageMv, apiTemperatureDeciC, apiStatus, readGauges(nodes), present)
}

internal fun resolveBattery(
    apiCurrentUa: Int?,
    apiVoltageMv: Int?,
    apiTemperatureDeciC: Int?,
    apiStatus: PowerDirection,
    nodes: List<Gauge>,
    present: Boolean?,
): PowerReading {
    val gauges = nodes.filter(Gauge::present)
    val pack = gauges.firstOrNull { it.isPack && it.status != PowerDirection.Unknown }
    if (present == false && pack == null) return PowerReading(reason = "系统未报告已装电池，电源节点无可佐证读数")
    val direction = apiStatus.takeUnless { it == PowerDirection.Unknown } ?: pack?.status ?: PowerDirection.Unknown
    if (pack != null && apiStatus != PowerDirection.Unknown && pack.status != apiStatus) {
        return PowerReading(reason = "电池节点与系统充放电状态不一致")
    }
    val physicalFlow = direction == PowerDirection.Charging || direction == PowerDirection.Discharging
    val rootGauge = if (physicalFlow) gauges.firstNotNullOfOrNull { gauge ->
        val current = gauge.current(direction, pack?.status ?: PowerDirection.Unknown)
            ?: return@firstNotNullOfOrNull null
        gauge to current
    } else null
    val rootVoltage = rootGauge?.first?.takeIf(Gauge::isPack)?.voltage()
        ?: gauges.firstNotNullOfOrNull { if (it.isPack) it.voltage() else null }
    val apiVoltage = apiVoltageMv?.takeIf { it in 1000..30000 }?.let { Measured(it.toLong() * 1000, "BatteryManager.voltage") }
    val voltage = rootVoltage ?: apiVoltage ?: rootGauge?.first?.voltage()
    val apiCurrent = apiCurrentUa?.toLong()?.takeIf {
        abs(it) in MIN_UNVERIFIED_CURRENT_UA..MAX_CURRENT_UA &&
            ((it > 0 && direction == PowerDirection.Charging) || (it < 0 && direction == PowerDirection.Discharging))
    }?.let { Measured(it, "BatteryManager.current_now") }
    val current = rootGauge?.second ?: apiCurrent
    val nodeTemperature = gauges.firstNotNullOfOrNull { it.numeric("temp")?.takeIf { degrees -> degrees in -500..1200 }?.div(10.0) }
    val temperature = nodeTemperature ?: apiTemperatureDeciC?.takeIf { it in -500..1200 }?.div(10.0)
    val measured = current?.value?.let { i -> voltage?.value?.let { v -> abs(i).toDouble() * v / 1e12 } }
    val rootPower = if (measured == null && physicalFlow) gauges.firstNotNullOfOrNull { gauge ->
        if (!gauge.isPack || gauge.status != direction) return@firstNotNullOfOrNull null
        listOf("power_now_uw", "power_now").firstNotNullOfOrNull { key ->
            gauge.numeric(key)?.takeIf { abs(it.toDouble()) in 1000.0..250_000_000.0 }
                ?.let { Measured(abs(it), "${gauge.path}/$key") }
        }
    } else null
    val watts = measured ?: rootPower?.value?.div(1e6)
    val source = rootPower?.path ?: if (watts != null) "${current?.path} × ${voltage?.path}" else null
    val reason = when {
        watts != null && direction == PowerDirection.Charging -> "电池充电功率 · 整机功耗暂不可用"
        watts != null -> "电池侧放电功耗"
        !physicalFlow -> "电池未处于可确认的充放电状态"
        current == null && apiCurrentUa != null && abs(apiCurrentUa.toLong()) in 1 until MIN_UNVERIFIED_CURRENT_UA ->
            "系统电流原值 $apiCurrentUa µA 过低且单位未获节点佐证，已跳过"
        current == null -> "电池及电量计未提供可信电流，或电流方向与电池状态冲突"
        else -> "电池未提供有效电压"
    }
    return PowerReading(current?.value?.div(1000.0), voltage?.value?.div(1e6), temperature, direction, watts,
        reason = reason, source = source, currentSource = current?.path, voltageSource = voltage?.path,
        temperatureFromNode = nodeTemperature != null)
}
