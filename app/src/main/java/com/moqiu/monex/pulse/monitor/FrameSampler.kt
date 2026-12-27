package com.moqiu.monex.pulse.monitor

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.MonitorRead
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

internal class MonitorSessionLost(message: String) : Exception(message)

internal class FrameSampler(private val context: Context, private val channel: MonitorChannel,
                            private val interactive: StateFlow<Boolean>) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var buffered: FramePulse? = null
    private var recentApp: ForegroundApp? = null
    private var recentAt = 0L

    private val smart = SmartPreferences.get(context)
    private var checkedFocus: String? = null
    private var retryWindows = 0L
    private var lastWindows: List<String> = emptyList()
    private var windowsKnown = false

    private fun inspect(capture: CaptureState): ForegroundSnapshot {
        val focus = channel.read(MonitorRead.Focus)
        val settings = smart.state.value
        // Active captures always inspect visible windows. While counting down, also
        // verify non-target focus changes so a floating app cannot signal an exit.
        val pkg = if (!capture.active && settings.watching && focus.success)
            readWindowFocus(focus.output)?.packageName else null
        val check = pkg != null && (pkg in settings.packages || CaptureRecorder.waitingForStart)
        val probe = capture.active || check && (pkg != checkedFocus || elapsedMs() >= retryWindows)
        if (probe) {
            val visible = channel.read(MonitorRead.VisibleWindows)
            windowsKnown = visible.success
            lastWindows = visible.output.lineSequence().filter(String::isNotBlank).toList()
            checkedFocus = pkg
            retryWindows = when {
                capture.active -> 0
                !windowsKnown -> elapsedMs() + 5000
                lastWindows.any { it.contains("freeform", true) } -> elapsedMs() + 3000
                else -> Long.MAX_VALUE
            }
        } else if (!check) checkedFocus = null
        val windows = if (capture.active || check) lastWindows else emptyList<String>()
        var snapshot = foregroundSnapshot(if (focus.success) focus.output else "", windows)
            .copy(windowsKnown = !(capture.active || check) || windowsKnown, focusKnown = focus.success && focus.output.isNotBlank())
        val own = context.packageName
        if (snapshot.live(own) == null) {
            val activity = channel.read(MonitorRead.Foreground)
            val resumed = activity.takeIf { it.success }?.output?.let(::readForeground)
                ?.takeUnless { it.packageName.endsWith(".systemui") }
            if (resumed != null) {
                snapshot = snapshot.copy(focused = resumed, underlying = resumed)
            } else if (snapshot.shadeFocused(own)) {
                snapshot = snapshot.copy(underlying = recentApp.takeIf { elapsedMs() - recentAt <= 3000 })
            }
        }
        if (snapshot.focused != null && snapshot.focused == snapshot.live(own)) {
            recentApp = snapshot.focused
            recentAt = elapsedMs()
        }
        return snapshot
    }

    private var target: ForegroundApp? = null
    private var name: String? = null
    private var game = false
    private var source: FrameSource? = null
    private var layer: String? = null
    private var tracker = FrameAccumulator()
    private var counted = CounterFrameStats()
    private var reason = "正在检查系统帧数据"
    private var lastEvent = 0L
    private var nextDiscovery = 0L
    private var nextRead = 0L
    private var nextCheck = 0L
    private var nextStatsRetry = 0L
    private var nextTrace = 0L
    private var preferNative = false
    private var lastCounts: Pair<Long, TimeStatsDump>? = null
    private var statsMisses = 0
    private var counterWindow: Long? = null
    private var counterEnd: Long? = null

    private enum class FrameSource(val label: String) {
        Latency("SurfaceFlinger latency"),
        TimeStats("SurfaceFlinger TimeStats 区间 FPS"),
        Timeline("Perfetto FrameTimeline"),
        Hwui("HWUI 实际呈现"),
    }

    suspend fun run(
        observe: (CaptureState, ForegroundSnapshot?, Long, String?) -> Unit,
        publish: (FramePulse) -> Unit,
    ) {
        var locked = false
        var nextForeground = 0L
        var nextPublish = 0L
        var session: String? = null
        try {
            while (currentCoroutineContext().isActive) {
                val now = elapsedMs()
                val capture = CaptureRecorder.state.value
                if (session != capture.session) {
                    locked = false
                    session = capture.session
                    nextForeground = 0
                }
                if (!interactive.value || !power.isInteractive || keyguard.isKeyguardLocked) {
                    if (locked) {
                        if (!interactive.value) interactive.first { it } else delay(600)
                        continue
                    }
                    locked = true
                    observe(capture, null, SystemClock.elapsedRealtimeNanos(), null)
                    recentApp = null
                    if (target != null) {
                        if (tracker.hasPending) publish(snapshot())
                        changeTarget(null)
                    }
                    reason = "屏幕锁定或熄灭，帧采集已暂停"
                    publish(snapshot())
                    nextForeground = 0
                    continue
                }
                locked = false
                if (now >= nextForeground) {
                    val view = inspect(capture)
                    val at = SystemClock.elapsedRealtimeNanos()
                    if (!power.isInteractive || keyguard.isKeyguardLocked) continue
                    // Only current focus drives the single live sampler. A recording is a consumer.
                    val next = view.live(context.packageName)
                    if (target?.packageName != next?.packageName || target?.activity != next?.activity ||
                        next?.task != null && target?.task != null && target?.task != next.task
                    ) {
                        if (target != null && tracker.hasPending) publish(snapshot())
                        changeTarget(next)
                        publish(snapshot())
                        nextPublish = elapsedMs() + 925
                    }
                    observe(capture, view, at, name)
                    if (next == null) reason = "暂时无法识别前台应用"
                    nextForeground = elapsedMs() + if (capture.active || next == null) 500 else 850
                }
                val measuredWindow = target?.let(::sample) ?: false
                buffered?.let(publish)
                buffered = null
                if (measuredWindow || (source != FrameSource.TimeStats && elapsedMs() >= nextPublish)) {
                    publish(snapshot())
                    nextPublish = elapsedMs() + 925
                }
                delay(200)
            }
        } finally {
            stopTimeStats()
        }
    }

    private fun changeTarget(next: ForegroundApp?) {
        stopTimeStats()
        target = next
        source = null
        layer = null
        tracker = FrameAccumulator()
        counted = CounterFrameStats()
        name = null
        game = false
        preferNative = false
        lastEvent = 0
        counterWindow = null
        counterEnd = null
        nextRead = 0
        nextCheck = 0
        nextDiscovery = 0
        nextStatsRetry = 0
        nextTrace = 0
        if (next == null) return
        reason = "正在绑定前台应用图层"
        val pm = context.packageManager
        runCatching {
            val info = pm.getApplicationInfo(next.packageName, 0)
            name = pm.getApplicationLabel(info).toString()
            game = info.category == ApplicationInfo.CATEGORY_GAME
        }
        if (name == null) name = next.packageName
        MonitorDiagnostics.event("fps/target", "package=${next.packageName} activity=${next.activity} task=${next.task} game=$game")
    }

    // Only the currently selected interface polls. Discovery on another interface begins after loss.
    private fun sample(app: ForegroundApp): Boolean {
        if (elapsedMs() < nextRead) return false
        return when (source) {
            FrameSource.Latency -> {
                latency(app)
                false
            }
            FrameSource.TimeStats -> readTimeStats(app)
            FrameSource.Timeline -> timeline(app)
            FrameSource.Hwui -> {
                if (!hwui(app)) nextDiscovery = 0
                else reconsiderActivityWindow(app)
                false
            }
            null -> discover(app)
        }
    }

    private fun discover(app: ForegroundApp): Boolean {
        val now = elapsedMs()
        if (now >= nextDiscovery && findLatency(app)) return false
        if (now >= nextStatsRetry) {
            beginTimeStats()
            return false
        }
        if (Build.VERSION.SDK_INT >= 31 && now >= nextTrace && timeline(app)) return true
        if (!preferNative && !game && hwui(app)) return false
        nextRead = elapsedMs() + 650
        return false
    }

    private fun findLatency(app: ForegroundApp): Boolean {
        nextDiscovery = elapsedMs() + 3500
        val listing = channel.read(MonitorRead.Layers, app.packageName)
        if (!listing.success) {
            reason = "SurfaceFlinger 图层枚举失败（${status(listing)}）"
            return false
        }
        val groups = renderLayerGroups(listing.output, app)
        preferNative = groups.flatten().any(::isNativeLayer)
        val candidates = groups.flatten().filter { !preferNative || isNativeLayer(it) }.take(4)
        MonitorDiagnostics.event("fps/candidates", "package=${app.packageName} latency=${candidates.joinToString(" | ")}", 4000)
        if (candidates.isEmpty()) {
            reason = "未找到归属于前台应用的可呈现图层"
            return false
        }
        val result = channel.read(MonitorRead.PresentBatch, candidates.joinToString("\n"))
        val now = System.nanoTime()
        val answers = latencyBatch(result.output, candidates.size)
        val ranks = groups.flatMapIndexed { index, names -> names.map { it to index } }.toMap()
        val selected = candidates.zip(answers).mapNotNull { (candidate, answer) ->
            val times = presentTimes(answer.raw, now)
            logLatency(candidate, CommandResult(answer.code, answer.raw, result.error), times, now)
            if (answer.code == 0 && fresh(times, now)) LayerTimes(candidate, times) else null
        }.minWithOrNull(compareBy<LayerTimes> { ranks[it.name] }.thenByDescending { recentCount(it.times, now) })
        if (selected == null) {
            reason = "目标图层无新呈现时间戳（${status(result)}）"
            return false
        }
        bind(FrameSource.Latency, selected.name, "选择有新呈现帧的前台图层")
        tracker.seed(selected.times)
        lastEvent = selected.times.last()
        reason = "目标图层已绑定，正在等待新帧"
        nextRead = elapsedMs() + 350
        nextCheck = elapsedMs() + 5000
        return true
    }

    private fun latency(app: ForegroundApp) {
        val chosen = checkNotNull(layer)
        val result = channel.read(MonitorRead.Present, chosen)
        val now = System.nanoTime()
        val times = if (result.success) presentTimes(result.output, now, lastEvent) else emptyList()
        logLatency(chosen, result, times, now)
        if (fresh(times, now)) {
            tracker.addRing(times)
            lastEvent = maxOf(lastEvent, times.last())
            reason = "目标图层实际呈现时间戳"
            nextRead = elapsedMs() + 330
            if (!isNativeLayer(chosen)) reconsiderActivityWindow(app)
            return
        }
        // A stationary ring with the same last event is still attributable during loading.
        if (result.success && (now - lastEvent <= 1_800_000_000L || times.lastOrNull() == lastEvent)) {
            if (elapsedMs() >= nextCheck) {
                nextCheck = elapsedMs() + 3500
                val listing = channel.read(MonitorRead.Layers, app.packageName)
                val candidates = renderLayerGroups(listing.output, app).flatten()
                if (listing.success && chosen in candidates && candidates.any { it != chosen && isNativeLayer(it) }) {
                    if (findLatency(app)) return
                }
                if (listing.success && chosen !in candidates) {
                    bind(null, null, "目标图层已重建")
                    nextDiscovery = 0
                    return
                }
            }
            reason = "当前图层暂时无新呈现"
            nextRead = elapsedMs() + 330
            return
        }
        bind(null, null, "原图层无新帧（${status(result)}），重新枚举")
        nextDiscovery = 0
        nextRead = 0
    }

    private fun reconsiderActivityWindow(app: ForegroundApp) {
        // A game can replace its initial UI window with a BLAST/SurfaceView after loading.
        if (elapsedMs() < nextCheck) return
        nextCheck = elapsedMs() + 5000
        val listing = channel.read(MonitorRead.Layers, app.packageName)
        if (!listing.success || renderLayerGroups(listing.output, app).none { it.any(::isNativeLayer) }) return
        bind(null, null, "出现原生渲染图层，重新绑定")
        nextDiscovery = 0
        nextRead = 0
    }

    private fun beginTimeStats() {
        // FrameX uses SurfaceFlinger TimeStats; use per-layer cumulative snapshots without
        // clearing global counters or adopting the compositor-wide average.
        val before = System.nanoTime()
        val first = TimeStatsGuard.start(context, channel)
        val observed = (before + System.nanoTime()) / 2
        if (!first.success) {
            reason = "TimeStats 无法启用（${status(first)}）"
            MonitorDiagnostics.event("fps/timestats", reason, 4000)
            nextStatsRetry = elapsedMs() + 10_000
            nextRead = elapsedMs() + 200
            return
        }
        lastCounts = if (first.output.isNotBlank()) observed to parseTimeStats(first.output) else null
        statsMisses = 0
        bind(FrameSource.TimeStats, null, reason)
        reason = "TimeStats 正在建立目标图层计数基线"
        nextRead = elapsedMs() + 850
    }

    private fun readTimeStats(app: ForegroundApp): Boolean {
        val before = System.nanoTime()
        val reply = channel.read(MonitorRead.TimeStats)
        val observed = (before + System.nanoTime()) / 2
        nextRead = elapsedMs() + 850
        val dump = reply.takeIf { it.success && it.output.isNotBlank() }?.output?.let(::parseTimeStats)
        val previous = lastCounts
        val candidates = if (previous == null || dump == null) emptyList()
            else timeStatsDeltas(previous.second, dump, observed - previous.first, app)
        lastCounts = dump?.let { observed to it }
        val ownedNames = dump?.layers?.values.orEmpty().filter {
            it.owner == app.packageName || (it.owner == null && layerBelongsTo(it.name, app.packageName))
        }.map { it.name }
        val native = preferNative || ownedNames.any(::isNativeLayer)
        val ranked = renderLayerGroups(ownedNames.joinToString("\n"), app)
        val ranks = ranked.flatMapIndexed { index, names -> names.map { it to index } }.toMap()
        val selected = candidates.filter { !native || isNativeLayer(it.layer) }.filter {
            it.layer in ranks || (dump?.layers?.get(it.layer)?.owner == app.packageName && !layerBelongsTo(it.layer, app.packageName))
        }.minWithOrNull(compareBy<CountedFrames> { ranks[it.layer] ?: if (isNativeLayer(it.layer)) 1 else 2 }
            .thenByDescending { it.layer == layer }.thenByDescending { it.count })
        MonitorDiagnostics.event("fps/timestats", "package=${app.packageName} exit=${reply.exitCode} owners=${ownedNames.take(8)} " +
            "layer=${selected?.layer} frames=${selected?.count} windowNs=${selected?.durationNs} fps=${selected?.fps} " +
            "error=${reply.error ?: if (selected == null) "no advancing attributable counter" else "-"}", 4200)
        if (selected != null) {
            bind(FrameSource.TimeStats, selected.layer, "目标图层计数持续增长")
            counted.add(selected)
            counterWindow = selected.durationNs
            counterEnd = observed + (SystemClock.elapsedRealtimeNanos() - System.nanoTime())
            reason = "TimeStats 区间呈现 FPS，系统未提供逐帧时间戳"
            statsMisses = 0
            return true
        }
        reason = "TimeStats 无目标图层的新呈现计数（${status(reply)}）"
        if (++statsMisses >= 4) {
            stopTimeStats()
            bind(null, null, reason)
            nextStatsRetry = elapsedMs() + 12_000
            nextTrace = 0
            nextRead = 0
        }
        return true
    }

    private fun stopTimeStats() {
        TimeStatsGuard.stop(context, channel)
        lastCounts = null
    }

    private fun timeline(app: ForegroundApp): Boolean {
        val result = channel.read(MonitorRead.Pids, app.packageName)
        val pids = if (result.success) result.output.split(Regex("\\s+")).mapNotNull(String::toIntOrNull)
            .filter { it > 0 }.toSet() else emptySet()
        val reply = channel.read(MonitorRead.Trace)
        val now = SystemClock.elapsedRealtimeNanos()
        val decoded = decodeTracePayload(reply)
        val trace = decoded?.let { parseFrameTrace(it, app, pids, now) }
        val all = trace?.layers.orEmpty()
        if (all.keys.any(::isNativeLayer)) preferNative = true
        val selected = all.map { (name, times) -> LayerTimes(name, times) }
            .filter { fresh(it.times, now) && (!preferNative || isNativeLayer(it.name)) }
            .maxWithOrNull(compareBy<LayerTimes> { it.name == layer }.thenBy { recentCount(it.times, now) })
        MonitorDiagnostics.event("fps/timeline", "exit=${reply.exitCode} bytes=${decoded?.size ?: 0} " +
            "surfaces=${trace?.surfaces} candidates=${all.keys.take(8)} layer=${selected?.name} " +
            "timestamps=${selected?.times?.takeLast(6)} actual=${selected?.times?.size} error=${reply.error ?: trace?.failure ?: "-"}",
            if (selected == null) 4000 else 6000)
        nextTrace = elapsedMs() + if (selected == null) 4500 else 0
        if (selected == null) {
            if (source == FrameSource.Timeline) bind(null, null, "FrameTimeline 无可归属的实际呈现")
            reason = reply.error ?: trace?.failure ?: "FrameTimeline 无可归属的实际呈现"
            nextRead = elapsedMs() + 150
            return false
        }
        bind(FrameSource.Timeline, selected.name, "FrameTimeline 匹配到图层与实际呈现")
        val newTimes = selected.times.filter { it > lastEvent }
        tracker.addWindow(newTimes)
        if (newTimes.isNotEmpty()) lastEvent = newTimes.last()
        reason = "FrameTimeline 目标图层实际呈现"
        nextRead = elapsedMs() + 100
        return true
    }

    private fun hwui(app: ForegroundApp): Boolean {
        val reply = channel.read(MonitorRead.UiFrames, app.packageName)
        val now = System.nanoTime()
        val times = if (reply.success) uiPresentTimes(reply.output, app, now, lastEvent) else emptyList()
        MonitorDiagnostics.event("fps/hwui", "exit=${reply.exitCode} valid=${times.size} rawPresentNs=${times.takeLast(6)} " +
            "error=${reply.error ?: "-"}", 6000)
        nextRead = elapsedMs() + 510
        if (!fresh(times, now) && !(source == FrameSource.Hwui && times.lastOrNull() == lastEvent)) {
            if (source == FrameSource.Hwui) bind(null, null, "HWUI 无有效实际呈现（${status(reply)}）")
            return false
        }
        bind(FrameSource.Hwui, null, "普通应用窗口有明确 HWUI 呈现时间戳")
        if (lastEvent == 0L) {
            tracker.seed(times)
            nextCheck = elapsedMs() + 5000
        } else tracker.addRing(times)
        lastEvent = maxOf(lastEvent, times.last())
        reason = "应用 HWUI 实际呈现帧"
        return true
    }

    private fun bind(nextSource: FrameSource?, nextLayer: String?, why: String) {
        if (source == nextSource && layer == nextLayer) return
        // A new surface must not erase the last measured intervals of the old surface.
        if (tracker.hasPending) buffered = snapshot()
        val prior = source?.label ?: "正在发现"
        source = nextSource
        layer = nextLayer
        tracker = FrameAccumulator()
        counted = CounterFrameStats()
        lastEvent = 0
        counterWindow = null
        counterEnd = null
        reason = why
        MonitorDiagnostics.event("fps/source", "package=${target?.packageName} $prior -> ${nextSource?.label} layer=$nextLayer reason=$why")
    }

    private fun snapshot(): FramePulse {
        val (metrics, batch) = if (source == FrameSource.TimeStats) {
            val stats = counted.tick()
            val window = counterWindow.takeIf { stats.liveFps != null }
            counterWindow = null
            stats to FrameBatch(emptyList(), emptyList(), stats.liveFps == null, window)
        } else tracker.tick()
        MonitorDiagnostics.event("fps/result", "package=${target?.packageName} source=${source?.label} layer=$layer " +
            "validIntervals=${batch.intervalsMs.size} fps=${metrics.liveFps} reason=$reason", 4600)
        val offset = when (source) {
            FrameSource.Timeline -> 0L
            FrameSource.Latency, FrameSource.Hwui -> SystemClock.elapsedRealtimeNanos() - System.nanoTime()
            else -> null
        }
        return FramePulse(target, name, layer, source?.label, metrics, batch.copy(elapsedOffsetNs = offset,
            countEndNs = counterEnd.takeIf { batch.countWindowNs != null }), reason)
    }

    private data class LayerTimes(val name: String, val times: List<Long>)
    private fun recentCount(times: List<Long>, now: Long) = times.count { it >= now - 850_000_000L }
    private fun fresh(times: List<Long>, now: Long) = times.size >= 2 && now - times.last() <= 1_600_000_000L
    private fun status(result: CommandResult) = result.error?.take(120) ?: "exit=${result.exitCode}"

    private fun logLatency(layer: String, reply: CommandResult, times: List<Long>, now: Long) {
        MonitorDiagnostics.event("fps/latency/${layer.hashCode()}", "layer=$layer exit=${reply.exitCode} valid=${times.size} " +
            "rawPresentNs=${times.takeLast(6)} ageNs=${times.lastOrNull()?.let { now - it }} " +
            "raw=${reply.output.lineSequence().take(3).joinToString(" | ").take(240)} error=${reply.error ?: "-"}", 6500)
    }
}
