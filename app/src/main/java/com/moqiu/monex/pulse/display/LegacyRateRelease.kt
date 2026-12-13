package com.moqiu.monex.pulse.display

import android.content.Context
import com.moqiu.monex.pulse.permissions.RootCommands
import com.moqiu.monex.pulse.monitor.MonitorDiagnostics

internal data class LegacyRateSnapshot(val mode: String, val min: String, val peak: String) {
    fun encoded() = "$mode|$min|$peak"
    fun matches(other: LegacyRateSnapshot) = sameMode(mode, other.mode) && sameRate(min, other.min) && sameRate(peak, other.peak)
    fun release(applied: LegacyRateSnapshot, original: LegacyRateSnapshot) = LegacyRateSnapshot(
        if (sameMode(mode, applied.mode)) original.mode else mode,
        if (sameRate(min, applied.min)) original.min else min,
        if (sameRate(peak, applied.peak)) original.peak else peak,
    )

    companion object {
        fun parse(raw: String): LegacyRateSnapshot? {
            val parts = raw.trim().split('|')
            if (parts.size != 3 || !validMode(parts[0]) || !validRate(parts[1]) || !validRate(parts[2])) return null
            return LegacyRateSnapshot(parts[0], parts[1], parts[2])
        }

        private fun validMode(value: String): Boolean = value == "none" ||
            value.split(',').let { it.size == 3 && it.take(2).all { n -> (n.toIntOrNull() ?: -2) in -1..16384 && n.matches(DIMENSION) } &&
                it[2].matches(RATE) && (it[2].toDoubleOrNull() ?: -2.0) in -1.0..1000.0 }
        private fun validRate(value: String) = value == "null" ||
            (value.matches(RATE) && (value.toDoubleOrNull() ?: -1.0) in 0.0..1000.0)
        private fun sameRate(a: String, b: String) = a == b ||
            (a.toDoubleOrNull()?.let { it == b.toDoubleOrNull() } == true)
        private fun sameMode(a: String, b: String): Boolean {
            if (a == b) return true
            val left = a.split(',')
            val right = b.split(',')
            return left.size == 3 && right.size == 3 && left.take(2) == right.take(2) && sameRate(left[2], right[2])
        }
        private val DIMENSION = Regex("-?[0-9]{1,5}")
        private val RATE = Regex("-?[0-9]{1,4}(\\.[0-9]{1,8})?")
    }
}

/** Consumes the 0.3.5 receipt once; matching fields are the only settings eligible for restoration. */
internal class LegacyRateRelease(context: Context) {
    private val journal = context.getSharedPreferences("refresh_policy", Context.MODE_PRIVATE)

    suspend fun reconcile(): Boolean {
        val before = journal.getString("prior", null)?.let(LegacyRateSnapshot::parse) ?: return true
        val applied = journal.getString("applied", null)?.let(LegacyRateSnapshot::parse) ?: return true
        val current = RootCommands.releaseLegacyRate()?.takeIf { it.success }?.output?.let(LegacyRateSnapshot::parse) ?: return false
        val original = current.release(applied, before)
        if (!current.matches(original)) {
            val result = RootCommands.releaseLegacyRate(LegacyRateReleaseCommand(current, original))
            if (result?.success != true || result.output.let(LegacyRateSnapshot::parse)?.matches(original) != true) {
                MonitorDiagnostics.event("upgrade/display", "旧版策略原值尚未通过回读", 5000)
                return false
            }
        }
        return journal.edit().remove("prior").remove("applied").commit()
    }
}

internal data class LegacyRateReleaseCommand(val expected: LegacyRateSnapshot, val original: LegacyRateSnapshot) {
    fun arguments(): List<String>? {
        if (LegacyRateSnapshot.parse(expected.encoded()) == null || LegacyRateSnapshot.parse(original.encoded()) == null) return null
        return listOf("restore", expected.encoded(), original.mode, original.min, original.peak)
    }
}
