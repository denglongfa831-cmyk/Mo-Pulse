package com.moqiu.monex.pulse

import android.os.Bundle
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.moqiu.monex.pulse.device.DeviceReader
import com.moqiu.monex.pulse.display.DisplaySession
import com.moqiu.monex.pulse.display.DisplaySchemes
import com.moqiu.monex.pulse.monitor.CaptureRecorder
import com.moqiu.monex.pulse.monitor.MonitorRuntime
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.ProfessionalAccess
import com.moqiu.monex.pulse.permissions.ProfessionalChecks
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.PulsePreferences
import com.moqiu.monex.pulse.preferences.ThemeChoice
import com.moqiu.monex.pulse.ui.PulseApp
import com.moqiu.monex.pulse.ui.PulseTheme
import com.moqiu.monex.pulse.ui.ProfessionalSetup
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

class MainActivity : ComponentActivity() {
    private fun recordingPage(): Boolean? {
        if (intent.action == "replay.settings") return true
        if (intent.action != android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES) return null
        return when (intent.getParcelableExtra(android.content.Intent.EXTRA_COMPONENT_NAME,
                android.content.ComponentName::class.java)?.className) {
            com.moqiu.monex.pulse.tiles.ReplayTileService::class.java.name -> true
            com.moqiu.monex.pulse.tiles.ScreenTileService::class.java.name -> false
            else -> null
        }
    }

    private lateinit var preferences: PulsePreferences
    private lateinit var permissions: PermissionManager
    private lateinit var devices: DeviceReader
    private var permissionWatch: Job? = null
    private var restorationChecked = false
    private lateinit var checks: MutableStateFlow<ProfessionalChecks>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.moqiu.monex.pulse.recording.ReplayOutput.recover(this)
        val session = DisplaySession.get(this)
        preferences = session.preferences
        permissions = session.permissions
        checks = MutableStateFlow(ProfessionalAccess.read(this))
        devices = DeviceReader(this)
        val schemes = DisplaySchemes(applicationContext)
        lifecycleScope.launch { CaptureRecorder.restore(applicationContext) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { session.changed.collect { devices.refreshDisplay() } }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(permissions.state, checks, preferences.state.map { it.mode }) { root, access, mode ->
                    access.allows(root.verified(mode))
                }.distinctUntilChanged().collect { ready ->
                    if (ready) MonitorRuntime.restoreWindows(this@MainActivity)
                }
            }
        }
        val videoPage = recordingPage()
        setContent {
            val prefs by preferences.state.collectAsState()
            val permission by permissions.state.collectAsState()
            val required by checks.collectAsState()
            val safety by session.controls.state.collectAsState()
            val dark = when (prefs.theme) {
                ThemeChoice.System -> isSystemInDarkTheme()
                ThemeChoice.Light -> false
                ThemeChoice.Dark -> true
            }
            LaunchedEffect(dark) {
                val transparent = android.graphics.Color.TRANSPARENT
                val style = if (dark) SystemBarStyle.dark(transparent)
                else SystemBarStyle.light(transparent, 0xAA101713.toInt())
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            if (prefs.welcomed && (prefs.mode == WorkMode.Root || permission.verified(prefs.mode)) && !required.allows(permission.verified(prefs.mode)) && !safety.busy) {
                PulseTheme(
                    dark, prefs.glass && com.moqiu.monex.pulse.ui.canUseOptics(androidx.compose.ui.platform.LocalView.current.isHardwareAccelerated),
                    reduceGlassOnScroll = prefs.reduceGlassOnScroll,
                ) {
                    ProfessionalSetup(required, permission, prefs.mode, { permissions.authorize(prefs.mode) }, ::refreshAccess,
                        onFinish = {
                            ProfessionalAccess.finishSetup(this, permissions.state.value.verified(prefs.mode))
                            refreshAccess()
                        }, onNormal = {
                            preferences.update { it.copy(mode = WorkMode.Normal) }
                            MonitorRuntime.requestStop(this)
                        }, onExit = ::finishAndRemoveTask,
                    )
                }
            } else PulseApp(preferences, permissions, devices, session.controls, session.rates, schemes, dark, videoPage)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        devices.refreshDisplay()
    }

    override fun onStart() {
        super.onStart()
        devices.start()
    }

    override fun onResume() {
        super.onResume()
        com.moqiu.monex.pulse.recording.ReplaySettings.sync(this)
        permissions.onResume(preferences.state.value.mode)
        if (preferences.state.value.mode == WorkMode.Adb) com.moqiu.monex.pulse.permissions.AdbSession.reconnect(this)
        DisplaySession.get(this).rates.refresh()
        refreshAccess()
        if (!restorationChecked && preferences.state.value.mode == WorkMode.Root) {
            restorationChecked = true
            if (!permissions.state.value.rootVerified) permissions.authorize(WorkMode.Root)
        }
        permissionWatch = lifecycleScope.launch {
            while (isActive) {
                delay(5000)
                permissions.refresh()
                refreshAccess()
            }
        }
    }

    override fun onPause() {
        permissionWatch?.cancel()
        super.onPause()
    }

    override fun onStop() {
        DisplaySession.get(this).rates.checkOutside()
        devices.stop()
        super.onStop()
    }

    private fun refreshAccess() {
        checks.value = ProfessionalAccess.read(this)
        MonitorRuntime.refreshOverlayPermission(this)
    }
}
