package com.moqiu.monex.pulse.ui

import android.app.StatusBarManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon as SystemIcon
import androidx.core.content.ContextCompat
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    onGlassPage: () -> Unit,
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
            if (preferences.mode != WorkMode.Normal) Caption(permission.description(preferences.mode))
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
            onClick = onGlassPage,
        )
    }
    SettingsGroup("监测与快捷操作") {
        PreferenceRow(Glyph.Layers, "悬浮监视窗", separator = false, onClick = onOverlay)
        PreferenceRow(Glyph.Switch, "系统快捷磁贴", onClick = { tiles = true })
    }
    DisplayCard {
        PreferenceRow(Glyph.Info, "关于MoPulse", separator = false, onClick = onAbout)
    }
    if (tiles) DisplayModal("系统快捷磁贴", sheet = true, onDismiss = { tiles = false; tileResult = null }) { _ ->
        StatusLine(Glyph.Switch, "添加至控制中心")
        Action("添加性能记录", Modifier.fillMaxWidth()) {
            add(RecordTileService::class.java, recordTileLabel, R.drawable.ic_tile_record)
        }
        Action("添加悬浮监视窗", Modifier.fillMaxWidth()) {
            add(OverlayTileService::class.java, overlayTileLabel, R.drawable.ic_tile_windows)
        }
        Action("添加录屏", Modifier.fillMaxWidth()) {
            add(com.moqiu.monex.pulse.tiles.ScreenTileService::class.java, "录屏", R.drawable.ic_tile_screen)
        }
        Action("添加高能回放", Modifier.fillMaxWidth()) {
            add(com.moqiu.monex.pulse.tiles.ReplayTileService::class.java, "高能回放", R.drawable.ic_tile_replay)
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
internal fun PreferenceRow(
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
    androidx.compose.animation.AnimatedContent(mode, label = "工作模式") { current ->
        when (current) {
            WorkMode.Adb -> AdbPanel()
            WorkMode.Normal -> Panel { StatusLine(Glyph.Device, current.label, "仅查看设备信息") }
            WorkMode.Root -> Panel {
                StatusLine(Glyph.Shield, current.label, state.rootMessage)
                if (!state.rootVerified) {
                    Action(if (state.checking) "正在验证" else "授权 Root", Modifier.fillMaxWidth(),
                        prominent = true, enabled = !state.checking) { manager.authorize(WorkMode.Root) }
                }
            }
        }
    }
    SectionTitle("工作模式")
    DisplayCard {
        WorkMode.entries.forEachIndexed { index, option ->
            val chosen = option == mode
            val tint by animateColorAsState(if (chosen) palette.accent else palette.muted, motion(), label = "模式图标")
            val glyph = when (option) {
                WorkMode.Root -> Glyph.Shield
                WorkMode.Adb -> Glyph.Code
                WorkMode.Normal -> Glyph.Device
            }
            GlasmioListRow(
                modifier = Modifier.semantics { this.selected = chosen },
                leading = { Icon(glyph, Modifier.padding(end = 4.dp).size(21.dp), tint) },
                titleContent = { Txt(option.label, Type.Body, color = if (chosen) tint else palette.ink) },
                trailing = {
                    AnimatedVisibility(chosen) { Icon(Glyph.Check, Modifier.size(19.dp), palette.accent) }
                },
                showTopSeparator = index > 0,
                onClick = { if (!chosen) onMode(option) },
            )
        }
    }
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
    val projects by produceState<List<com.moqiu.monex.pulse.legal.OpenSourceProject>>(emptyList(), context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OpenSource.projects(context) }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BrandMark(56.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Txt("MoPulse", Type.Title)
                Caption("${BuildConfig.VERSION_NAME} · MoQiu")
            }
        }
    }
    SectionTitle("开源致谢")
    Caption("感谢每一位开源项目的开发者与贡献者，正是你们的分享让 MoPulse 得以诞生。")
    var opened by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val groups = remember(projects) { projects.chunked(6) }
    groups.forEach { group ->
        DisplayCard {
            group.forEachIndexed { index, project ->
                if (index > 0) DisplayDivider(Modifier.padding(start = 48.dp, end = Rhythm.inset))
                val expanded = project.name == opened
                DisplayGroupRow(project.name, Glyph.Code, expanded = expanded, highlight = expanded) {
                    opened = if (expanded) null else project.name
                }
                if (expanded) Column(Modifier.padding(horizontal = Rhythm.inset).padding(bottom = Rhythm.inset),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    var failed by remember(project.name) { mutableStateOf(false) }
                    Caption(if (project.copyright == "© " + project.authors) project.copyright else project.authors)
                    Txt(project.usage, Type.Body)
                    InfoRow("版本", project.version)
                    InfoRow("许可证", project.license)
                    if (project.copyright != "© " + project.authors) Caption(project.copyright)
                    PreferenceRow(Glyph.External, "GitHub", separator = false) {
                        failed = !openProject(context, project.url)
                    }
                    if (failed) Caption("无法打开链接 · ${project.url}")
                    AdaptiveColumns {
                        project.licenseFiles.forEach { file ->
                            Action(if (file.contains("NOTICE", true)) "版权声明" else "许可证全文",
                                Modifier.weight(1f)) { onLicense(file) }
                        }
                    }
                    if (project.coordinates.size > 1) {
                        var modules by remember(project.name) { mutableStateOf(false) }
                        DisplayGroupRow("组件版本", Glyph.Layers, expanded = modules) { modules = !modules }
                        if (modules) SelectionContainer { Caption(project.coordinates.joinToString("\n")) }
                    }
                }
            }
        }
    }
    Action("完整版权与修改声明", Modifier.fillMaxWidth()) { onLicense("NOTICE.txt") }
}

private fun openProject(context: Context, url: String): Boolean = runCatching {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}.isSuccess

@Composable
internal fun LicensePage(file: String) {
    val context = LocalContext.current
    val license by produceState("", file, context) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { OpenSource.read(context, file) }
    }
    StatusLine(Glyph.Code, file)
    SelectionContainer { Txt(license, Type.Detail, Modifier.padding(horizontal = 4.dp)) }
}

@Composable
internal fun BrandMark(size: androidx.compose.ui.unit.Dp = 44.dp) {
    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.ic_launcher), null, Modifier.size(size))
}

// 液态玻璃透明度（扩散）调节页：直接套用 Glasmio 官方 Demo 的做法——
// GlasmioBackdropHost 采样彩色预览背景，玻璃胶囊叠在上面；滑杆用官方 GlasmioSlider
//（连续模式，不带磁吸档位，所以左/中/右都不会卡住）。
@Composable
internal fun GlassPage(
    value: Float, enabled: Boolean, onChange: (Float) -> Unit, onFinished: () -> Unit,
    reduceGlassOnScroll: Boolean, onToggleScroll: () -> Unit,
) {
    var local by remember { mutableFloatStateOf(value) }
    LaunchedEffect(value) { if (kotlin.math.abs(value - local) > 0.001f) local = value }
    val percent = (local * 100).toInt()

    // 预览卡：和 Demo 一样，玻璃搜索胶囊浮在彩色背景上，拖动时实时看清透/雾面
    Box(Modifier.fillMaxWidth().height(300.dp).clip(LargeShape)) {
        io.github.neoruaa.glasmio.glass.GlasmioBackdropHost(
            modifier = Modifier.fillMaxSize(),
            sampledContent = {
                Box(
                    Modifier.fillMaxSize().background(
                        androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(Color(0xFF3FA9F5), Color(0xFF7B5CFF), Color(0xFFFF7A59), Color(0xFF2EC4B6)),
                        ),
                    ),
                ) {
                    Column(
                        Modifier.fillMaxSize().padding(22.dp),
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Txt("Welcome to", Type.Display, color = Color.White)
                        Txt("MoPulse", Type.Display, color = Color.White)
                        Spacer(Modifier.height(64.dp))
                    }
                }
            },
        ) {
            Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.BottomCenter) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    io.github.neoruaa.glasmio.glass.GlassSurface(Modifier.size(54.dp), shape = Pill) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Glyph.Layers, Modifier.size(22.dp), Color.White)
                        }
                    }
                    io.github.neoruaa.glasmio.glass.GlassSurface(Modifier.weight(1f).height(54.dp), shape = Pill) {
                        Row(
                            Modifier.fillMaxSize().padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Glyph.Drop, Modifier.size(18.dp), Color.White)
                            Spacer(Modifier.width(10.dp))
                            Txt("液态玻璃预览", Type.Body, color = Color.White)
                            Spacer(Modifier.weight(1f))
                            Txt("$percent%", Type.Label, color = Color.White)
                        }
                    }
                }
            }
        }
    }

    // 滑杆胶囊：官方 GlasmioSlider，两端清透/雾面图标，和 Demo 同款布局
    io.github.neoruaa.glasmio.glass.GlassSurface(Modifier.fillMaxWidth(), shape = Pill) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Glyph.Drop, Modifier.size(20.dp), palette.muted)
            io.github.neoruaa.glasmio.ui.GlasmioSlider(
                value = local,
                onValueChange = { local = it; onChange(it) },
                onValueChangeFinished = onFinished,
                valueRange = 0f..1f,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
            Icon(Glyph.Layers, Modifier.size(20.dp), palette.muted)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Caption("清透")
        Caption(if (enabled) "$percent%" else "已关闭")
        Caption("雾面")
    }
    Action("恢复默认 50%", Modifier.fillMaxWidth()) {
        local = 0.5f; onChange(0.5f); onFinished()
    }
    io.github.neoruaa.glasmio.glass.GlassSurface(Modifier.fillMaxWidth(), shape = Pill) {
        Box(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
            DisplayToggleRow("动态降级", reduceGlassOnScroll, enabled, onToggleScroll)
        }
    }
}
