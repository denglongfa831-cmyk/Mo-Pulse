package com.moqiu.monex.pulse.display

import com.moqiu.monex.pulse.permissions.PHYSICAL_MODE
import com.moqiu.monex.pulse.permissions.RATE_SETTING
import kotlin.math.abs

// Fixed order: system min/peak, then (root only) secure min/peak, system user, SF mode.
internal data class RateReading(val fields: List<String>, val active: String?, val modes: List<String>) {
    fun mode(hz: Float): String? = modes.firstOrNull {
        it.substringAfter('@').substringBefore('@') == active?.substringAfter('@')?.substringBefore('@') &&
            abs(it.substringAfterLast('@').toFloat() - hz) < .5f
    }

    companion object {
        fun parse(output: String, root: Boolean): RateReading? {
            val lines = output.lines()
            val policy = lines.singleOrNull { it.startsWith("policy|") }?.split('|')?.drop(1) ?: return null
            if (policy.size != (if (root) 5 else 2) || policy.any { !it.matches(RATE_SETTING) }) return null
            fun modes(prefix: String) = lines.filter { it.startsWith(prefix) }
                .map { it.substringAfter('|').replace('|', '@') }.filter { it.matches(PHYSICAL_MODE) }
            val active = modes("active|").singleOrNull()
            val modes = modes("mode|")
            if (root && (active == null || active !in modes)) return null
            return RateReading(if (root) policy + requireNotNull(active) else policy, active, modes)
        }
    }
}

internal data class RateReceipt(
    val original: List<String>,
    val applied: List<String>,
    val pending: List<String>? = null,
) {
    fun valid(count: Int) = listOfNotNull(original, applied, pending).all { fields ->
        fields.size == count && fields.withIndex().all { (i, value) ->
            value.matches(if (i == 5) PHYSICAL_MODE else RATE_SETTING)
        }
    }

    fun restore(current: List<String>) = current.mapIndexed { i, value ->
        if (value == applied[i] || value == pending?.get(i)) original[i] else value
    }

    // After a partial restore, retire both restored and externally changed fields.
    // A later external edit back to an old target must not re-establish ownership.
    fun remaining(current: List<String>): RateReceipt {
        val desired = restore(current)
        return RateReceipt(original, current.indices.map { i ->
            if (desired[i] != current[i]) current[i] else original[i]
        })
    }

    fun canChange(current: List<String>) = current.indices.all { i ->
        current[i] == applied[i] || current[i] == original[i]
    } && (pending == null || current == applied)
}

// A legacy ADB receipt has no UID and proves ownership of at most two settings.
internal fun restoreAdbFields(original: List<String>, current: List<String>, previous: String?, pending: String?) =
    current.mapIndexed { i, value -> if (value == previous || value == pending) original[i] else value }
