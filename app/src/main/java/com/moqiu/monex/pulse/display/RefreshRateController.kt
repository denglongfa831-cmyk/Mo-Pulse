package com.moqiu.monex.pulse.display

import android.content.Context
import com.moqiu.monex.pulse.device.DefaultPanel
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.ExecutionIdentity
import com.moqiu.monex.pulse.permissions.WorkMode
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.abs

internal fun samePanelRate(a: Float, b: Float) = abs(a - b) < .025f

internal fun formatHz(hz: Float): String {
    val rounded = kotlin.math.round(hz)
    return if (abs(hz - rounded) < 0.01f) rounded.toInt().toString() else "%.1f".format(hz)
}

internal fun eligibleRates(panel: DefaultPanel): List<Float> =
    panel.size?.let { supportedRates(panel.modes, it) }.orEmpty()

/**
 * Simple refresh-rate lock, rewritten 2026-12-13.
 *
 * Same recipe as the standalone tool verified on the OnePlus 13:
 * write system/secure min+peak and user_refresh_rate to the target,
 * then switch the physical display mode via SurfaceFlinger 1035 last.
 * Original values and the original mode id are backed up once and
 * restored when the user picks system default.
 */
internal class RefreshRateController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val preferences: PulsePreferences,
    private val permissions: PermissionManager,
    private val displayBusy: () -> Boolean,
    private val changed: () -> Unit,
) {
    private val rootPolicy = RatePolicy(context, ExecutionIdentity.Su)
    private val adbPolicy = RatePolicy(context, ExecutionIdentity.Wireless)
    private fun identity() = permissions.identity(preferences.state.value.mode)
    private val requests = RateRequests(rootState())
    val state = requests.state
    @Volatile private var observedOwner: ExecutionIdentity? = null
    private var probing: ExecutionIdentity? = null

    private fun rootState() = RefreshRateState(target = rootPolicy.target, hasReceipt = rootPolicy.receipt)

    fun refresh() {
        if (state.value.writing) return
        val owner = identity()
        if (observedOwner != owner) {
            probing = null
            observedOwner = owner
            requests.replace(if (owner == ExecutionIdentity.Su) rootState()
                else RefreshRateState(adb = true, writable = false))
        }
        if (owner == null) return
        val version = requests.revision
        if (owner != ExecutionIdentity.Su) {
            if (probing == owner) return
            probing = owner
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { RatePolicy(context, owner).probe() }
                    if (version == requests.revision && owner == identity()) requests.replace(result)
                } finally {
                    if (probing == owner) probing = null
                }
            }
        } else if (!state.value.failure) {
            scope.launch {
                val actual = withContext(Dispatchers.IO) {
                    try { readDefaultPanel(context).hz } catch (_: RuntimeException) { null }
                }
                if (owner == identity()) requests.observe(version, actual)
            }
        }
    }

    fun checkOutside() = refresh()

    var gameWriting = false
    private fun blockedReason(owner: ExecutionIdentity) = when {
        gameWriting -> "正在应用游戏设置"
        identity() != owner || observedOwner != owner -> "授权身份已改变，请重新验证"
        !state.value.writable -> "等待验证系统策略能力"
        owner != ExecutionIdentity.Su && rootPolicy.receipt -> "请先在 Root 模式恢复系统默认"
        owner == ExecutionIdentity.Su && adbPolicy.receipt -> "请先在 ADB 模式恢复系统默认"
        displayBusy() -> "请先完成分辨率与 DPI 确认"
        else -> null
    }

    fun select(hz: Float?) {
        val owner = identity() ?: return requests.reject("刷新率控制需要 Root 或 ADB 授权")
        blockedReason(owner)?.let { return requests.reject(it) }
        val first = requests.submit(hz) ?: return
        val policy = RatePolicy(context, owner)
        scope.launch {
            var choice = first
            while (true) {
                val current = choice
                val (error, receipt, observed) = withContext(Dispatchers.IO) {
                    val problem = try {
                        blockedReason(owner) ?: policy.change(current.hz) { blockedReason(owner) == null }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (e: IllegalStateException) {
                        e.message ?: "无法核对刷新率策略"
                    } catch (_: Exception) {
                        "切换失败，请检查授权和系统策略"
                    }
                    val snapshot = if (owner != ExecutionIdentity.Su && identity() == owner) policy.probe() else null
                    Triple(problem, policy.receipt, snapshot)
                }
                choice = requests.finish(current, receipt, error, observed) ?: break
            }
            if (owner != identity()) refresh()
            changed()
        }
    }
}
