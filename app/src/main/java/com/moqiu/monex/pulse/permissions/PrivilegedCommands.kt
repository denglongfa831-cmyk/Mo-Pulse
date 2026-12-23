package com.moqiu.monex.pulse.permissions

import com.topjohnwu.superuser.Shell
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ReadCommand(val code: Int, vararg val arguments: String) {
    Identity(1, "/system/bin/id", "-u"),
    DisplaySize(2, "/system/bin/wm", "size"),
    DisplayDensity(3, "/system/bin/wm", "density"),
}

data class CommandResult(
    val exitCode: Int,
    val output: String = "",
    val error: String? = null,
) {
    val success get() = exitCode == 0 && error == null

    companion object {
        fun failure(message: String) = CommandResult(-1, error = message)
    }
}

interface PrivilegedCommands {
    suspend fun execute(command: ReadCommand): CommandResult
}

internal interface Backend : PrivilegedCommands {
    fun openMonitor(report: (String) -> Unit): MonitorSession?
    suspend fun display(command: GuardCommand): CommandResult
    suspend fun collapseShade(): CommandResult
}

internal fun WorkMode.backend(): Backend? = when (this) {
    WorkMode.Root -> RootCommands
    WorkMode.Adb -> AdbCommands
    WorkMode.Normal -> null
}

internal fun WorkMode.admitsMonitor() = this == WorkMode.Root ||
    (this == WorkMode.Adb && AdbCommands.link.value.verified)

internal object RootCommands : Backend {
    internal fun findSu(): File? = (System.getenv("PATH").orEmpty().split(':').filter(String::isNotBlank) +
        listOf("/system/bin", "/system/xbin", "/sbin", "/debug_ramdisk"))
        .asSequence().distinct().map { File(it, "su") }.firstOrNull { it.isFile && it.canExecute() }

    fun hasSu(): Boolean = findSu() != null

    fun openMonitor(): RootMonitorSession? = openMonitor { }

    override fun openMonitor(report: (String) -> Unit): RootMonitorSession? {
        val suPath = findSu()?.absolutePath ?: "su"
        val process = runCatching { ProcessBuilder(suPath).start() }.getOrElse {
            report("启动 $suPath 失败：${it.javaClass.simpleName} ${it.message.orEmpty()}")
            return null
        }
        val shell = runCatching { Shell.Builder.create().setTimeout(8).build(process) }.getOrElse {
            report("libsu 握手失败：${it.javaClass.simpleName} ${it.message.orEmpty()}")
            process.destroyForcibly()
            return null
        }
        val session = RootMonitorSession(process, shell)
        val uid = session.read(MonitorRead.Identity)
        report("$suPath libsuRoot=${shell.isRoot} id -u exit=${uid.exitCode} stdout=${uid.output.trim()} error=${uid.error ?: "-"}")
        if (shell.isRoot && uid.success && uid.output.trim() == "0") return session
        session.close()
        return null
    }

    override suspend fun execute(command: ReadCommand): CommandResult =
        run(listOf("/system/bin/timeout", "5") + command.arguments)

    override suspend fun display(command: GuardCommand): CommandResult = withContext(Dispatchers.IO) {
        DisplayGuardTransport.arguments(command)?.let { run(it) }
            ?: CommandResult.failure("显示事务参数或看门狗资源无效")
    }

    suspend fun releaseLegacyRate(command: com.moqiu.monex.pulse.display.LegacyRateReleaseCommand? = null): CommandResult? {
        val args = if (command == null) listOf("read") else command.arguments() ?: return null
        val body = RootCommands::class.java.getResourceAsStream("/legacy-rate-release.sh")
            ?.bufferedReader()?.use { it.readText() } ?: return null
        return run(listOf("/system/bin/timeout", "-k", "1", "10", "/system/bin/sh", "-c", body, "monex-upgrade") + args)
    }

    // Only for an explicit notification tap during a verified monitoring session.
    override suspend fun collapseShade() =
        run(listOf("/system/bin/timeout", "2", "/system/bin/cmd", "statusbar", "collapse"))

    internal suspend fun refreshRatePolicy(arguments: List<String>): CommandResult =
        rateArguments(ExecutionIdentity.Su, arguments)?.let { run(it) }
            ?: CommandResult.failure("无效刷新率请求")

    private suspend fun run(arguments: List<String>) = withContext(Dispatchers.IO) {
        var process: Process? = null
        try {
            val started = ProcessBuilder(findSu()?.absolutePath ?: "su").start()
            process = started
            Shell.Builder.create().setTimeout(12).build(started).use { shell ->
                if (!shell.isRoot) return@withContext CommandResult.failure("su 未授予 UID 0")
                val result = shell.newJob()
                    .add(arguments.joinToString(" ", transform = DisplayGuardTransport::quote))
                    .to(arrayListOf(), arrayListOf())
                    .exec()
                val error = if (result.isSuccess) null else when (result.code) {
                    124, 137 -> "Root 命令超时"
                    else -> (result.err + result.out).joinToString("\n").take(4096).ifBlank { "Root 命令退出码 ${result.code}" }
                }
                CommandResult(result.code, result.out.joinToString("\n").take(4096), error)
            }
        } catch (_: Exception) {
            CommandResult.failure("Root 未授权、授权已失效或授权请求超时")
        } finally {
            process?.destroyForcibly()
        }
    }
}

internal fun runReadProcess(read: ReadCommand): CommandResult = runCommandProcess(read.arguments.asList(), 5)

private fun runCommandProcess(arguments: List<String>, timeoutSeconds: Long): CommandResult {
    var process: Process? = null
    return try {
        val started = ProcessBuilder(arguments).redirectErrorStream(true).start()
        process = started
        if (!started.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            CommandResult.failure("特权命令超时")
        } else {
            val output = started.inputStream.use { ByteArray(4096).let { buffer -> buffer.copyOf(it.read(buffer).coerceAtLeast(0)) } }.decodeToString().trim()
            val exit = started.exitValue()
            CommandResult(exit, output, if (exit == 0) null else output.ifBlank { "命令退出码 $exit" })
        }
    } catch (_: Exception) {
        CommandResult.failure("系统无法运行该特权命令")
    } finally {
        process?.destroyForcibly()
    }
}

// Only the command body is shared. Shizuku never enters RootCommands.run or invokes su.
internal fun rateArguments(owner: ExecutionIdentity, args: List<String>): List<String>? {
    val root = owner.root
    if (args != listOf("read")) {
        val count = if (root) 6 else 2
        if (args.size != 1 + 2 * count) return null
        if (root && args.first() !in listOf("apply", "restore") || !root && args.first() != "write") return null
        if (!args.drop(1).withIndex().all { (i, value) ->
                if (root && i % count == 5) value.matches(PHYSICAL_MODE) else value.matches(RATE_SETTING)
            }) return null
    }
    val path = if (root) "/refresh-rate-policy.sh" else "/adb-rate.sh"
    val body = Backend::class.java.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() } ?: return null
    val user = if (root) listOf((android.os.Process.myUid() / 100000).toString()) else emptyList()
    return listOf("/system/bin/timeout", "-k", "1", if (root) "25" else "11",
        "/system/bin/sh", "-c", body, "mopulse-rate") + user + args
}

internal val RATE_SETTING = Regex("null|default|-?[0-9]{1,5}([.][0-9]{1,8})?")
internal val PHYSICAL_MODE = Regex("[0-9]{1,10}@[0-9]{1,5}x[0-9]{1,5}@[0-9]{1,4}([.][0-9]{1,8})?")
