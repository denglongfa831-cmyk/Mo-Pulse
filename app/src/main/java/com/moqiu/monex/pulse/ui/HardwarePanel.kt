package com.moqiu.monex.pulse.ui

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*

internal fun Map<Source, Support>.available(source: Source) =
    this[source] == Support.Yes || this[source] == Support.Missing

internal fun Map<Source, Support>.showGpu() =
    available(Source.Gpu) || available(Source.GpuClock) || available(Source.GpuTemp)

private fun Double?.reading(unit: String, precision: Int = 0) = number(precision)?.let { "$it $unit" } ?: "—"

@Composable
private fun Disclosure(title: String, open: Boolean) {
    val angle by animateFloatAsState(if (open) -90f else 90f, motion(), label = title)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(title, Type.Section, Modifier.weight(1f), if (open) palette.link else palette.ink)
        Icon(Glyph.Arrow, Modifier.size(16.dp).rotate(angle), palette.muted)
    }
}

@Composable
private fun ChipOverview(
    title: String, open: Boolean, load: Double?, clock: Double?, heat: Double?,
    metrics: List<ChartMetric>, modifier: Modifier, onClick: () -> Unit,
) {
    val percent = metrics.any { it.unit == "%" }
    val frequency = metrics.any { it.unit == "MHz" }
    val thermal = metrics.any { it.unit == "℃" }
    Column(modifier.surfaceMaterial().clickable(onClickLabel = if (open) "收起详情" else "展开详情", onClick = onClick)
        .semantics { stateDescription = if (open) "已展开" else "已收起" }
        .padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Disclosure(title, open)
        when {
            percent -> {
                InstrumentValue(load.number(1), "%", 32, true)
                Meter(((load ?: 0.0) / 100).toFloat())
            }
            frequency -> InstrumentValue(clock.number(0), "MHz", 28, true)
            thermal -> InstrumentValue(heat.number(1), "℃", 28, true)
            else -> Caption("暂无汇总数据")
        }
        if (frequency && percent) Caption(clock.reading("MHz"))
        if (thermal && (percent || frequency)) Caption(heat.reading("℃", 1))
    }
}

@Composable
private fun HardwareTrend(metrics: List<ChartMetric>, core: Int? = null) {
    if (metrics.isEmpty()) return
    var choice by rememberSaveable { mutableStateOf(metrics.first()) }
    val metric = choice.takeIf { it in metrics } ?: metrics.first()
    if (metrics.size > 1) {
        DisplaySegmentedTrack(metrics.map { it.label.substringAfterLast(' ').removePrefix("总") },
            metrics.indexOf(metric), true) { choice = metrics[it] }
    } else Caption(metric.label)
    LivePlot(metric, 60, compact = true, core = core)
}

@Composable
private fun CpuDetails(h: Hardware?, caps: Map<Source, Support>, metrics: List<ChartMetric>, count: Int) {
    var selected by rememberSaveable { mutableStateOf<Int?>(null) }
    val core = selected?.takeIf { it < count }
    val loads = caps.available(Source.Cores)
    val clocks = caps.available(Source.Clock)
    val online = caps.available(Source.Online)
    val perCore = buildList {
        if (loads) add(ChartMetric.Cpu)
        if (clocks) add(ChartMetric.Clock)
    }
    Panel {
        SectionTitle(Build.SOC_MODEL.takeUnless { it.isBlank() || it == "unknown" } ?: "CPU",
            listOfNotNull("$count 核", Build.SUPPORTED_ABIS.firstOrNull()).joinToString(" · "))
        if (core != null && perCore.isNotEmpty()) {
            LabelRow {
                Txt("核心 $core", Type.Label)
                ReportTextButton("全部核心") { selected = null }
            }
            HardwareTrend(perCore, core)
        } else HardwareTrend(metrics)
        if (loads || clocks || online) for (i in 0 until count) {
            val active = h?.online?.contains(i)
            val status = when (active) { true -> "在线"; false -> "离线"; null -> "—" }
            val values = listOfNotNull(
                if (clocks) h?.clocks?.get(i).takeUnless { active == false }.reading("MHz") else null,
                if (loads) h?.loads?.get(i).takeUnless { active == false }.reading("%") else null,
                if (online) status else null,
            )
            Box(Modifier.fillMaxWidth().clickable(enabled = perCore.isNotEmpty(), onClickLabel = "切换核心曲线") {
                selected = if (core == i) null else i
            }.padding(vertical = 7.dp)) {
                InfoRow("核心 $i", values.joinToString(" · "), highlighted = core == i)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun HardwarePanel() {
    val state = MonitorRuntime.state.pageState(numbers = true)
    val session = state.field { it.id }
    val caps = DeviceAbilities.sources.pageState().field { it.second }
    val h = state.field { it.hardware }
    val peak = state.field { it.peakPss }
    if (session == null) {
        Caption("开始监测后查看硬件负载与内存")
        return
    }
    val cpu = remember(caps) { listOf(ChartMetric.Cpu, ChartMetric.Clock, ChartMetric.CpuTemp)
        .filter { caps.available(Source.valueOf(it.name)) } }
    val gpu = remember(caps) { listOf(ChartMetric.Gpu, ChartMetric.GpuClock, ChartMetric.GpuTemp)
        .filter { caps.available(Source.valueOf(it.name)) } }
    var count by remember(session) { mutableIntStateOf(Runtime.getRuntime().availableProcessors().coerceIn(1, 256)) }
    val highest = maxOf(h?.online?.maxOrNull() ?: -1, h?.clocks?.keys?.maxOrNull() ?: -1, h?.loads?.keys?.maxOrNull() ?: -1)
    SideEffect { if (highest >= count) count = (highest + 1).coerceAtMost(256) }
    var expanded by rememberSaveable(session) { mutableStateOf<String?>(null) }
    fun toggle(key: String) { expanded = if (expanded == key) null else key }
    val hasGpu = caps.showGpu()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AdaptiveColumns(minCell = 126.dp, alignment = Alignment.Top) {
            ChipOverview("CPU", expanded == "CPU", h?.cpu, h?.fastest, h?.cpuC, cpu,
                Modifier.weight(1f).fillMaxRowHeight()) { toggle("CPU") }
            if (hasGpu) ChipOverview("GPU", expanded == "GPU", h?.gpu, h?.gpuMHz, h?.gpuC, gpu,
                Modifier.weight(1f).fillMaxRowHeight()) { toggle("GPU") }
        }
        HardwareDetails(expanded == "CPU") { CpuDetails(h, caps, cpu, count) }
        HardwareDetails(expanded == "GPU" && hasGpu) {
            Panel {
                h?.model?.let { SectionTitle(it) }
                if (caps.available(Source.Gpu)) InfoRow("负载", h?.gpu.reading("%", 1))
                if (caps.available(Source.GpuClock)) InfoRow("频率", h?.gpuMHz.reading("MHz"))
                h?.gpuMax?.let { InfoRow("频率上限", it.reading("MHz")) }
                if (caps.available(Source.GpuTemp)) InfoRow("温度", h?.gpuC.reading("℃", 1))
                HardwareTrend(gpu)
            }
        }
        val pss = caps.available(Source.Pss)
        Column(Modifier.fillMaxWidth().surfaceMaterial().clickable { toggle("RAM") }.padding(Rhythm.inset),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Disclosure("内存", expanded == "RAM")
            AdaptiveColumns {
                if (pss) Column(Modifier.weight(1f)) {
                    Caption("游戏占用 · PSS")
                    InstrumentValue(h?.pss.number(0), "MiB", 22)
                }
                Column(Modifier.weight(1f)) {
                    Caption("系统可用")
                    InstrumentValue(h?.available.number(0), "MiB", 22)
                }
            }
            Meter(((h?.used ?: 0.0) / 100).toFloat())
            HardwareDetails(expanded == "RAM") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    InfoRow("使用率", h?.used.reading("%", 1))
                    InfoRow("总量", h?.total.reading("MiB"))
                    if (pss) InfoRow("本次峰值 PSS", peak.reading("MiB"))
                    InfoRow("MoPulse PSS", h?.self.reading("MiB"))
                    HardwareTrend(if (pss) listOf(ChartMetric.Pss, ChartMetric.Memory) else listOf(ChartMetric.Memory))
                }
            }
        }
    }
}

@Composable
private fun HardwareDetails(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(open, enter = expandVertically(motion(), Alignment.Top),
        exit = shrinkVertically(motion(), Alignment.Top)) { content() }
}
