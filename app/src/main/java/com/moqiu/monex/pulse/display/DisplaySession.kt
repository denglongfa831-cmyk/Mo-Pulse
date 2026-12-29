package com.moqiu.monex.pulse.display

import android.content.Context
import com.moqiu.monex.pulse.monitor.MonitorRuntime
import com.moqiu.monex.pulse.monitor.TimeStatsGuard
import com.moqiu.monex.pulse.permissions.AdbCommands
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The main screen and the notification panel use the same display transaction and verified identity. */
internal class DisplaySession private constructor(context: Context) {
    val preferences = PulsePreferences(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val permissions = PermissionManager(scope)
    private val revision = MutableStateFlow(0L)
    val changed = revision.asStateFlow()
    val controls = DisplayController(context, permissions, scope, ::rateWriting) { revision.update { it + 1 } }
    val rates = RefreshRateController(context, scope, preferences, permissions, ::displayBusy) {
        revision.update { it + 1 }
    }

    private fun rateWriting(): Boolean = rates.state.value.writing || rates.gameWriting
    private fun displayBusy(): Boolean = controls.state.value.busy || controls.state.value.recoveryRequired

    init {
        scope.launch {
            combine(preferences.state, AdbCommands.link) { prefs, link ->
                prefs.mode to (link.verified || link.probing)
            }.distinctUntilChanged().collect { (mode, verified) ->
                if (mode == WorkMode.Adb && !verified) com.moqiu.monex.pulse.permissions.AdbSession.reconnect(context)
            }
        }
        scope.launch {
            var last = preferences.state.value.mode
            preferences.state.map { it.mode }.distinctUntilChanged().collect { mode ->
                AdbCommands.watchShizuku(mode == WorkMode.Adb)
                if (last != mode) {
                    MonitorRuntime.requestStop(context)
                    if (last == WorkMode.Root) permissions.leaveRoot()
                    if (last == WorkMode.Adb) {
                        com.moqiu.monex.pulse.permissions.AdbSession.cancel(context)
                    }
                    last = mode
                }
            }
        }
        scope.launch {
            combine(preferences.state, permissions.state) { prefs, _ ->
                prefs.mode to permissions.identity(prefs.mode)
            }.distinctUntilChanged().collect { (mode, identity) ->
                com.moqiu.monex.pulse.monitor.DeviceAbilities.reset(identity)
                rates.refresh()
                if (identity != null) GameDisplay.recover(context, this@DisplaySession, identity)
                if (identity != null) scope.launch(Dispatchers.IO) { TimeStatsGuard.recover(context, mode, identity) }
                if (mode == WorkMode.Adb) controls.identityChanged(identity)
                if (identity == null && mode == WorkMode.Adb && !AdbCommands.link.value.probing &&
                    MonitorRuntime.state.value.let { state -> state.running || state.initializing }
                ) MonitorRuntime.requestStop(context)
            }
        }
        scope.launch { controls.state.map { it.busy }.distinctUntilChanged().collect(MonitorRuntime::suppressOverlay) }
    }

    companion object {
        private var instance: DisplaySession? = null
        @Synchronized fun get(context: Context): DisplaySession =
            instance ?: DisplaySession(context.applicationContext).also { instance = it }
    }
}
