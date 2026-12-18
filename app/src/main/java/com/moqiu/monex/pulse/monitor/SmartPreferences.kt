package com.moqiu.monex.pulse.monitor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class SmartPreferences private constructor(context: Context) {
    private val store = context.getSharedPreferences("smart_recording", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(SmartSettings(
        enabled = store.getBoolean("enabled", false),
        packages = store.getStringSet("packages", emptySet()).orEmpty().toSet(),
        saveOnExit = store.getBoolean("save", true),
        delaySeconds = store.getLong("delay", 15).coerceIn(0, 599999),
        limitSeconds = store.getLong("limit", 0).takeIf { it in 1L..599999L },
    ))
    val state = mutable.asStateFlow()

    // A sticky service restart must not undo a manual stop or a completed time limit.
    fun recordingPolicy() = SmartRecording(store.getString("blocked", null)) {
        store.edit().putString("blocked", it).apply()
    }

    @Synchronized
    fun update(change: (SmartSettings) -> SmartSettings) {
        val next = change(mutable.value)
        store.edit().putBoolean("enabled", next.enabled).putStringSet("packages", next.packages)
            .putBoolean("save", next.saveOnExit).putLong("delay", next.delaySeconds)
            .putLong("limit", next.limitSeconds ?: 0).apply()
        mutable.value = next
    }

    companion object {
        @Volatile private var instance: SmartPreferences? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: SmartPreferences(context.applicationContext).also { instance = it }
        }
    }
}
