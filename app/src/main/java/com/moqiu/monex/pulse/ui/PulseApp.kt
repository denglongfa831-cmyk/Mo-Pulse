package com.moqiu.monex.pulse.ui

import androidx.compose.ui.input.nestedscroll.nestedScroll
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.scaffold.*
import io.github.neoruaa.glasmio.scaffold.navigation.GlasmioNavHeaderMotion
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.device.DeviceReader
import com.moqiu.monex.pulse.device.OriginalDisplay
import com.moqiu.monex.pulse.display.DisplayController
import com.moqiu.monex.pulse.display.DisplaySchemes
import com.moqiu.monex.pulse.display.RefreshRateController
import com.moqiu.monex.pulse.monitor.MonitorRuntime
import com.moqiu.monex.pulse.monitor.HudPreset
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.PrivilegedCommands
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.PulsePreferences
import com.moqiu.monex.pulse.preferences.ThemeChoice

internal enum class Tab(val label: String, val icon: SfSymbol) {
    Home("首页", SfSymbol.House),
    Display("显示", SfSymbol.SquareStack),
    Video("录制", SfSymbol.PlayFilled),
    Monitor("监测", SfSymbol.Waveform),
    Records("记录", SfSymbol.MusicNoteList),
}

private enum class Route(val label: String) {
    Profiles("游戏配置"), Capabilities("设备能力"), Games("选择游戏"), Replays("全部回放"),
    Main(""), Smart("智能记录"), SmartApps("指定应用"), Settings("设置"), Permission("权限管理"), About("关于MoPulse"), License("开源许可证"), Safety("显示安全保护"), Schemes("我的显示方案"), Overlay("悬浮监视窗"), Hud("悬浮监视窗设置"), Glass("液态玻璃效果"), Chart("性能曲线"), MonitorDetails("详细参数"), RecordDetail("性能报告"),
}

private enum class Modal { Appearance, Reset }

@Composable
internal fun PulseApp(stored: PulsePreferences, manager: PermissionManager, devices: DeviceReader,
                      controls: DisplayController, rates: RefreshRateController, schemes: DisplaySchemes, dark: Boolean, videoPage: Boolean? = null) {
    val preferences by stored.state.collectAsState()
    val permissions by manager.state.collectAsState()
    val display = devices.display.collectAsState()
    val displayId = display.field { it.displayId }
    val physicalSize = display.field { it.physicalSize.value }
    val safety by controls.state.collectAsState()
    val rateState by rates.state.collectAsState()
    val savedSchemes by schemes.state.collectAsState()
    val view = LocalView.current
    // Hardware acceleration becomes reliable after the decor view attaches.
    var opticsSupported by remember(view) { mutableStateOf(canUseOptics(view.isHardwareAccelerated)) }
    LaunchedEffect(view) {
        withFrameNanos { }
        opticsSupported = canUseOptics(view.isHardwareAccelerated)
    }
    val optical = preferences.glass && opticsSupported
    val displayDraft = rememberSaveable(saver = DisplayDraft.Saver) { DisplayDraft() }
    var restore by rememberSaveable { mutableStateOf<DisplayRestore?>(null) }
    var tab by rememberSaveable { mutableStateOf(if (videoPage == null) Tab.Home else Tab.Video) }
    var comparisonSeed by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedRecord by rememberSaveable { mutableStateOf<String?>(null) }
    var route by rememberSaveable { mutableStateOf(Route.Main) }
    var overlayParent by rememberSaveable { mutableStateOf(Route.Main) }
    var selectedHud by rememberSaveable { mutableStateOf(HudPreset.Fps) }
    var permissionParent by rememberSaveable { mutableStateOf(Route.Main) }
    var licenseFile by rememberSaveable { mutableStateOf("") }
    var modal by rememberSaveable { mutableStateOf<Modal?>(null) }
    val holder = rememberSaveableStateHolder()
    val usable = permissions.usable(preferences.mode)
    val mode = preferences.mode
    LaunchedEffect(mode, usable) {
        if ((mode == WorkMode.Normal || (mode == WorkMode.Adb && !usable)) && MonitorRuntime.state.value.let { it.running || it.initializing }) {
            MonitorRuntime.requestStop(view.context)
        }
    }
    var original by remember { mutableStateOf(OriginalDisplay()) }
    LaunchedEffect(mode, usable, displayId) { controls.refresh(mode, usable, displayId) }
    LaunchedEffect(displayId, physicalSize, usable, mode) {
        val privileged = if (usable && mode != WorkMode.Normal) object : PrivilegedCommands {
            override suspend fun execute(command: com.moqiu.monex.pulse.permissions.ReadCommand) = manager.run(mode, command)
        } else null
        original = devices.originals(displayId, privileged)
    }

    fun permissionPage(parent: Route) {
        permissionParent = parent
        route = Route.Permission
    }

    val rootKey = if (route == Route.Main) tab.name else route.name
    LaunchedEffect(rootKey, physicalSize, permissions.verified(mode)) {
        if (rootKey == Tab.Display.name) rates.refresh()
    }
    val navbar = WindowInsets.navigationBars.union(WindowInsets.displayCutout).asPaddingValues().calculateBottomPadding()
    val navSpace = with(LocalDensity.current) { (94 + (fontScale - 1f).coerceAtLeast(0f) * 18).dp }
    val roots = remember { Tab.entries.map { it.name }.toSet() }
    // One parent chain drives both preview and commit.
    val stack = buildList {
        add(Tab.Home.name)
        if (tab != Tab.Home) add(tab.name)
        fun push(destination: Route) {
            when (destination) {
                Route.Main -> return
                Route.License -> push(Route.About)
                Route.Capabilities -> push(Route.Permission)
                Route.Permission -> push(permissionParent)
                Route.About, Route.Safety -> push(Route.Settings)
                Route.SmartApps -> push(Route.Smart)
                Route.Hud -> push(Route.Overlay)
                Route.Overlay -> push(overlayParent)
                else -> Unit
            }
            add(destination.name)
        }
        push(route)
    }
    // Both navigation scenes may be mounted during a swipe. Never attach the
    // same ScrollState to two different pages, even on a canceled pop.
    val keys = remember { roots + Route.entries.map { it.name } }
    val scrolls = rememberPageScrolls(keys)
    // Reopening a different document should not inherit the previous reading position.
    fun resetScroll(key: Route) {
        val scroll = scrolls.getValue(key.name)
        scroll.dispatchRawDelta(-scroll.value.toFloat())
    }
    val motion = remember { PageMotion(rootKey) }
    val parent = stack.getOrNull(stack.lastIndex - 1)
    val requestBack = PageBackHandler(
        motion, rootKey, parent, preferences.welcomed && !safety.busy && modal == null,
    ) {
        val previousTab = Tab.entries.firstOrNull { it.name == parent }
        if (previousTab == null) route = Route.valueOf(checkNotNull(parent))
        else {
            tab = previousTab
            route = Route.Main
        }
    }
    LaunchedEffect(rootKey) { motion.navigate(rootKey, roots) }

    val pageCapture = if (optical && (modal != null || safety.busy)) rememberLayerBackdrop() else null
    PulseTheme(
        dark, optical, pageCapture, glassDiffusion = preferences.glassDiffusion,
        reduceGlassOnScroll = preferences.reduceGlassOnScroll,
    ) {
        Box(Modifier.fillMaxSize()) {
            // Only root-level sheets need a capture of the entire stage. Page
            // controls and the bar have closer, independent sources.
            val capture = if (pageCapture != null) {
                Modifier.layerBackdrop(pageCapture, reuseContent = true).trackBackdropPosition(pageCapture)
            } else Modifier
            Box(Modifier.fillMaxSize().then(capture)) {
                if (!preferences.welcomed) {
                    Welcome(optical) { choice ->
                        stored.update { it.copy(welcomed = true, mode = choice) }
                        if (choice != WorkMode.Normal) {
                            permissionPage(Route.Main)
                            manager.authorize(choice)
                        }
                    }
                } else {
                    PulseScenes(motion, roots, tab, scrolls, rootKey, { tab = it }) { key ->
                        val primary = Tab.entries.firstOrNull { it.name == key }
                        val title = when (primary) {
                            Tab.Home -> "MoPulse"
                            Tab.Records -> "性能记录"
                            Tab.Display -> "显示管理"
                            Tab.Video -> "屏幕录制"
                            Tab.Monitor -> "实时监测"
                            null -> Route.valueOf(key).label
                        }
                        holder.SaveableStateProvider(key) {
                            if (key == Route.Replays.name) {
                                ReplayGrid(scrolls.getValue(key), navbar, requestBack)
                                return@SaveableStateProvider
                            }
                            PulsePage(
                                title = title, brand = primary == Tab.Home,
                                scroll = scrolls.getValue(key),
                                bottom = navbar + if (primary != null) navSpace else 0.dp,
                                onBack = if (primary == null) requestBack else null,
                                actions = {
                                    if (primary == Tab.Home) {
                                        ToolbarButton(Glyph.Settings, "设置") { route = Route.Settings }
                                    } else if (primary == Tab.Display) {
                                        DisplayRestoreMenu({ canRestoreDisplay(it, original, safety) }) { restore = it }
                                    }
                                },
                            ) {
                                when (key) {
                                    Tab.Home.name -> Dashboard(
                                        devices.identity, devices.battery, mode, permissions, devices.display,
                                        games = { route = Route.Profiles },
                                        navigate = { tab = it },
                                        windows = { overlayParent = Route.Main; route = Route.Overlay },
                                        onPermission = { permissionPage(Route.Main) },
                                        onRecovery = if (safety.recoveryRequired) ({ route = Route.Safety }) else null,
                                    )
                                    Tab.Display.name -> {
                                        DisplayPage(display.value, original, safety, controls, displayDraft, savedSchemes.size, restore,
                                            { restore = it }, { route = Route.Schemes },
                                            rateState, permissions.verified(mode), rates::select)
                                    }
                                    Route.Schemes.name -> {
                                        DisplaySchemesPage(savedSchemes, schemes, displayDraft, display.value, original, safety, controls)
                                    }
                                    Tab.Video.name -> ScreenPage(videoPage, { route = Route.Games }, { route = Route.Replays })
                                    Route.Games.name -> GameSelection()
                                    Tab.Monitor.name -> {
                                        MonitorPage(mode, permissions.verified(mode), { permissionPage(Route.Main) }, {
                                            overlayParent = Route.Main
                                            route = Route.Overlay
                                        }, { tab = Tab.Records }, { route = Route.Chart }, { route = Route.MonitorDetails },
                                            devices.display.pageState().field { it.refreshHz.value }, { route = Route.Smart })
                                    }
                                    Route.Smart.name -> SmartSettingsPage {
                                        resetScroll(Route.SmartApps)
                                        route = Route.SmartApps
                                    }
                                    Route.SmartApps.name -> SmartAppsPage()
                                    Route.Overlay.name -> {
                                        if (permissions.verified(mode)) OverlayCenter { id ->
                                            if (selectedHud != id) {
                                                holder.removeState(Route.Hud.name)
                                                resetScroll(Route.Hud)
                                            }
                                            selectedHud = id
                                            route = Route.Hud
                                        }
                                        else MonitoringAccessRequired(mode) { permissionPage(Route.Overlay) }
                                    }
                                    Route.Hud.name -> {
                                        if (permissions.verified(mode)) OverlaySettingsPage(selectedHud)
                                        else MonitoringAccessRequired(mode) { permissionPage(Route.Hud) }
                                    }
                                    Tab.Records.name -> {
                                        if (permissions.verified(mode)) RecordsPage(scrolls.getValue(key), comparisonSeed, onComparisonSeedConsumed = { comparisonSeed = null }) {
                                            if (selectedRecord != it) {
                                                holder.removeState(Route.RecordDetail.name)
                                                resetScroll(Route.RecordDetail)
                                            }
                                            selectedRecord = it
                                            route = Route.RecordDetail
                                        }
                                        else MonitoringAccessRequired(mode) { permissionPage(Route.Main) }
                                    }
                                    Route.Chart.name -> {
                                        if (permissions.verified(mode)) MonitorChart()
                                        else MonitoringAccessRequired(mode) { permissionPage(Route.Chart) }
                                    }
                                    Route.MonitorDetails.name -> {
                                        if (permissions.verified(mode)) MonitorDetails(devices.display.pageState().field { it.refreshHz.value })
                                        else MonitoringAccessRequired(mode) { permissionPage(Route.MonitorDetails) }
                                    }
                                    Route.RecordDetail.name -> {
                                        if (permissions.verified(mode)) {
                                            selectedRecord?.let {
                                                RecordDetailPage(it, onDeleted = { route = Route.Main }, onCompare = { id ->
                                                    comparisonSeed = id
                                                    tab = Tab.Records
                                                    route = Route.Main
                                                })
                                            }
                                        } else MonitoringAccessRequired(mode) { permissionPage(Route.RecordDetail) }
                                    }
                                    Route.Settings.name -> SettingsPage(
                                        preferences, opticsSupported, permissions,
                                        onPermission = { permissionPage(Route.Settings) },
                                        onAppearance = { modal = Modal.Appearance },
                                        onAbout = { route = Route.About },
                                        onGlass = { stored.update { it.copy(glass = !it.glass) } },
                                        onGlassPage = { route = Route.Glass },
                                        onReset = { modal = Modal.Reset },
                                        onSafety = { route = Route.Safety },
                                        onOverlay = { overlayParent = Route.Settings; route = Route.Overlay },
                                    )
                                    Route.Glass.name -> GlassPage(
                                        value = preferences.glassDiffusion,
                                        enabled = preferences.glass && opticsSupported,
                                        onChange = { v -> stored.updateTransient { it.copy(glassDiffusion = v) } },
                                        onFinished = { stored.persist() },
                                        reduceGlassOnScroll = preferences.reduceGlassOnScroll,
                                        onToggleScroll = { stored.update { it.copy(reduceGlassOnScroll = !it.reduceGlassOnScroll) } },
                                    )
                                    Route.Safety.name -> DisplaySafetyPage(safety, controls::recover)
                                    Route.Profiles.name -> ProfilesPage(permissions.verified(mode), safety.capability.canChangeSize, rateState.writable)
                                    Route.Capabilities.name -> CapabilitiesPage(mode,manager,permissions,safety.capability.canChangeSize,rateState.writable)
                                    Route.Permission.name -> {
                                        DisplayCard { PreferenceRow(Glyph.Device,"设备能力",separator = false) { route = Route.Capabilities } }
                                        PermissionPage(mode, permissions, {
                                        stored.update { pref -> pref.copy(mode = it) }
                                        manager.onResume(it)
                                    }, manager)
                                    }
                                    Route.About.name -> AboutPage { file ->
                                        if (licenseFile != file) resetScroll(Route.License)
                                        licenseFile = file
                                        route = Route.License
                                    }
                                    Route.License.name -> if (licenseFile.isNotBlank()) LicensePage(licenseFile)
                                }
                            }
                        }
                    }
                }
            }

            modal?.let { active ->
                ScrollGlassWindow { scroll ->
                    GlasmioBottomSheet(
                        title = if (active == Modal.Appearance) "主题与外观" else "恢复默认设置",
                        onDismissRequest = { modal = null }, fitContent = true,
                    ) {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = Rhythm.page).padding(bottom = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (active == Modal.Appearance) {
                                ThemeChoice.entries.forEach { option ->
                                    io.github.neoruaa.glasmio.ui.GlasmioListRow(
                                        option.label, detail = if (option == preferences.theme) "当前" else null,
                                        onClick = { stored.update { it.copy(theme = option) } }, showDisclosure = false,
                                    )
                                }
                                Action("完成", Modifier.fillMaxWidth(), prominent = true) { modal = null }
                            } else {
                                StatusLine(Glyph.Reset, "跟随系统 · 开启玻璃 · 普通模式", "保留历史记录和显示方案。")
                                Action("确认恢复", Modifier.fillMaxWidth(), prominent = true) {
                                    stored.update { it.copy(theme = ThemeChoice.System, glass = true, mode = WorkMode.Normal) }
                                    modal = null
                                }
                            }
                        }
                    }
                }
            }
            DisplayConfirmationLayer(safety, controls)
        }
    }
}

@Composable
private fun rememberPageScrolls(keys: Set<String>): Map<String, ScrollState> {
    val states = keys.map { rememberScrollState() }
    return remember(keys) { keys.zip(states).toMap() }
}

// The bar belongs to the primary scene. A detail sheet covers it naturally.
// Only the two tab bodies fade inside the stationary scaffold.
@Composable
private fun PulseScenes(
    motion: PageMotion, roots: Set<String>, tab: Tab, scrolls: Map<String, ScrollState>,
    activePage: String,
    select: (Tab) -> Unit, content: @Composable (String) -> Unit,
) {
    TrackGlassActivity {
        motion.front != activePage || motion.moving || scrolls.values.any { it.isScrollInProgress }
    }
    val settled = !motion.moving && motion.front == activePage
    val pages = listOfNotNull(motion.behind, motion.front)
    val tabs = pages.filter { it in roots }
    val navigation = rememberGlasmioNavigationScrollState(scrolls.getValue(tab.name))
    if (tabs.isNotEmpty()) {
        val switching = tabs.size == 2
        val fading = motion.phase == BackPhase.Fading
        PageLayer(motion, motion.front in roots, transform = !switching) {
            val header = remember { GlasmioNavHeaderMotion(tab.name) }
            val colors = LocalGlassColors.current
            CompositionLocalProvider(LocalGlassColors provides colors.copy(groupedBackground = Color.Transparent)) {
                GlasmioNavigationScaffold(
                    motion = header, header = { GlasmioHeaderSpec(title = "") },
                    bottomBar = {
                        CompositionLocalProvider(LocalGlassColors provides colors) {
                            val entries = remember { Tab.entries.map { GlasmioTabItem(it, it.label, it.icon) } }
                            GlasmioNavigationBar(
                                items = entries, selectedKey = tab, onExpand = navigation::expand,
                                onSelected = { next ->
                                    // Only forward tab changes can interrupt one another.
                                    if (activePage in roots && next != tab &&
                                        (motion.phase == BackPhase.Idle || motion.phase == BackPhase.Fading)
                                    ) select(next)
                                },
                                compactProgress = navigation.compactProgress, compactSize = 48.dp,
                                modifier = Modifier.align(Alignment.BottomCenter)
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                                    .windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))
                                    .imePadding().padding(horizontal = Rhythm.page, vertical = 8.dp)
                                    .widthIn(max = 448.dp).fillMaxWidth(),
                            )
                        }
                    },
                ) {
                    CompositionLocalProvider(LocalGlassColors provides colors) {
                        Box(Modifier.fillMaxSize().nestedScroll(navigation.nestedScrollConnection)) {
                            tabs.forEach { page ->
                                key(page) {
                                    PageLayer(
                                        motion, !switching || page == motion.front,
                                        transform = switching, fade = fading,
                                    ) {
                                        PageBackdrop(active = page == motion.front, settled = settled) { content(page) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pages.filterNot { it in roots }.forEach { page ->
        key(page) {
            PageLayer(motion, page == motion.front) {
                PageBackdrop(active = page == motion.front, settled = settled) { content(page) }
            }
        }
    }
}

internal val LocalPageActive = compositionLocalOf { true }
internal val LocalPageLive = compositionLocalOf { true }
internal val LocalReportWindows = compositionLocalOf<MutableIntState?> { null }

// A sheet or menu needs the rendered page, not just its wallpaper. Count
// consumers so closing one cannot detach the source of a second overlay.
private val LocalPageCaptureReady = compositionLocalOf { false }
private val LocalPageOverlays = compositionLocalOf<MutableIntState?> { null }

@Composable
internal fun RequirePageCapture(): Boolean {
    val users = LocalPageOverlays.current ?: return true
    DisposableEffect(users) {
        users.intValue++
        onDispose { users.intValue-- }
    }
    return !LocalGlassAppearance.current.usesBackdrop || LocalPageCaptureReady.current
}

@Composable
internal fun PageBackdrop(
    active: Boolean = true, settled: Boolean = true, separateWindow: Boolean = false, content: @Composable () -> Unit,
) {
    val users = remember { mutableIntStateOf(0) }
    val reports = remember { mutableIntStateOf(0) }
    val capture = if (users.intValue > 0 && LocalGlassAppearance.current.usesBackdrop) rememberLayerBackdrop() else null
    val body: @Composable () -> Unit = {
        val source = if (capture == null) Modifier else Modifier
            .layerBackdrop(capture, reuseContent = true).trackBackdropPosition(capture)
        Box(Modifier.fillMaxSize().then(source)) {
            CompositionLocalProvider(
                LocalPageActive provides active,
                LocalPageLive provides (active && settled && reports.intValue == 0),
                LocalReportWindows provides reports,
                LocalPageOverlays provides users,
                LocalPageCaptureReady provides (capture != null),
                content = content,
            )
        }
    }
    if (separateWindow) PulseBackdropProvider(capture, body) else PageWallpaper(capture, body)
}

@Composable
internal fun PulsePage(
    title: String, bottom: androidx.compose.ui.unit.Dp, brand: Boolean = false,
    scroll: ScrollState,
    compact: Boolean = false, contentWidth: androidx.compose.ui.unit.Dp = 680.dp,
    onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val distance = with(LocalDensity.current) { GlasmioHeaderCollapseDefaults.EnterBreakpoint.toPx().coerceAtLeast(1f) }
    val progress = remember(scroll, distance) { { (scroll.value / distance).coerceIn(0f, 1f) } }
    val colors = palette
    GlasmioPinnedPage(
        title = title, scrollBarState = scroll, bottomPadding = bottom,
        // Keep the full viewport (including top padding) in GlasmioPageBody's own capture.
        backgroundColor = colors.background, backgroundBrush = remember(colors) { colors.wallpaper() },
        onNavigateBack = onBack, navigateBackContentDescription = "返回",
        actions = actions, collapseProgressProvider = if (compact) null else progress,
        topBarBlurProgressProvider = progress,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) { insets ->
        Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = contentWidth).fillMaxWidth()
                    .padding(horizontal = Rhythm.page)
                    .padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(Rhythm.block),
            ) {
                if (!compact) Row(
                    Modifier.fillMaxWidth().graphicsLayer {
                        val offset = progress()
                        alpha = 1f - offset
                        translationY = -5.dp.toPx() * offset
                    }.padding(start = 3.dp, end = 3.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (brand) Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(38.dp))
                    Txt(title, if (onBack == null) Type.Display else Type.Title,
                        Modifier.weight(1f).semantics { heading() })
                }
                content()
            }
        }
    }
}

@Composable
internal fun ToolbarButton(glyph: Glyph, label: String, onClick: () -> Unit) {
    GlasmioIconButton(onClick, enabled = true, size = Rhythm.tap, modifier = Modifier.semantics { contentDescription = label }) {
        Icon(glyph, Modifier.size(23.dp), palette.accent)
    }
}

@Composable
private fun Welcome(optical: Boolean, onStart: (WorkMode) -> Unit) {
    var selectedMode by rememberSaveable { mutableStateOf(WorkMode.Normal) }
    ScrollGlassWindow { scroll ->
        Box(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(scroll),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                GlassSurface(Modifier.fillMaxWidth(), shape = LargeShape, sampleBackdrop = optical) {
                    Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
                            BrandMark()
                            Column {
                                Txt("MoPulse", Type.Display, Modifier.semantics { heading() })
                                Caption("作者 · MoQiu")
                            }
                        }
                        DisplayDivider()
                        Txt("掌控显示，洞察性能。", Type.Section)
                    }
                }
                SectionTitle("选择工作模式")
                ModeOptions(selectedMode) { selectedMode = it }
                Action("开始使用", Modifier.fillMaxWidth(), prominent = true) { onStart(selectedMode) }
            }
        }
    }
}
