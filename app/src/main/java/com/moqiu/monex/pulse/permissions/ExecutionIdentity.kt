package com.moqiu.monex.pulse.permissions

internal enum class Transport { Su, Shizuku, Wireless }

// Persist the transport as well as the UID. Equal privilege does not imply the same owner.
internal enum class ExecutionIdentity(val transport: Transport, val uid: Int, val label: String) {
    Su(Transport.Su, 0, "Root"),
    ShizukuRoot(Transport.Shizuku, 0, "Shizuku Root"),
    ShizukuShell(Transport.Shizuku, 2000, "Shizuku Shell"),
    Wireless(Transport.Wireless, 2000, "无线调试 ADB");

    val root get() = uid == 0
    companion object {
        fun verify(transport: Transport, result: CommandResult) = entries.singleOrNull {
            result.success && it.transport == transport && result.output.trim() == it.uid.toString()
        }
    }
}

internal data class Link(
    val identity: ExecutionIdentity? = null,
    val busy: Boolean = false,
    val text: String = if (identity == null) "未连接" else "已连接",
    val probing: Boolean = false,
) {
    val description get() = identity?.let { "${it.label} 已连接 · UID ${it.uid}" } ?: text
    val verified get() = identity != null
}
