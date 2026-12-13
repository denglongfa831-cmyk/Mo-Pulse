package com.moqiu.monex.pulse.display

import android.content.Context
import com.moqiu.monex.pulse.domain.PixelSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class DisplayScheme(
    val id: String,
    val name: String,
    val size: PixelSize,
    val dpi: Int,
    val autoDpi: Boolean,
)

internal class DisplaySchemes(context: Context) {
    private val storage = context.getSharedPreferences("display_schemes", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read())
    val state = mutable.asStateFlow()

    fun save(scheme: DisplayScheme): Boolean {
        if (scheme.name.isBlank() || !scheme.size.validOverride() || !scheme.dpi.validDensity()) return false
        val items = mutable.value
        val existing = items.indexOfFirst { it.id == scheme.id }
        if (existing < 0 && items.size >= 100) return false
        return persist(if (existing < 0) items + scheme else items.toMutableList().apply { set(existing, scheme) })
    }

    fun remove(id: String) = persist(mutable.value.filterNot { it.id == id })

    private fun persist(items: List<DisplayScheme>): Boolean {
        val data = JSONArray()
        items.forEach { item ->
            data.put(JSONObject().put("id", item.id).put("name", item.name)
                .put("width", item.size.width).put("height", item.size.height).put("dpi", item.dpi)
                .put("auto", item.autoDpi))
        }
        if (!storage.edit().putString("schemes", data.toString()).commit()) return false
        mutable.value = items
        return true
    }

    private fun read(): List<DisplayScheme> {
        val data = runCatching { JSONArray(storage.getString("schemes", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until data.length().coerceAtMost(100)).mapNotNull { index ->
            runCatching {
                val item = data.getJSONObject(index)
                DisplayScheme(
                    item.getString("id"), item.getString("name"),
                    PixelSize(item.getInt("width"), item.getInt("height")), item.getInt("dpi"),
                    item.getBoolean("auto"),
                )
            }.getOrNull()?.takeIf { it.name.isNotBlank() && it.size.validOverride() && it.dpi.validDensity() }
        }
    }
}
