package com.moqiu.monex.pulse.recording

import android.content.Context
import android.os.SystemClock
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.monitor.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class GameProfile(
    val hz: Float? = null, val size: SizePreset? = null, val dpi: Int? = null,
    val video: Quality? = null, val replay: Quality? = null,
    val autoReplay: Boolean? = null, val record: Boolean? = null, val hud: Boolean? = null,
    val target: Int? = null
) {
    val display get() = hz != null || size != null || dpi != null
    val watches get() = display || video != null || replay != null || autoReplay == true || record == true || hud == true
    fun encode() = listOf(hz,size,dpi,video,replay,autoReplay,record,hud,target).joinToString("|") { it?.toString().orEmpty() }
    companion object {
        fun decode(s: String): GameProfile? {
            val a = s.split('|')
            if (a.size != 9) return null
            return GameProfile(a[0].toFloatOrNull()?.takeIf { it in 1f..1000f },
                SizePreset.entries.find { it.name == a[1] && it != SizePreset.Default },
                a[2].toIntOrNull()?.takeIf { it.validDensity() },
                Quality.entries.find { it.name == a[3] }, Quality.entries.find { it.name == a[4] },
                a[5].toBooleanStrictOrNull(), a[6].toBooleanStrictOrNull(), a[7].toBooleanStrictOrNull(),
                a[8].toIntOrNull()?.takeIf { it in 15..480 })
        }
    }
}

internal class StableGame {
    var active: String? = null
        private set
    private var candidate: String? = null
    private var since = 0L
    private var last = -1L
    fun accept(pkg: String?, obscured: Boolean, at: Long): Boolean {
        if (at <= last) return false
        last = at
        if (obscured || pkg == active) {
            candidate = active
            since = at
            return false
        }
        if (pkg != candidate) { candidate = pkg; since = at }
        if (at - since < (if (pkg == null) 5000 else 1200)) return false
        active = pkg
        return true
    }
}

internal object GameProfiles {
    val all = MutableStateFlow<Map<String,GameProfile>>(emptyMap())
    val active = MutableStateFlow<String?>(null)
    private var stable = StableGame()
    private var cachedReplay: Triple<ReplayConfig,Map<String,GameProfile>,ReplayConfig>? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var loaded = false
    @Synchronized fun load(context: Context) {
        if (loaded) return
        all.value = context.getSharedPreferences("game_profiles",0).all.mapNotNull { (pkg,v) ->
            GameProfile.decode(v.toString())?.let { pkg to it }
        }.toMap()
        loaded = true
    }

    fun save(context: Context, pkg: String, profile: GameProfile?) {
        load(context)
        context.getSharedPreferences("game_profiles",0).edit().putString(pkg,profile?.encode()).apply()
        all.value = if (profile == null) all.value - pkg else all.value + (pkg to profile)
        SmartPreferences.get(context).refresh()
        if (active.value == pkg) leave(context)
        ReplaySettings.sync(context, true)
    }

    @Synchronized fun replay(context: Context): ReplayConfig {
        load(context)
        val config = ReplaySettings.read(context)
        cachedReplay?.let { if (it.first === config && it.second === all.value) return it.third }
        val games = (if (config.enabled) config.games else emptySet()) +
            all.value.filterValues { it.autoReplay == true }.keys - all.value.filterValues { it.autoReplay == false }.keys
        return ReplayConfig(config.enabled || games.isNotEmpty(), games, all.value.values.any { it.watches }).also { cachedReplay = Triple(config,all.value,it) }
    }
    fun effective(settings: SmartSettings): SmartSettings {
        val games = (if (settings.enabled) settings.packages else emptySet()) +
            all.value.filter { it.key == active.value && it.value.record == true }.keys - all.value.filterValues { it.record == false }.keys
        return settings.copy(enabled = games.isNotEmpty(), packages = games)
    }
    fun options(context: Context, replay: Boolean = false, target: String? = active.value): ScreenOptions {
        val global = ScreenOptions.read(context,replay)
        val game = all.value[target] ?: return global
        val preset = if (replay) game.replay else game.video
        return global.copy(preset = preset ?: global.preset)
    }
    fun observe(app: Context, pkg: String?, obscured: Boolean, atNs: Long) {
        if (all.value.isEmpty()) return
        scope.launch {
            val at = atNs / 1_000_000
            if (SystemClock.elapsedRealtime()-at !in 0..2500) return@launch
            if (!stable.accept(pkg?.takeIf { it in all.value },obscured,at)) return@launch
            active.value = stable.active
            SmartPreferences.get(app).refresh()
            val profile = all.value[stable.active]
            if (profile?.record == true || profile?.hud == true) MonitorRuntime.requestStart(app, smartOnly = true)
            GameDisplay.transition(app, stable.active, profile)
        }
    }
    fun leave(app: Context) {
        scope.launch {
            stable = StableGame()
            if (active.value == null) return@launch
            active.value = null
            SmartPreferences.get(app).refresh()
            if (loaded) GameDisplay.transition(app, null, null)
        }
    }
}
