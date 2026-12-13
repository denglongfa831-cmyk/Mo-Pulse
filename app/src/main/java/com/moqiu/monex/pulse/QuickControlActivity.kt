package com.moqiu.monex.pulse

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.moqiu.monex.pulse.device.DeviceReader
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.monitor.*
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.preferences.ThemeChoice
import com.moqiu.monex.pulse.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** An explicit notification activity keeps launches user-initiated and uses the existing safety sheet. */
class QuickControlActivity : ComponentActivity() {
    private lateinit var device: DeviceReader
    private lateinit var access: MutableStateFlow<ProfessionalChecks>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val session = DisplaySession.get(this)
        device = DeviceReader(this)
        access = MutableStateFlow(ProfessionalAccess.read(this))
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { session.changed.collect { device.refreshDisplay() } }
                launch {
                    while (isActive) {
                        access.value = ProfessionalAccess.read(this@QuickControlActivity)
                        delay(2000)
                    }
                }
            }
        }
        setContent { QuickPanel(session, device, access, ::finish, ::openMain) }
    }

    override fun onStart() {
        super.onStart()
        device.start()
    }

    override fun onResume() {
        super.onResume()
        access.value = ProfessionalAccess.read(this)
        val session = DisplaySession.get(this)
        if (session.preferences.state.value.mode == WorkMode.Root) {
            session.permissions.onResume(WorkMode.Root)
            if (!session.permissions.state.value.rootVerified) session.permissions.authorize(WorkMode.Root)
        }
    }

    override fun onStop() {
        device.stop()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        device.refreshDisplay()
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    companion object {
        internal fun intent(context: Context) = Intent(context, QuickControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

@Composable
private fun QuickPanel(
    session: DisplaySession, device: DeviceReader, access: MutableStateFlow<ProfessionalChecks>,
    close: () -> Unit, openMain: () -> Unit,
) {
    val context = LocalContext.current
    val prefs by session.preferences.state.collectAsState()
    val profileStore = remember { OverlayPreferences.get(context) }
    val profiles by profileStore.state.collectAsState()
    val system by access.collectAsState()
    val root by session.permissions.state.collectAsState()
    val safety by session.controls.state.collectAsState()
    val display by device.display.collectAsState()
    val monitor = monitorStatus()
    val capture by CaptureRecorder.state.collectAsState()
    val hiddenByTile by MonitorRuntime.tileWindowsHidden.collectAsState()
    val allowed = prefs.mode == WorkMode.Root && system.allows(root.rootVerified)
    LaunchedEffect(root.rootVerified, display.displayId, prefs.mode, allowed) {
        if (prefs.mode == WorkMode.Root) session.controls.refresh(WorkMode.Root, root.rootVerified, display.displayId)
    }
    val dark = when (prefs.theme) {
        ThemeChoice.System -> isSystemInDarkTheme()
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
    }
    PulseTheme(dark, prefs.glass && canUseOptics(androidx.compose.ui.platform.LocalView.current.isHardwareAccelerated),
        transparentHost = true) {
        if (safety.busy) {
            DisplayConfirmationLayer(safety, session.controls)
        } else {
            io.github.neoruaa.glasmio.ui.GlasmioBottomSheet(
                title = "快捷控制", onDismissRequest = close, fitContent = true,
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!allowed) {
                        StatusLine(Glyph.Shield, if (root.checking) "正在复验 Root" else "请完成专业模式配置后使用快捷控制。")
                        Action("打开应用权限配置", Modifier.fillMaxWidth(), prominent = true, onClick = openMain)
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Txt(if (capture.active) "●  记录中" else "性能记录", Type.Body,
                                    color = if (capture.active) Color(0xffd65166) else palette.ink)
                                if (capture.active) Caption(elapsedLabel(capture.seconds))
                            }
                            Action(if (capture.active) "结束性能记录" else "开始性能记录", prominent = !capture.active, enabled = !monitor.initializing) {
                                if (capture.active) MonitorRuntime.stopRecording(context)
                                else MonitorRuntime.requestStart(context, record = true, fromGame = true)
                            }
                        }
                        DisplayDivider()
                        SectionTitle("悬浮监视窗", if (hiddenByTile) "磁贴已隐藏" else if (monitor.running) "监测中" else "未运行")
                        if (hiddenByTile && profiles.values.any(HudProfile::visible)) {
                            Action("恢复已启用窗口", Modifier.fillMaxWidth(), prominent = true) {
                                MonitorRuntime.hideWindowsFromTile(false)
                                MonitorRuntime.requestStart(context)
                            }
                        }
                        val miniature = profiles.getValue(HudPreset.Mini)
                        DisplayToggleRow("顶部迷你悬浮监视窗", miniature.visible) {
                            if (miniature.visible) profileStore.update(HudPreset.Mini) { it.copy(enabled = false, hidden = false) }
                            else if (ProfessionalAccess.read(context).allows(session.permissions.state.value.rootVerified)) {
                                profileStore.update(HudPreset.Mini) { it.copy(enabled = true, hidden = false) }
                                MonitorRuntime.requestStart(context)
                            }
                        }
                        profiles.filter { (id, profile) -> id != HudPreset.Mini && profile.enabled }.forEach { (id, profile) ->
                            DisplayToggleRow(id.title, !profile.hidden) {
                                profileStore.update(id) { it.copy(hidden = !profile.hidden) }
                                if (profile.hidden) MonitorRuntime.requestStart(context)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val visible = profiles.filterValues(HudProfile::visible)
                            val anyLocked = visible.values.any { it.options.locked }
                            if (visible.isNotEmpty() || profiles.values.any { it.options.locked }) {
                                Action(if (anyLocked || visible.isEmpty()) "解锁悬浮监视窗" else "锁定悬浮监视窗") {
                                    if (anyLocked || visible.isEmpty()) profileStore.unlockAll()
                                    else visible.keys.forEach { id -> profileStore.options(id) { it.copy(locked = true) } }
                                }
                            }
                            if (monitor.running || monitor.initializing) Action("停止监测") {
                                MonitorRuntime.requestStop(context)
                                close()
                            }
                        }
                        monitor.message?.let { Caption(it) }
                        capture.message?.let { Caption(it) }
                    }
                    Action("关闭", Modifier.fillMaxWidth(), onClick = close)
                }
            }
        }
    }
}
