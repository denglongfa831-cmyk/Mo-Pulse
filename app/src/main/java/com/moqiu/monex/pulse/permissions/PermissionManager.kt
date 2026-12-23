package com.moqiu.monex.pulse.permissions

import com.moqiu.monex.pulse.monitor.MonitorDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class WorkMode(val label: String, val description: String) {
    Root("Root 模式", "显示控制与性能监测"),
    Adb("ADB 模式", "免 Root · 本机无线调试"),
    Normal("普通模式", "查看基础设备信息"),
}

data class PermissionState(
    val rootAvailable: Boolean = false,
    val rootVerified: Boolean = false,
    val rootMessage: String = "尚未验证 Root",
    val adbVerified: Boolean = false,
    val adbMessage: String = "未连接",
    val checking: Boolean = false,
) {
    fun description(mode: WorkMode) = when (mode) {
        WorkMode.Root -> rootMessage
        WorkMode.Adb -> adbMessage
        WorkMode.Normal -> "普通权限已就绪"
    }
    fun verified(mode: WorkMode) = when (mode) {
        WorkMode.Root -> rootVerified
        WorkMode.Adb -> adbVerified
        WorkMode.Normal -> false
    }
    fun usable(mode: WorkMode) = mode == WorkMode.Normal || verified(mode)
}

class PermissionManager(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(PermissionState())
    val state = mutable.asStateFlow()
    private var scan: Job? = null
    private var check: Job? = null
    private var recheckRoot = false

    init {
        refresh()
        scope.launch {
            AdbCommands.link.collect { link ->
                mutable.value = state.value.copy(adbVerified = link.verified, adbMessage = link.description)
            }
        }
    }

    fun leaveRoot() {
        check?.cancel()
        check = null
        recheckRoot = false
        mutable.value = state.value.copy(rootVerified = false, checking = false, rootMessage = "等待验证 Root")
    }

    fun refresh() {
        if (scan?.isActive == true) return
        scan = scope.launch {
            val available = withContext(Dispatchers.IO) { RootCommands.hasSu() }
            applyAvailability(available)
        }
    }

    private fun applyAvailability(su: Boolean) {
        val previous = state.value
        mutable.value = previous.copy(
            rootAvailable = su,
            rootVerified = previous.rootVerified && su,
            rootMessage = when {
                !su -> "未检测到可执行的 su"
                !previous.rootAvailable -> "等待验证 Root"
                else -> previous.rootMessage
            },
        )
    }

    internal fun identity(mode: WorkMode): ExecutionIdentity? = when (mode) {
        WorkMode.Root -> ExecutionIdentity.Su.takeIf { state.value.rootVerified }
        WorkMode.Adb -> AdbCommands.link.value.identity.takeIf { state.value.adbVerified }
        WorkMode.Normal -> null
    }

    fun onResume(mode: WorkMode) {
        if (mode == WorkMode.Adb) AdbCommands.refreshShizuku()
        refresh()
        if (mode == WorkMode.Root && recheckRoot && state.value.rootAvailable) authorize(mode)
    }

    fun authorize(mode: WorkMode) {
        if (mode != WorkMode.Root || check?.isActive == true) return
        refresh()
        check = scope.launch {
            mutable.value = state.value.copy(checking = true)
            scan?.join()
            val answer = RootCommands.execute(ReadCommand.Identity)
            val uid = answer.output.trim().toIntOrNull().takeIf { answer.success }
            MonitorDiagnostics.event("root/verify", "id -u exit=${answer.exitCode} uid=$uid error=${answer.error ?: "-"}")
            recheckRoot = uid == 0
            mutable.value = state.value.copy(rootVerified = uid == 0, checking = false,
                rootMessage = if (uid == 0) "Root 已验证 · UID 0" else answer.error ?: "su 未取得 UID 0")
        }
    }

    suspend fun run(mode: WorkMode, command: ReadCommand): CommandResult =
        if (state.value.verified(mode)) requireNotNull(mode.backend()).execute(command)
        else CommandResult.failure("需要已验证的特权连接")

    internal suspend fun display(mode: WorkMode, command: GuardCommand): CommandResult =
        if (state.value.verified(mode)) requireNotNull(mode.backend()).display(command)
        else CommandResult.failure("请恢复原工作模式并验证授权")
}
