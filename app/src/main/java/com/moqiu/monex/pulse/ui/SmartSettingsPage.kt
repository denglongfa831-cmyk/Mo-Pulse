package com.moqiu.monex.pulse.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.recording.isReplayGame
import io.github.neoruaa.glasmio.preference.GlasmioPreferenceEntry
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator

@Composable
internal fun SmartSwitch(title: String, glyph: Glyph, checked: Boolean, toggle: () -> Unit) {
    GlasmioPreferenceEntry(
        title = { Txt(title) },
        icon = { Icon(glyph, Modifier.size(Rhythm.icon), palette.link) },
        trailingContent = { GlassToggle(checked, title, onChange = toggle) },
        showTopSeparator = false, onClick = toggle,
    )
}

private fun durationText(seconds: Long?) = when {
    seconds == null -> "不限时"
    seconds < 60 -> "$seconds 秒"
    seconds % 60 == 0L -> "${seconds / 60} 分钟"
    else -> elapsedLabel(seconds)
}

@Composable
internal fun SmartSettingsPage(select: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SmartPreferences.get(context) }
    val settings by prefs.state.collectAsState()
    val service = monitorStatus()
    var editingStart by rememberSaveable { mutableStateOf(false) }
    var editingLimit by rememberSaveable { mutableStateOf<Boolean?>(null) }
    GlasmioGroupedList(modifier = Modifier.surfaceMaterial(), framed = false) {
        SmartSwitch("智能记录", Glyph.Bolt, settings.enabled) {
            val enable = !settings.enabled
            prefs.update { it.copy(enabled = enable) }
            if (enable) {
                if (settings.packages.isEmpty()) select()
                else MonitorRuntime.requestStart(context, smartOnly = true)
            }
        }
        PreferenceRow(Glyph.Layers, "指定应用", "已选 ${settings.packages.size} 个", onClick = select)
        PreferenceRow(Glyph.Bolt, "开始延迟", startDelayText(settings.startDelaySeconds)) { editingStart = true }
    }
    GlasmioGroupedList(modifier = Modifier.surfaceMaterial(), framed = false) {
        SmartSwitch("退出后自动保存", Glyph.Export, settings.saveOnExit) {
            prefs.update { it.copy(saveOnExit = !it.saveOnExit) }
        }
        PreferenceRow(Glyph.Reset, "保存延迟", durationText(settings.delaySeconds),
            onClick = if (settings.saveOnExit) ({ editingLimit = false }) else null)
        PreferenceRow(Glyph.Record, "最长记录时长", durationText(settings.limitSeconds)) { editingLimit = true }
    }
    if (settings.watching && !service.running && !service.initializing) {
        Caption(service.message ?: "监测服务已停止")
        Action("启动监测", prominent = true) { MonitorRuntime.requestStart(context, smartOnly = true) }
    }
    if (editingStart) {
        StartDelayPicker(settings, null, { editingStart = false }) { seconds ->
            prefs.update { it.copy(startDelaySeconds = requireNotNull(seconds)) }
            editingStart = false
        }
    }
    editingLimit?.let { limit ->
        val title = if (limit) "最长记录时长" else "保存延迟"
        val initial = if (limit) settings.limitSeconds else settings.delaySeconds
        SmartDuration(title, limit, initial, { editingLimit = null }) { value ->
            prefs.update { if (limit) it.copy(limitSeconds = value) else it.copy(delaySeconds = requireNotNull(value)) }
            editingLimit = null
        }
    }
}

@Composable
private fun StartDelayPicker(settings: SmartSettings, pkg: String?, dismiss: () -> Unit, save: (Long?) -> Unit) {
    val global = settings.startDelaySeconds
    val initial = if (pkg == null) global else settings.appStartDelays[pkg]
    val presets = listOf(0L, 15L, 30L, 60L, 180L, 300L)
    var custom by rememberSaveable { mutableStateOf(false) }
    if (custom) {
        SmartDuration("开始延迟", false, initial ?: global, dismiss, save)
        return
    }
    DisplayModal("开始延迟", sheet = true, onDismiss = dismiss) {
        Column {
            if (pkg != null) DelayOption("跟随全局 · ${startDelayText(global)}", initial == null, false) { save(null) }
            presets.forEachIndexed { index, seconds ->
                DelayOption(startDelayText(seconds), initial == seconds, pkg != null || index > 0) { save(seconds) }
            }
            DelayOption("自定义时间", initial != null && initial !in presets, true) { custom = true }
        }
    }
}

private fun startDelayText(seconds: Long) = if (seconds == 0L) "立即记录" else durationText(seconds)

@Composable
private fun DelayOption(label: String, checked: Boolean, separator: Boolean, choose: () -> Unit) {
    GlasmioListRow(
        titleContent = { Txt(label) },
        trailing = { if (checked) Icon(Glyph.Check, Modifier.size(19.dp), palette.accent) },
        modifier = Modifier.semantics { selected = checked },
        showTopSeparator = separator,
        onClick = choose,
    )
}

@Composable
private fun SmartDuration(title: String, limit: Boolean, initial: Long?, dismiss: () -> Unit, save: (Long?) -> Unit) {
    var minutes by rememberSaveable { mutableStateOf(initial?.div(60)?.toString().orEmpty()) }
    var seconds by rememberSaveable { mutableStateOf(initial?.rem(60)?.toString().orEmpty()) }
    val duration = quickDuration(minutes, seconds)
        ?: 0L.takeIf { !limit && (minutes + seconds).toLongOrNull() == 0L }
    DisplayModal(title, sheet = true, onDismiss = dismiss) { close ->
        AdaptiveColumns {
            NumberInput("分钟", "分", minutes, { minutes = it.take(4) }, Modifier.weight(1f))
            NumberInput("秒钟", "秒", seconds, { seconds = it.take(2) }, Modifier.weight(1f))
        }
        if ((seconds.toIntOrNull() ?: 0) >= 60) Caption("秒数应在 0 到 59 之间")
        AdaptiveColumns {
            ReportTextButton(if (limit) "不限时" else "取消", Modifier.weight(1f)) {
                if (limit) save(null) else close()
            }
            ReportTextButton("确定", Modifier.weight(1f), enabled = duration != null, emphasized = true) {
                save(duration)
            }
        }
    }
}

internal data class SmartApp(val pkg: String, val label: String, val system: Boolean, val game: Boolean = false)

internal fun Context.launchableApps(): List<SmartApp> {
    val home = homePackage()
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val collator = Collator.getInstance()
    return packageManager.queryIntentActivities(intent, 0).distinctBy { it.activityInfo.packageName }
        .mapNotNull {
            val info = it.activityInfo.applicationInfo
            val pkg = info.packageName
            if (!ForegroundApp(pkg, it.activityInfo.name, null).recordable(packageName, home)) return@mapNotNull null
            SmartApp(pkg, info.loadLabel(packageManager).toString(), info.flags and ApplicationInfo.FLAG_SYSTEM != 0, info.isReplayGame())
        }.sortedWith { a, b -> collator.compare(a.label, b.label) }
}

@Composable
internal fun SmartAppsPage() {
    val context = LocalContext.current
    val prefs = remember { SmartPreferences.get(context) }
    val settings by prefs.state.collectAsState()
    val selectedApps = settings.packages
    var editingApp by rememberSaveable { mutableStateOf<String?>(null) }
    editingApp?.takeIf { it in selectedApps }?.let { pkg ->
        StartDelayPicker(settings, pkg, { editingApp = null }) { seconds ->
            prefs.update {
                val delays = if (seconds == null) it.appStartDelays - pkg else it.appStartDelays + (pkg to seconds)
                it.copy(appStartDelays = delays)
            }
            editingApp = null
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf(false) }
    var onlySelected by rememberSaveable { mutableStateOf(false) }
    val apps by produceState<List<SmartApp>?>(null, context) {
        value = withContext(Dispatchers.IO) { context.launchableApps() }
    }
    ReportField(query, "搜索应用或包名", search = true) { query = it }
    ReportTabs(listOf("全部应用", "已选 ${selectedApps.size}"), if (onlySelected) 1 else 0) { onlySelected = it == 1 }
    val loaded = apps
    if (loaded == null) {
        Caption("正在读取应用…")
        return
    }
    val selectionFilter = if (onlySelected) selectedApps else emptySet()
    val visible = remember(loaded, selectionFilter, query, system, onlySelected) {
        val term = query.trim()
        val missing = if (onlySelected) (selectionFilter - loaded.map { it.pkg }.toSet()).map { SmartApp(it, it, false) }
            else emptyList()
        (loaded + missing).filter {
            (if (onlySelected) it.pkg in selectionFilter else system || !it.system) &&
                (it.label.contains(term, true) || it.pkg.contains(term, true))
        }
    }
    var count by rememberSaveable(query, system, onlySelected) { mutableIntStateOf(24) }
    DisplayCard {
        if (!onlySelected) SmartSwitch("显示系统应用", Glyph.Settings, system) { system = !system }
        if (visible.isEmpty()) Caption(if (onlySelected && selectedApps.isEmpty()) "尚未选择应用" else "没有匹配的应用",
            Modifier.padding(Rhythm.inset))
        visible.take(count).forEachIndexed { index, app ->
            key(app.pkg) {
                val checked = app.pkg in selectedApps
                GlasmioListRow(
                    titleContent = { Txt(app.label, maxLines = 1) },
                    leading = { RecordedAppIcon(app.pkg, 32.dp) },
                    trailing = {
                        if (checked) Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val delay = settings.appStartDelays[app.pkg]?.let(::startDelayText) ?: "跟随全局"
                            ReportTextButton(delay) { editingApp = app.pkg }
                            Icon(Glyph.Check, Modifier.size(19.dp), palette.accent)
                        }
                    },
                    modifier = Modifier.semantics { selected = checked },
                    showTopSeparator = !onlySelected || index > 0,
                    onClick = {
                        prefs.update {
                            it.copy(packages = if (checked) it.packages - app.pkg else it.packages + app.pkg)
                        }
                        val service = MonitorRuntime.state.value
                        if (!checked && settings.enabled && (selectedApps.isEmpty() || !service.running && !service.initializing)) {
                            MonitorRuntime.requestStart(context, smartOnly = true)
                        }
                    },
                )
            }
        }
    }
    if (visible.size > count) ReportTextButton("显示更多", Modifier.fillMaxWidth()) { count += 24 }
}
