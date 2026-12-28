package com.moqiu.monex.pulse.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.recording.*
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GameAutomation(select: () -> Unit) {
    val context = LocalContext.current
    remember { ReplaySettings.read(context) }
    val config by ReplaySettings.state.pageState()
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (context.needsUsageAccess()) {
            runCatching { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
                .onFailure { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
    }
    DisplayCard {
        SmartSwitch("指定游戏自动开启", Glyph.Bolt, config.enabled) {
            ReplaySettings.change(context, config.copy(enabled = !config.enabled))
            if (!config.enabled) notification.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        AnimatedVisibility(config.enabled) {
            PreferenceRow(Glyph.Layers, "选择游戏", "已选 ${config.games.size} 个", onClick = select)
        }
    }
    if (config.enabled && context.needsUsageAccess()) {
        ReportTextButton("允许使用情况访问") { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
    }
}

@Composable
internal fun GameSelection() {
    val context = LocalContext.current
    val config by ReplaySettings.state.pageState()
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var count by rememberSaveable(query) { mutableIntStateOf(24) }
    val apps by produceState<List<SmartApp>?>(null, context) {
        value = withContext(Dispatchers.IO) { context.launchableApps() }
    }
    ReportField(query, "搜索游戏或包名", search = true) { query = it }
    val loaded = apps ?: return Caption("正在读取应用…")
    val matches = remember(loaded, query, config.games) {
        val missing = (config.games - loaded.map { it.pkg }.toSet()).map { SmartApp(it, it, false) }
        (loaded + missing).filter { it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }
    }
    @Composable fun group(rows: List<SmartApp>) {
        if (rows.isEmpty()) return Caption("暂无应用", Modifier.padding(horizontal = 4.dp))
        DisplayCard {
            rows.forEachIndexed { index, app ->
                key(app.pkg) {
                    val checked = app.pkg in config.games
                    GlasmioListRow(
                        titleContent = { Txt(app.label, maxLines = 1) },
                        leading = { RecordedAppIcon(app.pkg, 34.dp) },
                        trailing = { Icon(if (checked) Glyph.Check else Glyph.Record,
                            Modifier.size(19.dp), if (checked) palette.accent else palette.stroke) },
                        modifier = Modifier.semantics { selected = checked },
                        showTopSeparator = index != 0,
                        onClick = {
                            val games = if (checked) config.games - app.pkg else config.games + app.pkg
                            ReplaySettings.change(context, config.copy(games = games))
                        },
                    )
                }
            }
        }
    }
    val others = matches.filterNot { it.pkg in config.games }
    SectionTitle("已选择", "${config.games.size}")
    group(matches.filter { it.pkg in config.games })
    Txt("其他游戏", Type.Section)
    group(others.filter { it.game })
    val rest = others.filterNot { it.game }
    val open = expanded || query.isNotBlank()
    DisplayCard {
        PreferenceRow(Glyph.Layers, "全部应用", if (open) "收起" else "${rest.size} 个", separator = false) {
            if (query.isNotBlank()) query = ""
            expanded = !open
        }
    }
    if (open) {
        group(rest.take(count))
        if (rest.size > count) ReportTextButton("显示更多", Modifier.fillMaxWidth()) { count += 24 }
    }
}
