package com.moqiu.monex.pulse.display

import android.content.Context
import android.os.Process
import android.os.SystemClock
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.domain.DisplayControl
import com.moqiu.monex.pulse.domain.PixelSize
import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.ExecutionIdentity
import com.moqiu.monex.pulse.permissions.GuardCommand
import com.moqiu.monex.pulse.permissions.GuardOperation
import com.moqiu.monex.pulse.permissions.PermissionManager
import com.moqiu.monex.pulse.permissions.WorkMode
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class DisplayCapability(
    val canChangeSize: Boolean = false,
    val reason: String = "等待验证显示控制能力",
)

internal data class Confirmation(
    val deadline: Long,
    val before: List<Pair<String, String>>,
    val requested: List<Pair<String, String>>,
)

internal data class DisplaySafety(
    val capability: DisplayCapability = DisplayCapability(),
    val phase: String? = null,
    val confirmation: Confirmation? = null,
    val decisionWaiting: Boolean = false,
    val recoveryRequired: Boolean = false,
    val notice: String? = null,
) {
    val busy get() = phase != null
}

private data class Journal(val token: String, val mode: WorkMode, val targets: List<String>, val owner: String?, val game: String? = null)
private data class WorkerStatus(
    val phase: String, val deadline: Long, val live: Boolean, val message: String?, val before: List<String>,
) {
    companion object {
        fun read(result: CommandResult): WorkerStatus? {
            if (!result.success) return null
            val lines = result.output.lines()
            val fields = lines.firstOrNull()?.split('|', limit = 4) ?: return null
            if (fields.first() == "missing") return WorkerStatus("missing", 0, false, null, emptyList())
            if (fields.size != 4) return null
            return WorkerStatus(
                fields[0], fields[1].toLongOrNull() ?: return null, fields[2] == "1",
                fields[3].takeIf(String::isNotBlank), lines.drop(1),
            )
        }
    }
}

internal class DisplayController(
    context: Context,
    private val permissions: PermissionManager,
    private val scope: CoroutineScope,
    private val rateWriting: () -> Boolean,
    private val onChanged: () -> Unit,
) : DisplayControl {
    private val storage = context.getSharedPreferences("display_transaction", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(DisplaySafety())
    val state = mutable.asStateFlow()
    private val transport = Mutex()
    private var inspection: Job? = null
    private var active: Job? = null
    private var inspectedMode = WorkMode.Normal
    private var eligible = false
    private var currentId: Int? = null

    private fun journal(): Journal? {
        val token = storage.getString("token", null) ?: return null
        val mode = WorkMode.entries.firstOrNull { it != WorkMode.Normal && it.name == storage.getString("mode", null) } ?: return null
        val targets = storage.getString("targets", null)?.split('|') ?: return null
        return Journal(token, mode, targets, storage.getString("owner", null), storage.getString("game", null))
    }

    private fun save(journal: Journal) = storage.edit()
        .putString("game",journal.game).putString("owner", journal.owner).putString("token", journal.token).putString("mode", journal.mode.name)
        .putString("targets", journal.targets.joinToString("|")).commit()

    // The quick overlay does not need to probe DPI or resolution capabilities on each open.
    fun recoverIfPending() {
        journal()?.mode?.let { if (active?.isActive != true) refresh(it, permissions.state.value.verified(it), 0) }
    }

    private var inspectedOwner: ExecutionIdentity? = null

    fun identityChanged(identity: ExecutionIdentity?) {
        if (inspectedMode == WorkMode.Adb && inspectedOwner != identity)
            refresh(inspectedMode, identity != null, currentId)
    }

    fun refresh(mode: WorkMode, verified: Boolean, displayId: Int?) {
        val owner = permissions.identity(mode)
        inspectedOwner = owner
        inspectedMode = mode
        currentId = displayId
        eligible = owner != null && verified && mode != WorkMode.Normal && displayId == 0 && Process.myUid() / 100000 == 0
        inspection?.cancel()
        if (active?.isActive == true) return
        if (journal() != null) {
            recover()
            return
        }
        if (!eligible) {
            val reason = when {
                mode == WorkMode.Normal -> "系统修改需要已验证的 Root 或 ADB"
                !verified -> permissions.state.value.description(mode)
                displayId != 0 -> "系统写入仅支持内置默认显示器"
                else -> "系统写入仅支持设备所有者"
            }
            mutable.update { it.copy(capability = DisplayCapability(reason = reason)) }
            return
        }
        mutable.update { it.copy(capability = DisplayCapability()) }
        inspection = scope.launch {
            val answer = call(mode, GuardCommand(GuardOperation.Inspect, owner = owner))
            val ready = answer.success && answer.output == "ready"
            val reason = answer.error ?: if (ready) "已验证参数回读与看门狗所需工具" else "看门狗未报告就绪"
            mutable.update { it.copy(capability = DisplayCapability(canChangeSize = ready, reason = reason)) }
        }
    }

    private fun confirmed(owner: String, index: Int) =
        DisplayReceipt.parse(storage.getString("confirmed.$owner.$index", null))
            ?.takeIf { ('x' in it.base) == (index == 0) }

    // The preview and the actual transaction use the same saved override.
    fun restoreTargets(change: DisplayChange): DisplayChange {
        val owner = inspectedOwner?.name ?: return change
        if (change.size != Change.Reset && change.dpi != Change.Reset) return change
        val size = confirmed(owner, 0)?.original
        val dpi = confirmed(owner, 1)?.original
        // Preserve the explicit system reset for installations without a history.
        if (!storage.contains("history")) return change
        return DisplayChange(
            if (change.size != Change.Reset) change.size else when (size) {
                null -> Change.Unchanged
                "reset" -> Change.Reset
                else -> Change.Set(PixelSize(size.substringBefore('x').toInt(), size.substringAfter('x').toInt()))
            },
            if (change.dpi != Change.Reset) change.dpi else when (dpi) {
                null -> Change.Unchanged
                "reset" -> Change.Reset
                else -> Change.Set(dpi.toInt())
            },
        )
    }

    private fun saveTerminal(journal: Journal, status: WorkerStatus): Boolean {
        if (storage.getBoolean("terminal", false)) return true
        val edit = storage.edit().putBoolean("terminal", true)
        if (status.phase == "committed" && journal.owner != null) {
            if (status.before.size < 4) return false
            for (i in 0..1) {
                val target = journal.targets[i]
                if (target == "-" || target == status.before[i + 2]) continue
                val key = "game.${journal.owner}.$i"
                if (journal.game != null) {
                    if (journal.game == RESTORE) edit.remove(key)
                    else edit.putString(key, DisplayReceipt(status.before[i],status.before[i+2],target).encode())
                    continue
                }
                edit.remove(key)
                val record = DisplayReceipt.confirmed(confirmed(journal.owner, i),
                    status.before[i], status.before[i + 2], target)
                edit.putString("confirmed.${journal.owner}.$i", record?.encode()).putBoolean("history", true)
            }
        }
        return edit.commit()
    }

    private val RESTORE = "@restore"
    fun gameReceipt(owner: ExecutionIdentity, index: Int) =
        DisplayReceipt.parse(storage.getString("game.${owner.name}.$index", null))
    fun gameToken() = journal()?.takeIf { it.game != null }?.token
    fun gameApply(owner: ExecutionIdentity, index: Int, target: String, pkg: String?) {
        if (owner != inspectedOwner || index !in 0..1) return
        val values = MutableList(4) { "-" }
        values[index] = target
        start(values,0,pkg ?: RESTORE)
    }
    override fun apply(change: DisplayChange, display: DisplaySnapshot) {
        if (!change.isEmpty) start(restoreTargets(change).arguments(), display.displayId, null)
    }
    private fun start(values: List<String>, id: Int?, game: String?) {
        val mode = inspectedMode
        val current = state.value
        if (rateWriting()) {
            mutable.update { it.copy(notice = "请等待刷新率策略写入完成") }
            return
        }
        if (current.busy || active?.isActive == true || current.recoveryRequired || journal() != null) return
        if (!eligible || id != currentId || !current.capability.canChangeSize) return
        val owner = inspectedOwner?.takeIf { it == permissions.identity(mode) } ?: return
        if (values.all { it == "-" }) {
            mutable.update { it.copy(notice = "当前授权身份没有对应的恢复记录") }
            return
        }
        val journal = Journal(UUID.randomUUID().toString().replace("-", ""), mode, values, owner.name, game)
        if (!save(journal)) {
            mutable.update { it.copy(notice = "无法保存安全事务记录，系统参数未修改") }
            return
        }
        mutable.update { it.copy(phase = "正在启动独立看门狗", notice = null) }
        active = scope.launch {
            val prepared = call(journal, GuardOperation.Prepare, journal.targets)
            if (!prepared.success) {
                val status = call(journal, GuardOperation.Status)
                if (WorkerStatus.read(status)?.phase == "missing" ||
                    prepared.error?.contains("未清理的安全事务") == true
                ) {
                    finish(prepared.error ?: "未能启动独立看门狗")
                    return@launch
                }
                call(journal, GuardOperation.Revert)
            }
            monitor(journal, allowApply = prepared.success, recovering = false)
        }
    }

    override fun confirm() = decide(GuardOperation.Keep)

    override fun revert() = decide(GuardOperation.Revert)

    private fun decide(operation: GuardOperation) {
        val current = state.value
        if (current.decisionWaiting || current.confirmation == null) return
        if (operation == GuardOperation.Keep && SystemClock.elapsedRealtime() >= current.confirmation.deadline) return
        val journal = journal() ?: return
        mutable.update { it.copy(decisionWaiting = true) }
        scope.launch {
            val answer = call(journal, operation)
            if (!answer.success) {
                mutable.update { it.copy(notice = answer.error ?: "安全请求未送达，独立看门狗仍会按时恢复") }
            }
        }
    }

    override fun recover() {
        val journal = journal() ?: return
        if (active?.isActive == true) return
        val owner = permissions.identity(journal.mode)
        if (owner == null || (journal.owner != null && journal.owner != owner.name)) {
            mutable.update { it.copy(recoveryRequired = true, notice = "请恢复原授权身份 ${journal.owner ?: journal.mode.label} 以检查回退") }
            return
        }
        mutable.update { it.copy(phase = "正在检查上一次安全事务", recoveryRequired = false, notice = null) }
        active = scope.launch {
            call(journal, GuardOperation.Revert)
            monitor(journal, allowApply = false, recovering = true)
        }
    }

    private suspend fun monitor(journal: Journal, allowApply: Boolean, recovering: Boolean) {
        var applySent = false
        var recoverySent = false
        var conflict: String? = null
        var errors = 0
        val started = SystemClock.elapsedRealtime()
        while (scope.isActive) {
            val result = call(journal, GuardOperation.Status)
            val status = WorkerStatus.read(result)
            if (status == null) {
                if (++errors >= 3) {
                    requireRecovery(result.error ?: "无法读取独立回退状态")
                    return
                }
                delay(350)
                continue
            }
            errors = 0
            when (status.phase) {
                "missing" -> {
                    if (storage.getBoolean("terminal", false) || journal.owner != null && !storage.contains("before"))
                        finish("显示事务已结束")
                    else requireRecovery("原事务目录不可用，请核对原授权身份后重试")
                    return
                }
                "restored", "committed", "aborted" -> {
                    if (!saveTerminal(journal, status)) {
                        requireRecovery("无法保存已验证的事务状态")
                        return
                    }
                    val cleared = call(journal, GuardOperation.Clear)
                    if (cleared.success) finish(conflict ?: status.message ?: "显示事务已结束")
                    else requireRecovery("显示事务已结束，等待清理安全记录")
                    return
                }
                "failed" -> {
                    if (!recovering || recoverySent) {
                        requireRecovery(status.message ?: "回退尚未通过验证")
                        return
                    }
                }
                "ready" -> if (allowApply && status.live && !applySent) {
                    val stale = (0..1).any { i ->
                        if (journal.targets[i] == "-") return@any false
                        if (journal.game == RESTORE) {
                            val key = "game.${journal.owner}.$i"
                            val saved = DisplayReceipt.parse(storage.getString(key,null))
                            val mismatch = saved == null || status.before.size < 4 || saved.original != journal.targets[i] ||
                                !saved.matches(status.before[i],status.before[i+2])
                            if (mismatch && status.before.size >= 4) storage.edit().remove(key).commit()
                            return@any mismatch
                        }
                        if (journal.game != null) return@any journal.game != com.moqiu.monex.pulse.recording.GameProfiles.active.value
                        val record = journal.owner?.let { confirmed(it, i) }
                        record != null && journal.targets[i] == record.original &&
                            (status.before.size < 4 || !record.matches(status.before[i], status.before[i + 2]))
                    }
                    if (stale) {
                        call(journal, GuardOperation.Revert)
                        applySent = true
                        conflict = "显示参数已由外部更改，已停止恢复"
                        continue
                    }
                    if (status.before.size < 6 ||
                        !storage.edit().putString("before", status.before.take(6).joinToString("|")).commit()
                    ) {
                        call(journal, GuardOperation.Revert)
                        requireRecovery("无法保存显示原值，已阻止写入")
                        return
                    }
                    val result = call(journal, GuardOperation.Apply)
                    if (result.success) applySent = true
                    else {
                        call(journal, GuardOperation.Revert)
                        requireRecovery(result.error ?: "看门狗未确认写入安全")
                        return
                    }
                }
                "applying", "restoring" -> mutable.update {
                    it.copy(phase = if (status.phase == "applying") "正在写入并回读系统参数" else "正在恢复并回读系统参数",
                        confirmation = null)
                }
                "pending" -> if (!recovering && status.live && status.before.size >= 6) {
                    val confirmation = describe(journal.targets, status)
                    val firstReport = state.value.confirmation == null
                    mutable.update { it.copy(phase = "等待确认", confirmation = confirmation) }
                    if (firstReport) onChanged()
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            if (!status.live && elapsed > 5000 && !recoverySent) {
                val result = call(journal, GuardOperation.Recover)
                if (result.success) recoverySent = true
            }
            if (elapsed > 90000) {
                requireRecovery("无法核实安全恢复结果，记录已保留")
                return
            }
            delay(if (state.value.confirmation != null) 350 else 450)
        }
    }

    private fun finish(message: String) {
        val cleared = storage.edit().remove("token").remove("owner").remove("mode")
            .remove("game").remove("targets").remove("before").remove("terminal").commit()
        mutable.update { it.copy(phase = null, confirmation = null, decisionWaiting = false,
            recoveryRequired = !cleared, notice = message) }
        onChanged()
        scope.launch {
            delay(2600)
            mutable.update { if (it.notice == message && !it.recoveryRequired) it.copy(notice = null) else it }
        }
        // Run after monitor releases the active job.
        scope.launch {
            active?.join()
            if (!state.value.busy && !state.value.recoveryRequired) {
                refresh(inspectedMode, permissions.state.value.usable(inspectedMode), currentId)
            }
        }
    }

    private fun requireRecovery(message: String) {
        mutable.update { it.copy(
            phase = null, confirmation = null, decisionWaiting = false, recoveryRequired = true, notice = message,
        ) }
        onChanged()
    }

    private suspend fun call(journal: Journal, op: GuardOperation, args: List<String> = emptyList()): CommandResult {
        val owner = permissions.identity(journal.mode)
        if (owner == null || journal.owner != null && owner.name != journal.owner)
            return CommandResult.failure("请恢复原显示事务的授权身份")
        return call(journal.mode, GuardCommand(op, journal.token, args, owner))
    }

    private suspend fun call(mode: WorkMode, command: GuardCommand) =
        transport.withLock { permissions.display(mode, command) }

    private fun describe(targets: List<String>, status: WorkerStatus): Confirmation {
        val (size, dpi) = targets
        val before = status.before
        val old = buildList {
            if (size != "-") add("逻辑分辨率" to before[2].takeUnless { it == "reset" }.orEmpty().ifEmpty { before[0] }.pixels())
            if (dpi != "-") add("逻辑 DPI" to before[3].takeUnless { it == "reset" }.orEmpty().ifEmpty { before[1] })
        }
        val new = buildList {
            if (size != "-") add("逻辑分辨率" to (if (size == "reset") before[0] else size).pixels())
            if (dpi != "-") add("逻辑 DPI" to if (dpi == "reset") before[1] else dpi)
        }
        return Confirmation(status.deadline, old, new)
    }

    private fun String.pixels() = replace("x", " × ")
}
