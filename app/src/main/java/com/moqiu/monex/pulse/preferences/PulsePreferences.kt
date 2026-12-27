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
    val reduceGlassOnScroll: Boolean = true,
    val glassDiffusion: Float = 0.5f,
)

class PulsePreferences(context: Context) {
    companion object {
        fun currentMode(context: Context): WorkMode {
            val name = context.getSharedPreferences("pulse_preferences", Context.MODE_PRIVATE).getString("mode", "")
            return WorkMode.entries.find { it.name == name } ?: WorkMode.Normal
        }
    }

    private val storage = context.getSharedPreferences("pulse_preferences", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        Preferences(
            welcomed = storage.getBoolean("welcomed", false),
            mode = currentMode(context),
            theme = ThemeChoice.entries.find { it.name == storage.getString("theme", "") } ?: ThemeChoice.System,
            glass = storage.getBoolean("glass", true),
            reduceGlassOnScroll = storage.getBoolean("reduce_glass_on_scroll", true),
            glassDiffusion = storage.getFloat("glass_diffusion", 0.5f).coerceIn(0f, 1f),
        )
    )
    val state = mutable.asStateFlow()

    // 拖动滑杆时只更新内存状态实时预览，松手再 persist() 落盘，避免高频写盘卡顿。
    fun updateTransient(transform: (Preferences) -> Preferences) {
        mutable.value = transform(mutable.value)
    }

    fun persist() = update { it }

    fun update(transform: (Preferences) -> Preferences) {
        val value = transform(mutable.value)
        storage.edit()
            .putBoolean("welcomed", value.welcomed)
            .putString("mode", value.mode.name)
            .putString("theme", value.theme.name)
            .putBoolean("glass", value.glass)
            .putBoolean("reduce_glass_on_scroll", value.reduceGlassOnScroll)
            .putFloat("glass_diffusion", value.glassDiffusion.coerceIn(0f, 1f))
            .apply()
        mutable.value = value
    }
}
