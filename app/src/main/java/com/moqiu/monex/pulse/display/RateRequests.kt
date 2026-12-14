package com.moqiu.monex.pulse.display

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// null Hz is an explicit restore request. A missing confirmation means unknown policy.
internal data class RateChoice(val hz: Float?)

internal data class RefreshRateState(
    val target: Float? = null,
    val adb: Boolean = false,
    val writable: Boolean = true,
    val hasReceipt: Boolean = false,
    val applied: Boolean = false,
    val writing: Boolean = false,
    val message: String? = null,
    val failure: Boolean = false,
    val confirmed: RateChoice? = if (hasReceipt) null else RateChoice(null),
)

/** Confined to DisplaySession's main dispatcher. Only the owner of the first
 * request starts a worker. Pending choices replace one another, never a running write. */
internal class RateRequests(initial: RefreshRateState) {
    private val mutable = MutableStateFlow(initial)
    val state = mutable.asStateFlow()
    private var pending: RateChoice? = null
    var revision = 0L
        private set

    fun replace(value: RefreshRateState) {
        if (!state.value.writing) {
            revision++
            mutable.value = value
        }
    }

    fun submit(hz: Float?): RateChoice? {
        val old = state.value
        if (old.writing && old.target == hz) return null
        revision++
        val choice = RateChoice(hz)
        if (old.writing) pending = choice
        mutable.value = old.copy(target = hz, writing = true, applied = false, failure = false, message = null)
        return choice.takeUnless { old.writing }
    }

    fun reject(reason: String) {
        if (!state.value.writing) {
            revision++
            mutable.value = state.value.copy(failure = true, message = reason)
        }
    }

    fun observe(version: Long, actual: Float?) {
        val old = state.value
        if (version != revision || old.writing || old.failure) return
        val target = old.target
        val reached = target != null && actual != null && samePanelRate(actual, target)
        mutable.value = old.copy(
            applied = reached,
            confirmed = if (reached) RateChoice(target) else old.confirmed,
            message = when {
                target == null && old.hasReceipt -> "策略未确认，可恢复系统默认"
                target == null -> "已使用系统策略"
                reached -> "已锁定 ${formatHz(target)} Hz"
                else -> "目标 ${formatHz(target)} Hz · 实际 ${actual?.let(::formatHz) ?: "未知"} Hz"
            },
        )
    }

    fun finish(done: RateChoice, receipt: Boolean, error: String?, observed: RefreshRateState? = null): RateChoice? {
        val old = state.value
        val confirmed = if (error == null) done else old.confirmed
        val next = pending
        pending = null
        // A → B → A can reuse a verified A. Retry it if the earlier attempt failed.
        if (next != null && (next != done || error != null)) {
            mutable.value = old.copy(confirmed = confirmed, hasReceipt = receipt)
            return next
        }
        mutable.value = if (observed != null) {
            if (error == null) observed else observed.copy(failure = true, message = error)
        } else RefreshRateState(
            target = confirmed?.hz, confirmed = confirmed, hasReceipt = receipt,
            applied = error == null && done.hz != null, failure = error != null,
            message = error ?: done.hz?.let { "已锁定 ${formatHz(it)} Hz" } ?: "已恢复系统默认",
        )
        return null
    }
}
