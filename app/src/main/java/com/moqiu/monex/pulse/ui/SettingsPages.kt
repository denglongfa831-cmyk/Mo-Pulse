package com.moqiu.monex.pulse.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon as SystemIcon
import androidx.core.content.ContextCompat
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.BuildConfig
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.tiles.OverlayTileService
import com.moqiu.monex.pulse.tiles.RecordTileService
import io.github.neoruaa.glasmio.preference.GlasmioPreferenceEntry
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import com.moqiu.monex.pulse.legal.OpenSource
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.PermissionState
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.Preferences

@Composable
internal fun SettingsPage(
    preferences: Preferences,
    canRenderOptics: Boolean,
    permission: PermissionState,
    onPermission: () -> Unit,
    onAppearance: () -> Unit,
    onAbout: () -> Unit,
    onGlass: () -> Unit,
    onReset: () -> Unit,
    onSafety: () -> Unit,
    onOverlay: () -> Unit,
) {
    val context = LocalContext.current
    val recordTileLabel = stringResource(R.string.tile_record)
    val overlayTileLabel = stringResource(R.string.tile_windows)
    var tiles by remember { mutableStateOf(false) }
    var tileResult by remember { mutableStateOf<String?>(null) }

    fun add(tile: Class<*>, label: String, glyph: Int) {
        val manager = context.getSystemService(StatusBarManager::class.java)
        runCatching {
            manager.requestAddTileService(
                ComponentName(context, tile), label,
                SystemIcon.createWithResource(context, glyph), ContextCompat.getMainExecutor(context),
            ) { result ->
                tileResult = when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "磁贴已添加"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "已取消添加"
                    else -> "请在系统控制中心编辑磁贴"
                }
            }
        }.onFailure { tileResult = "请在系统控制中心编辑磁贴" }
    }

    DisplayCard(onClick = onPermission) {
        Column(Modifier.padding(Rhythm.inset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            InstrumentHeader(Glyph.Shield, "权限管理")
            Txt(if (preferences.mode == WorkMode.Normal) "普通模式 · 只读" else preferences.mode.label, Type.Title)
            Caption(if (preferences.mode == WorkMode.Normal) "仅查看基础设备信息" else permission.description(preferences.mode))
        }
    }
    SettingsGroup("个性化") {
        PreferenceRow(Glyph.Theme, "主题与外观", preferences.theme.label, separator = false, onClick = onAppearance)
        GlasmioPreferenceEntry(
            title = { Txt("液态玻璃效果") }, icon = { Icon(Glyph.Drop, Modifier.size(Rhythm.icon), palette.link) },
            description = when {
                !canRenderOptics -> "兼容材质 · 设备未提供 AGSL 硬件渲染"
                preferences.glass -> null
                else -> "已降低透明度"
            },
            trailingContent = if (canRenderOptics) ({
                GlassToggle(preferences.glass, "液态玻璃效果", onChange = onGlass)
            }) else null,
        )
    }
    SettingsGroup("监测与快捷操作") {
        PreferenceRow(Glyph.Layers, "悬浮监视窗设置", separator = false, onClick = onOverlay)
        PreferenceRow(Glyph.Switch, "系统快捷磁贴", onClick = { tiles = true })
    }
    SettingsGroup("安全与关于") {
        PreferenceRow(Glyph.Lock, "显示安全保护", "15 秒", separator = false, onClick = onSafety)
        PreferenceRow(Glyph.Back, "恢复默认设置", onClick = onReset)
        PreferenceRow(Glyph.Info, "关于 MoPulse", onClick = onAbout)
    }
    if (tiles) DisplayModal("系统快捷磁贴", sheet = true, onDismiss = { tiles = false; tileResult = null }) { _ ->
        StatusLine(Glyph.Switch, "添加至控制中心", "磁贴会同步记录和窗口状态。")
        Action("添加性能记录", Modifier.fillMaxWidth()) {
            add(RecordTileService::class.java, recordTileLabel, R.drawable.ic_tile_record)
        }
        Action("添加悬浮监视窗", Modifier.fillMaxWidth()) {
            add(OverlayTileService::class.java, overlayTileLabel, R.drawable.ic_tile_windows)
        }
        tileResult?.let { Caption(it) }
    }
}

@Composable
private fun SettingsGroup(title: String, rows: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        GlasmioGroupedList(modifier = Modifier.surfaceMaterial(), framed = false) { rows() }
    }
}

@Composable
private fun PreferenceRow(
    glyph: Glyph, title: String, detail: String? = null, separator: Boolean = true, onClick: (() -> Unit)? = null,
) {
    GlasmioPreferenceEntry(
        title = { Txt(title, color = if (onClick != null) palette.ink else palette.muted) },
        icon = { Icon(glyph, Modifier.size(Rhythm.icon), if (onClick != null) palette.link else palette.muted) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                detail?.let { Caption(it) }
                if (onClick != null) Icon(Glyph.Arrow, Modifier.size(16.dp), palette.muted)
            }
        },
        onClick = onClick, isEnabled = onClick != null, showTopSeparator = separator,
    )
}

@Composable
internal fun PermissionPage(mode: WorkMode, state: PermissionState, onMode: (WorkMode) -> Unit, manager: PermissionManager) {
    if (mode == WorkMode.Adb) AdbPanel() else Panel {
        StatusLine(Glyph.Shield, if (mode == WorkMode.Normal) "普通模式 · 只读" else mode.label, state.description(mode))
        Divider()
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Root 授权状态", modifier = Modifier.weight(1f))
            val status = when {
                state.checking -> "验证中"
                state.rootVerified -> "已授权"
                else -> "未授权"
            }
            Caption(status, Modifier.padding(end = 9.dp))
            val background = if (state.checking) palette.muted else if (state.rootVerified) palette.accent else dangerColor()
            Box(Modifier.size(24.dp).clip(CircleShape).background(background)
                .semantics { contentDescription = status }, contentAlignment = Alignment.Center) {
                Icon(when {
                    state.checking -> Glyph.More
                    state.rootVerified -> Glyph.Check
                    else -> Glyph.Close
                }, Modifier.size(15.dp), palette.background)
            }
        }
        if (!state.rootVerified) {
            Action(if (state.checking) "正在验证" else "授权 Root", Modifier.fillMaxWidth(), prominent = true, enabled = !state.checking) {
                if (mode != WorkMode.Root) onMode(WorkMode.Root)
                manager.authorize(WorkMode.Root)
            }
        }
    }
    SectionTitle("切换工作模式")
    ModeOptions(mode, onMode)
}

@Composable
internal fun ModeOptions(selected: WorkMode, onSelect: (WorkMode) -> Unit) {
    DisplayCard {
        WorkMode.entries.forEachIndexed { index, mode ->
            val chosen = selected == mode
            GlasmioPreferenceEntry(
                title = { Txt(mode.label) }, description = mode.description,
                modifier = Modifier.semantics { this.selected = chosen },
                icon = { Icon(if (mode == WorkMode.Normal) Glyph.Home else Glyph.Shield, Modifier.size(20.dp),
                    if (chosen) palette.accent else palette.muted) },
                trailingContent = { if (chosen) Icon(Glyph.Check, Modifier.size(18.dp), palette.accent) },
                onClick = { onSelect(mode) }, showTopSeparator = index > 0,
            )
        }
    }
}

@Composable
internal fun AboutPage(onLicense: (String) -> Unit) {
    val context = LocalContext.current
    val projects = remember(context) { OpenSource.projects(context) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BrandMark()
            Column(Modifier.weight(1f)) {
                Txt("MoPulse", Type.Title)
                Caption("MoQiu · ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            }
        }
    }
    SectionTitle("开源项目与贡献者", "${projects.size} 项")
    var opened by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    projects.forEach { project ->
        var failed by remember(project.name) { mutableStateOf(false) }
        val expanded = project.name == opened
        DisplayCard {
            DisplayGroupRow(project.name, Glyph.Code, expanded = expanded) {
                opened = if (expanded) null else project.name
            }
            if (expanded) Column(Modifier.padding(Rhythm.inset), verticalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
                Caption(project.authors)
                Caption(project.url)
                InfoRow("版本", project.version)
                InfoRow("许可证", project.license)
                Caption(project.usage)
                Caption("原始版权声明随许可证和 NOTICE 一同提供。")
                Action("打开项目源代码", Modifier.fillMaxWidth()) { failed = !openProject(context, project.url) }
                project.licenseFiles.forEach { file ->
                    Action(if (file.contains("NOTICE", true)) "查看版权声明与 NOTICE" else "查看完整许可证", Modifier.fillMaxWidth()) {
                        onLicense(file)
                    }
                }
                if (project.coordinates.size > 1) Caption(project.coordinates.joinToString("\n"))
                if (failed) Caption("设备没有可打开此链接的浏览器。")
            }
        }
    }
    Panel {
        Txt("致谢", Type.Section)
        Caption("感谢所有开源项目的开发者与贡献者。MoPulse 的开发离不开开源社区的技术支持与无私贡献，谨向每一位贡献者致以诚挚的谢意。")
    }
}

private fun openProject(context: Context, url: String): Boolean = runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}.isSuccess

@Composable
internal fun LicensePage(file: String) {
    val context = LocalContext.current
    val license = remember(file, context) { OpenSource.read(context, file) }
    StatusLine(Glyph.Code, file, "长按可选择和复制原文")
    SelectionContainer { Txt(license, Type.Detail, Modifier.padding(horizontal = 4.dp)) }
}

@Composable
internal fun BrandMark() {
    Box(
        Modifier.size(44.dp).clip(ControlShape).background(palette.hero),
        contentAlignment = Alignment.Center,
    ) { Icon(Glyph.Pulse, Modifier.size(27.dp), palette.blueTint) }
}
