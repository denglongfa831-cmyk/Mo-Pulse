package com.moqiu.monex.pulse.monitor

import android.app.ActivityManager
import android.content.Context
import android.os.*
import com.moqiu.monex.pulse.permissions.*
import kotlinx.coroutines.flow.MutableStateFlow

internal enum class Source(val title: String, val flag: Char) {
    Cpu("CPU 总负载", 'c'), Cores("核心负载", 'c'), Clock("核心频率", 'f'), Online("在线核心", 'o'),
    CpuTemp("CPU 温度", 't'), Gpu("GPU 负载", 'l'), GpuClock("GPU 频率", 'g'), GpuTemp("GPU 温度", 't'),
    Pss("前台应用 PSS", 'p')
}
internal enum class Support(val label: String) {
    Checking("正在检测"), Yes("支持"), Missing("暂时缺测"), No("不支持"), Lost("权限断开")
}

internal data class Hardware(
    val at: Long, val cpu: Double? = null, val loads: Map<Int, Double> = emptyMap(),
    val clocks: Map<Int, Double> = emptyMap(), val online: Set<Int>? = null,
    val cpuC: Double? = null, val gpu: Double? = null, val gpuMHz: Double? = null,
    val gpuMax: Double? = null, val gpuC: Double? = null, val model: String? = null,
    val total: Double? = null, val available: Double? = null, val pss: Double? = null,
    val self: Double? = null, val pkg: String? = null,
) {
    val used get() = total?.let { t -> available?.let { 100 - it * 100 / t } }
    val fastest get() = clocks.values.maxOrNull()
    fun has(s: Source) = when (s) {
        Source.Cpu -> cpu != null
        Source.Cores -> loads.isNotEmpty()
        Source.Clock -> clocks.isNotEmpty()
        Source.Online -> online != null
        Source.CpuTemp -> cpuC != null
        Source.Gpu -> gpu != null
        Source.GpuClock -> gpuMHz != null
        Source.GpuTemp -> gpuC != null
        Source.Pss -> pss != null
    }
}

internal class HardwareParser {
    private var ticks = mapOf<Int, List<Long>>()
    private var last = 0L
    fun read(body: String, owner: ExecutionIdentity, at: Long): Hardware? {
        if (at <= last || body.lineSequence().firstOrNull() != "uid="+owner.uid) return null
        val fields = mutableMapOf<String, String>()
        val next = mutableMapOf<Int, List<Long>>()
        val loads = mutableMapOf<Int, Double>()
        val clocks = mutableMapOf<Int, Double>()
        for (line in body.lineSequence()) {
            if (line.startsWith("cpu") && '=' !in line) {
                val row = line.trim().split(whitespace)
                val i = if (row.first() == "cpu") -1 else row.first().drop(3).toIntOrNull() ?: continue
                val v = row.drop(1).take(8).mapNotNull { it.toLongOrNull()?.takeIf { n -> n in 0..Long.MAX_VALUE / 16 } }
                if (v.size != 8 || i !in -1..255) continue
                next[i] = v
                val old = ticks[i] ?: continue
                if (at-last !in 100_000_000..5_000_000_000L || v.indices.any { v[it] < old[it] }) continue
                val delta = v.sum() - old.sum()
                val idle = v[3]-old[3] + v[4]-old[4]
                if (delta > 0) loads[i] = (delta-idle)*100.0/delta
            } else {
                val k = line.substringBefore('=')
                val raw = line.substringAfter('=', "").trim()
                when {
                    k == "tc" || k == "tg" -> {
                        val n = raw.toIntOrNull() ?: continue
                        if (n in 1000..125000 && n > (fields[k]?.toIntOrNull() ?: 0)) fields[k] = raw
                    }
                    k.startsWith("cpu") -> {
                        val i = k.drop(3).toIntOrNull() ?: continue
                        val freq = raw.toLongOrNull() ?: continue
                        if (i in 0..255 && freq in 10000..8000000) clocks[i] = freq/1000.0
                    }
                    else -> fields[k] = raw
                }
            }
        }
        ticks = next
        last = at
        val online = fields["online"]?.let { parseOnline(it) }
        if (online != null) clocks.keys.retainAll(online)
        fun mhz(k: String) = fields[k]?.toLongOrNull()?.takeIf { it in 1_000_000..5_000_000_000L }?.div(1e6)
        fun thermal(k: String) = fields[k]?.toDoubleOrNull()?.takeIf { owner.root }?.div(1000)
        return Hardware(at, loads.remove(-1), loads, clocks, online, thermal("tc"),
            fields["busy"]?.removeSuffix("%")?.trim()?.toDoubleOrNull()?.takeIf { owner.root && it in 0.0..100.0 },
            mhz("gpu"), mhz("max"), thermal("tg"), fields["model"]?.take(64)?.ifBlank { null },
            pss = fields["pss"]?.toLongOrNull()?.takeIf { it in 1..268435456 }?.div(1024.0))
    }
    private fun parseOnline(text: String): Set<Int>? {
        val result = mutableSetOf<Int>()
        for (span in text.split(',')) {
            val a = span.substringBefore('-').toIntOrNull() ?: return null
            val b = span.substringAfter('-').toIntOrNull() ?: return null
            if (a !in 0..255 || b !in a..255) return null
            result.addAll(a..b)
        }
        return result
    }
    private companion object { val whitespace = Regex("\\s+") }
}

internal class Availability(val owner: ExecutionIdentity) {
    private val misses = mutableMapOf<Source, Int>()
    val states = Source.entries.associateWith {
        if (!owner.root && it.flag in "lt") Support.No else Support.Checking
    }.toMutableMap()
    fun newTarget() {
        misses.remove(Source.Pss)
        states[Source.Pss] = Support.Checking
    }
    fun update(h: Hardware, tried: String) {
        for (s in Source.entries) {
            if (s.flag !in tried || states[s] == Support.No) continue
            states[s] = when {
                h.has(s) -> Support.Yes
                states[s] in listOf(Support.Yes, Support.Missing) -> Support.Missing
                misses.merge(s, 1, Int::plus)!! >= 3 -> Support.No
                else -> Support.Checking
            }
        }
    }
}

internal object DeviceAbilities {
    val sources = MutableStateFlow<Pair<ExecutionIdentity?, Map<Source, Support>>>(null to emptyMap())
    @Volatile var generation = 0L
    fun reset(owner: ExecutionIdentity?) {
        generation++
        sources.value = owner to (owner?.let { Availability(it).states } ?: Source.entries.associateWith { Support.Lost })
    }
    fun probe(mode: WorkMode, owner: ExecutionIdentity) {
        val token = generation
        val session = mode.backend()?.openMonitor {} ?: return
        session.use {
            if (it.owner != owner) return
            val parser = HardwareParser()
            val availability = Availability(owner)
            repeat(3) {
                val flags = if (owner.root) "cfglto" else "cfgo"
                val result = session.read(MonitorRead.Hardware, owner.uid.toString()+":$flags:-")
                if (!result.success) return
                val h = parser.read(result.output, owner, SystemClock.elapsedRealtimeNanos()) ?: return
                availability.update(h, flags)
                if (token != generation) return
                sources.value = owner to availability.states.toMap()
                if (it < 2) Thread.sleep(180)
            }
        }
    }
}

internal class HardwareSampler(context: Context) {
    private val manager = context.getSystemService(ActivityManager::class.java)
    private val mem = ActivityManager.MemoryInfo()
    private var parser = HardwareParser()
    private var availability: Availability? = null
    private var generation = -1L
    private var next = 0L
    private var thermal = 0L
    private var memory = 0L
    private var packageName: String? = null
    fun sample(channel: MonitorChannel, pkg: String?): Hardware? {
        val now = elapsedMs()
        if (now < next) return null
        next = now + 960
        val owner = channel.owner
        if (availability?.owner != owner || generation != DeviceAbilities.generation) {
            generation = DeviceAbilities.generation
            availability = Availability(owner)
            parser = HardwareParser()
        }
        val caps = requireNotNull(availability)
        val flags = caps.states.filterValues { it != Support.No }.keys.map { it.flag }.distinct()
            .filter { it != 'p' && (it != 't' || now >= thermal) }.joinToString("")
        if ('t' in flags) thermal = now + 2550
        if (pkg != null && pkg != packageName) {
            packageName = pkg
            caps.newTarget()
        }
        val checkMemory = now >= memory
        val target = pkg?.takeIf { checkMemory && caps.states[Source.Pss] != Support.No }
        val start = SystemClock.elapsedRealtimeNanos()
        val h = if (flags.isEmpty() && target == null) Hardware(start) else {
            val result = channel.read(MonitorRead.Hardware, owner.uid.toString()+":"+flags+":"+(target ?: "-"))
            val end = SystemClock.elapsedRealtimeNanos()
            if (end-start > 200_000_000) next = elapsedMs() + 2200
            if (!result.success) return null
            parser.read(result.output, owner, nodeMidpoint(start,end) ?: return null) ?: return null
        }
        caps.update(h, flags + if (target != null) "p" else "")
        if (generation == DeviceAbilities.generation) DeviceAbilities.sources.value = owner to caps.states.toMap()
        manager.getMemoryInfo(mem)
        val self = if (checkMemory) {
            memory = now + 7200
            Debug.getPss().takeIf { it > 0 }?.div(1024.0)
        } else null
        return h.copy(total = mem.totalMem.takeIf { it > 0 }?.div(1048576.0),
            available = mem.availMem.takeIf { it in 0..mem.totalMem }?.div(1048576.0),
            pss = h.pss?.takeIf { it <= mem.totalMem / 1048576.0 }, self = self, pkg = pkg)
    }
}
