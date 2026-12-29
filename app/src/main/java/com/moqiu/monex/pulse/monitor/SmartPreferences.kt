package com.moqiu.monex.pulse.monitor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SmartPreferences private constructor(context: Context) {
    private val store = context.getSharedPreferences("smart_recording", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(SmartSettings(
        startDelaySeconds = store.getLong("startDelay", 0).coerceIn(0, 599999),
        appStartDelays = store.getStringSet("appStartDelays", emptySet()).orEmpty().mapNotNull { entry ->
            val seconds = entry.substringAfter(':', "").toLongOrNull() ?: return@mapNotNull null
            if (seconds in 0L..599999L) entry.substringBefore(':') to seconds else null
        }.toMap(),
        enabled = store.getBoolean("enabled", false),
        packages = store.getStringSet("packages", emptySet()).orEmpty().toSet(),
        saveOnExit = store.getBoolean("save", true),
        delaySeconds = store.getLong("delay", 15).coerceIn(0, 599999),
        limitSeconds = store.getLong("limit", 0).takeIf { it in 1L..599999L },
    ))
    val state = mutable.asStateFlow()
    init { com.moqiu.monex.pulse.recording.GameProfiles.load(context) }
    val effective = MutableStateFlow(com.moqiu.monex.pulse.recording.GameProfiles.effective(mutable.value))
    fun refresh() { effective.value = com.moqiu.monex.pulse.recording.GameProfiles.effective(mutable.value) }

    // A sticky service restart must not undo a manual stop or a completed time limit.
    fun recordingPolicy() = SmartRecording(store.getString("blocked", null)) {
        store.edit().putString("blocked", it).apply()
    }

    @Synchronized
    fun update(change: (SmartSettings) -> SmartSettings) {
        val changed = change(mutable.value)
        val next = changed.copy(appStartDelays = changed.appStartDelays.filterKeys { it in changed.packages })
        store.edit().putBoolean("enabled", next.enabled).putStringSet("packages", next.packages)
            .putLong("startDelay", next.startDelaySeconds)
            .putStringSet("appStartDelays", next.appStartDelays.map { (pkg, seconds) -> "$pkg:$seconds" }.toSet())
            .putBoolean("save", next.saveOnExit).putLong("delay", next.delaySeconds)
            .putLong("limit", next.limitSeconds ?: 0).apply()
        mutable.value = next
        refresh()
    }

    companion object {
        @Volatile private var instance: SmartPreferences? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: SmartPreferences(context.applicationContext).also { instance = it }
        }
    }
}
