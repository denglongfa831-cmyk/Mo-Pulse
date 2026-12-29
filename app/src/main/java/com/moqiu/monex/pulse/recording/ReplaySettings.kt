package com.moqiu.monex.pulse.recording

import android.content.Context
import android.content.Intent
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow

internal const val SYNC_GAMES = "replay.games"
internal const val AUTO_GAME = "autoGame"
internal const val WATCH_ID = 3092
internal const val REQUEST_ID = 3093

internal object ReplaySettings {
    val state = MutableStateFlow(ReplayConfig())
    @Volatile private var loaded = false
    @Volatile var failedRequest: String? = null
    @Volatile var requesting = false
    @Volatile var pending: String? = null

    @Synchronized fun read(context: Context): ReplayConfig {
        if (!loaded) {
            val prefs = context.getSharedPreferences("screen_replay", 0)
            state.value = ReplayConfig(prefs.getBoolean("auto", false), prefs.getStringSet("games", null).orEmpty().toSet())
            loaded = true
        }
        return state.value
    }

    fun change(context: Context, config: ReplayConfig) {
        context.getSharedPreferences("screen_replay", 0).edit()
            .putBoolean("auto", config.enabled).putStringSet("games", config.games).apply()
        state.value = config
        sync(context, force = true)
    }

    fun sync(context: Context, force: Boolean = false) {
        val watch = GameProfiles.replay(context).watching && !context.needsUsageAccess()
        if (!watch && !force) return
        runCatching {
            val intent = Intent(context, ScreenService::class.java).setAction(SYNC_GAMES)
            if (watch) context.startForegroundService(intent) else context.startService(intent)
        }.onFailure { Toast.makeText(context, "系统限制后台识别，请重新开启", Toast.LENGTH_SHORT).show() }
    }
}

// BOOT_COMPLETED is delivered after credential storage becomes available.
class ReplayBoot : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED ||
            !context.getSystemService(android.os.UserManager::class.java).isUserUnlocked) return
        ReplayOutput.recover(context)
        ReplaySettings.sync(context)
    }
}
