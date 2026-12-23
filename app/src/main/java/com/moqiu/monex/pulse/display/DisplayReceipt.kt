package com.moqiu.monex.pulse.display

// One confirmed field, independent of the temporary watchdog transaction.
// "reset" means no override, even when the logical value equals the base.
internal data class DisplayReceipt(val base: String, val original: String, val applied: String) {
    fun encode() = "$base|$original|$applied"

    fun matches(physical: String, current: String) = base == physical &&
        (current == applied || current == "reset" && applied == base)

    companion object {
        fun parse(value: String?): DisplayReceipt? {
            val fields = value?.split('|') ?: return null
            if (fields.size != 3) return null
            val pattern = if ('x' in fields[0]) Regex("[0-9]{3,5}x[0-9]{3,5}") else Regex("[0-9]{2,4}")
            if (!pattern.matches(fields[0]) || fields.drop(1).any { it != "reset" && !pattern.matches(it) }) return null
            return DisplayReceipt(fields[0], fields[1], fields[2])
        }

        fun confirmed(old: DisplayReceipt?, base: String, before: String, target: String): DisplayReceipt? {
            val initial = old?.takeIf { it.matches(base, before) }?.original ?: before
            return if (initial == target) null else DisplayReceipt(base, initial, target)
        }
    }
}
