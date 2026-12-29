package com.moqiu.monex.pulse.ui

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.recording.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import kotlinx.coroutines.*

@Composable
internal fun CapabilitiesPage(mode: WorkMode, manager: PermissionManager, permission: PermissionState,
                              size: Boolean, rate: Boolean) {
    val owner = manager.identity(mode)
    val caps by DeviceAbilities.sources.pageState()
    var refresh by remember { mutableIntStateOf(0) }
    val normal = mode == WorkMode.Normal
    var probing by remember { mutableStateOf(false) }
    LaunchedEffect(owner,refresh) {
        if (owner != null && permission.verified(mode)) {
            probing = true
            try {
                if (refresh > 0) DeviceAbilities.reset(owner)
                withContext(Dispatchers.IO) { DeviceAbilities.probe(mode,owner) }
            } finally { probing = false }
        }
    }
    Panel {
        SectionTitle(owner?.label ?: if (normal) "普通模式" else "权限断开",
            if (normal) "UID "+android.os.Process.myUid() else owner?.let { "UID "+it.uid }.orEmpty())
        if (!normal) Action(if (probing) "正在检测" else "重新检测",Modifier.fillMaxWidth(),enabled = !probing) {
            if (owner == null) manager.onResume(mode) else refresh++
        }
        InfoRow("录屏与高能回放","按次授权")
        InfoRow("系统内存","支持")
        if (!normal) {
            InfoRow("分辨率与 DPI",if (size) "安全回退可用" else "未确认")
            InfoRow("刷新率策略",if (rate && owner != null) "可请求" else "未确认")
            val vendor = (Build.BRAND+" "+Build.MANUFACTURER).lowercase()
            if (owner?.root == true && Build.VERSION.SDK_INT == 37 && listOf("oneplus","oppo","realme").any(vendor::contains))
                InfoRow("物理模式切换","按档位验证")
            InfoRow("帧率与帧时间","按目标图层检测")
            InfoRow("整机能效","按同步样本计算")
        }
    }
    if (!normal) Module("硬件数据源") {
        for (source in Source.entries) {
            val state = if (owner == null) Support.Lost else caps.second[source] ?: Support.Checking
            InfoRow(source.title,if (source == Source.Pss && state == Support.Checking) "等待前台应用" else state.label)
        }
    }
}

@Composable
internal fun HardwarePanel() {
    val state by MonitorRuntime.state.pageState(numbers = true)
    val caps by DeviceAbilities.sources.pageState()
    val h = state.hardware.takeIf { state.running }
    fun has(source: Source) = caps.second[source] in listOf(Support.Yes,Support.Missing)
    val clock = has(Source.Clock)
    val loads = has(Source.Cores)
    val indices = remember(h?.online,h?.clocks?.keys,h?.loads?.keys) {
        val count = maxOf(Runtime.getRuntime().availableProcessors(),
            (listOfNotNull(h?.online?.maxOrNull(),h?.clocks?.keys?.maxOrNull(),h?.loads?.keys?.maxOrNull()).maxOrNull() ?: -1)+1)
        (0 until count.coerceAtMost(256)).toList()
    }
    Module("CPU",listOf(Build.SOC_MODEL,indices.size.toString()+" 核",Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
        .filter { it.isNotBlank() && it != "unknown" }.joinToString(" · ")) {
        if (has(Source.Cpu)) InfoRow("整机负载",h?.cpu.number(1)?.plus(" %") ?: "—",highlighted = true)
        if (has(Source.CpuTemp)) InfoRow("CPU 温度",h?.cpuC.number(1)?.plus(" ℃") ?: "—")
        if (h != null && (clock || loads)) {
            fun speed(i: Int) = if (h.online?.contains(i) == false) "离线" else h.clocks[i].number(0)?.plus(" MHz") ?: "—"
            if (loads) for (i in indices) {
                val load = h.loads[i]
                InfoRow("核心 $i",listOfNotNull(if (clock) speed(i) else null,load.number(0)?.plus(" %")).joinToString(" · ").ifEmpty { "—" })
                if (h.online?.contains(i) != false) Meter(((load ?: 0.0)/100).toFloat())
            } else for (row in indices.chunked(2)) {
                AdaptiveColumns(minCell = 125.dp) {
                    for (i in row) Column(Modifier.weight(1f)) {
                        Caption("核心 $i")
                        Txt(speed(i),Type.Label)
                    }
                }
            }
        }
    }
    if (state.running && (has(Source.Gpu) || has(Source.GpuClock) || has(Source.GpuTemp) || h?.model != null))
        Module("GPU",h?.model) {
            if (has(Source.Gpu)) {
                InfoRow("实时负载",h?.gpu.number(1)?.plus(" %") ?: "—",highlighted = true)
                Meter(((h?.gpu ?: 0.0)/100).toFloat())
            }
            if (has(Source.GpuClock)) InfoRow("当前频率",h?.gpuMHz.number(0)?.plus(" MHz") ?: "—")
            h?.gpuMax?.let { InfoRow("频率上限",it.number(0)+" MHz") }
            if (has(Source.GpuTemp)) InfoRow("GPU 温度",h?.gpuC.number(1)?.plus(" ℃") ?: "—")
        }
    if (h != null) Module("内存") {
        h.used?.let { InfoRow("使用率",it.number(1)+" %"); Meter((it/100).toFloat()) }
        h.total?.let { InfoRow("可用 / 总量",listOf(h.available.number(0) ?: "—",it.number(0)).joinToString(" / ")+" MiB") }
        if (has(Source.Pss)) InfoRow("前台应用 PSS",h.pss.number(0)?.plus(" MiB") ?: "—")
        state.peakPss?.let { InfoRow("本次峰值 PSS",it.number(0)+" MiB") }
        h.self?.let { InfoRow("MoPulse PSS",it.number(0)+" MiB") }
    }
}

@Composable
internal fun EfficiencyPanel() {
    val state by MonitorRuntime.state.pageState(numbers = true)
    val recent = state.recentEnergy?.takeIf {
        state.running && state.efficiency == null && state.power.direction == PowerDirection.Discharging &&
            android.os.SystemClock.elapsedRealtimeNanos() - it.at in 0..60_000_000_000L
    }
    val e = state.efficiency.takeIf { state.running } ?: recent?.efficiency
    Module("整机能效", if (recent == null) "电池侧放电" else "最近一次放电采样") {
        if (recent != null) Caption(recent.name + " · " +
            ((android.os.SystemClock.elapsedRealtimeNanos() - recent.at) / 1_000_000_000L) + " 秒前")
        if (e == null) Caption(if (state.power.direction == PowerDirection.Charging) "充电中" else "等待同步的帧时间与放电数据")
        else {
            InstrumentValue(e.fpsW.number(2),"FPS/W",36,true)
            InfoRow("单帧能耗",e.mj.number(2)+" mJ/帧")
            InfoRow("同步平均功耗",e.watts.number(2)+" W")
            InfoRow("有效区间",e.seconds.number(1)+" 秒")
        }
        if (state.running) (state.hours ?: recent?.hours)?.let {
            InfoRow(if (recent == null) "预计剩余续航" else "采样时预计续航",it.number(1)+" 小时")
        }
    }
    if (state.running && e != null) Panel { LivePlot(ChartMetric.Efficiency,60,false) }
}

private fun GameProfile.summary() = listOfNotNull(hz?.let { it.toDouble().number(0)+" Hz" },size?.label,
    dpi?.let { "$it DPI" },video?.title,replay?.let { "回放 "+it.title },if (autoReplay == true) "自动回放" else null,
    if (record == true) "自动记录" else null, if (hud == true) "监视窗" else null,
    target?.let { "$it FPS" }).joinToString(" · ").ifEmpty { if (this == GameProfile()) "跟随全局" else "自定义自动操作" }

@Composable
internal fun ProfilesPage(verified: Boolean, size: Boolean, rate: Boolean) {
    val context = LocalContext.current
    val profiles by GameProfiles.all.pageState()
    val active by GameProfiles.active.pageState()
    val status by GameDisplay.status.pageState()
    val apps by produceState<List<SmartApp>>(emptyList()) {
        GameProfiles.load(context)
        value = withContext(Dispatchers.IO) { context.launchableApps() }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var count by rememberSaveable(query,adding) { mutableIntStateOf(20) }
    ReportField(query,"搜索游戏或包名",search = true) { query = it }
    ReportTabs(listOf("已配置 "+profiles.size,"添加游戏"),if (adding) 1 else 0) { adding = it == 1 }
    status?.let { Caption(it) }
    if (context.needsUsageAccess()) Action("允许识别前台游戏",Modifier.fillMaxWidth()) {
        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }
    val rows = remember(query,profiles,apps,adding) {
        val list = if (adding) apps.filterNot { it.pkg in profiles }.sortedByDescending { it.game }
            else profiles.keys.map { pkg -> apps.find { it.pkg == pkg } ?: SmartApp(pkg,pkg,false) }
        list.filter { it.pkg.contains(query.trim(),true) || it.label.contains(query.trim(),true) }
    }
    DisplayCard {
        if (rows.isEmpty()) Caption(if (adding || query.isNotBlank()) "没有匹配的应用" else "选择「添加游戏」创建独立配置",Modifier.padding(Rhythm.inset))
        rows.take(count).forEachIndexed { i, app ->
            val detail = profiles[app.pkg]?.summary() ?: app.pkg
            if (i > 0) DisplayDivider(Modifier.padding(start = 58.dp))
            Row(Modifier.fillMaxWidth().clickable { editing = app.pkg }
                .padding(horizontal = Rhythm.inset, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RecordedAppIcon(app.pkg, 32.dp)
                Column(Modifier.weight(1f)) {
                    Txt(app.label, Type.Label, maxLines = 2)
                    Txt(if (active == app.pkg) "当前游戏 · $detail" else detail,
                        Type.Detail, color = palette.muted, maxLines = if (adding) 1 else 2)
                }
                Icon(Glyph.Arrow, Modifier.size(16.dp), palette.muted)
            }
        }
        if (rows.size > count) ReportTextButton("显示更多",Modifier.fillMaxWidth()) { count += 20 }
    }
    editing?.let { pkg ->
        ProfileEditor(apps.find { it.pkg == pkg }?.label ?: pkg,pkg,profiles[pkg],verified,size,rate,
            { editing = null }) {
            GameProfiles.save(context,pkg,it)
            query = ""
            editing = null
            adding = false
        }
    }
}

@Composable
private fun ProfileEditor(title: String, pkg: String, saved: GameProfile?, verified: Boolean,
                          size: Boolean, rate: Boolean, close: () -> Unit, save: (GameProfile?) -> Unit) {
    val context = LocalContext.current
    var encoded by rememberSaveable(pkg) { mutableStateOf((saved ?: GameProfile()).encode()) }
    val p = GameProfile.decode(encoded) ?: GameProfile()
    var dpi by rememberSaveable(pkg) { mutableStateOf(p.dpi?.toString().orEmpty()) }
    var fps by rememberSaveable(pkg) { mutableStateOf(p.target?.toString().orEmpty()) }
    val valid = (dpi.isEmpty() || dpi.toIntOrNull()?.validDensity() == true) &&
        (fps.isEmpty() || (fps.toIntOrNull() ?: 0) in 15..480)
    val rates = remember { eligibleRates(readDefaultPanel(context)) }
    ReportDialog(title,close,compact = true) {
        if (verified && (size || rate && rates.size > 1)) Module("显示设置") {
            if (rate && rates.size > 1) GameChoice("刷新率",rates,p.hz,{ it.toDouble().number(1)+" Hz" }) { encoded = p.copy(hz = it).encode() }
            if (size) {
                GameChoice("分辨率",SizePreset.entries.drop(1),p.size,{ it.label }) { encoded = p.copy(size = it).encode() }
                ReportField(dpi,"DPI · 留空跟随全局") { dpi = it.filter(Char::isDigit).take(4) }
                Caption("分辨率和 DPI 分别在 15 秒内确认，超时自动回退")
            }
        }
        Module("录制设置") {
            GameChoice("普通录屏",Quality.entries,p.video,{ it.title }) { encoded = p.copy(video = it).encode() }
            GameChoice("高能回放",Quality.entries,p.replay,{ it.title }) { encoded = p.copy(replay = it).encode() }
            if (verified) ReportField(fps,"游戏目标 FPS · 留空不评分") { fps = it.filter(Char::isDigit).take(3) }
        }
        Module("自动操作") {
            val toggle = { b: Boolean -> if (b) "开启" else "关闭" }
            GameChoice("高能回放",listOf(true,false),p.autoReplay,toggle) { encoded = p.copy(autoReplay = it).encode() }
            if (verified) {
                GameChoice("性能记录",listOf(true,false),p.record,toggle) { encoded = p.copy(record = it).encode() }
                GameChoice("悬浮监视窗",listOf(true,false),p.hud,toggle) { encoded = p.copy(hud = it).encode() }
            }
        }
        if (!valid) Caption("DPI 范围 72–1000，目标帧率 15–480")
        Action("保存配置",Modifier.fillMaxWidth(),prominent = true,enabled = valid) {
            save(p.copy(dpi = dpi.toIntOrNull(),target = fps.toIntOrNull()))
        }
        if (saved != null) ReportRowAction("移除配置",Glyph.Trash,dangerous = true) { save(null) }
    }
}

@Composable
private fun <T> GameChoice(label: String, choices: List<T>, selected: T?, text: (T) -> String, set: (T?) -> Unit) {
    Caption(label)
    val labels = listOf("跟随全局") + choices.map(text)
    val selection = choices.indexOf(selected) + 1
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        if (labels.size <= 3 && maxWidth >= 255.dp * scale) {
            ReportTabs(labels, selection) { set(choices.getOrNull(it - 1)) }
        } else {
            val cols = if (maxWidth >= 302.dp * scale && labels.size % 3 == 0) 3 else 2
            AdaptiveColumns(columns = cols, minCell = 94.dp) {
                labels.forEachIndexed { index, title ->
                    ReportTextButton(title, Modifier.weight(1f), emphasized = index == selection) {
                        set(choices.getOrNull(index - 1))
                    }
                }
            }
        }
    }
}
