package com.moqiu.monex.pulse.preferences

import android.content.Context
import com.moqiu.monex.pulse.permissions.WorkMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeChoice(val label: String) { System("跟随系统"), Light("浅色"), Dark("深色") }

data class Preferences(
    val welcomed: Boolean = false,
    val mode: WorkMode = WorkMode.Normal,
    val theme: ThemeChoice = ThemeChoice.System,
    val glass: Boolean = true,
)

class PulsePreferences(context: Context) {
    private val storage = context.getSharedPreferences("pulse_preferences", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        Preferences(
            welcomed = storage.getBoolean("welcomed", false),
            mode = WorkMode.entries.find { it.name == storage.getString("mode", "") } ?: WorkMode.Normal,
            theme = ThemeChoice.entries.find { it.name == storage.getString("theme", "") } ?: ThemeChoice.System,
            glass = storage.getBoolean("glass", true),
        )
    )
    val state = mutable.asStateFlow()

    fun update(transform: (Preferences) -> Preferences) {
        val value = transform(mutable.value)
        storage.edit()
            .putBoolean("welcomed", value.welcomed)
            .putString("mode", value.mode.name)
            .putString("theme", value.theme.name)
            .putBoolean("glass", value.glass)
            .apply()
        mutable.value = value
    }
}
