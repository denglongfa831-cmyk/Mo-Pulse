package com.moqiu.monex.pulse.permissions

import com.moqiu.monex.pulse.monitor.MonitorDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class WorkMode(val label: String, val description: String) {
    Root("Root 模式", "显示控制与性能监测"),
    Normal("普通模式", "查看基础设备信息"),
}

data class PermissionState(
    val rootAvailable: Boolean = false,
    val rootVerified: Boolean = false,
    val rootMessage: String = "尚未验证 Root",
    val checking: Boolean = false,
) {
    fun description(mode: WorkMode) = if (mode == WorkMode.Root) rootMessage else "普通权限已就绪"
    fun usable(mode: WorkMode) = mode == WorkMode.Normal || rootVerified
}

class PermissionManager(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(PermissionState())
    val state = mutable.asStateFlow()
    private var check: Job? = null
    private var recheckRoot = false

    init { refresh() }

    fun refresh() {
        val previous = state.value
        val su = RootCommands.hasSu()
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

    fun onResume(mode: WorkMode) {
        refresh()
        if (mode == WorkMode.Root && recheckRoot && state.value.rootAvailable) authorize(mode)
    }

    fun authorize(mode: WorkMode) {
        if (mode != WorkMode.Root || check?.isActive == true) return
        refresh()
        check = scope.launch {
            mutable.value = state.value.copy(checking = true)
            val answer = RootCommands.execute(ReadCommand.Identity)
            val uid = answer.output.trim().toIntOrNull().takeIf { answer.success }
            MonitorDiagnostics.event("root/verify", "id -u exit=${answer.exitCode} uid=$uid error=${answer.error ?: "-"}")
            recheckRoot = uid == 0
            mutable.value = state.value.copy(rootVerified = uid == 0, checking = false,
                rootMessage = if (uid == 0) "Root 已验证 · UID 0" else answer.error ?: "su 未取得 UID 0")
        }
    }

    suspend fun run(mode: WorkMode, command: ReadCommand): CommandResult =
        if (mode == WorkMode.Root && state.value.rootVerified) RootCommands.execute(command)
        else CommandResult.failure("需要已验证的 Root")

    internal suspend fun display(mode: WorkMode, command: GuardCommand): CommandResult =
        if (mode == WorkMode.Root) RootCommands.display(command) else CommandResult.failure("显示修改需要 Root")
}
