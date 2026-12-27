package com.moqiu.monex.pulse.monitor

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import com.moqiu.monex.pulse.BuildConfig
import com.moqiu.monex.pulse.permissions.CommandResult
import com.moqiu.monex.pulse.permissions.MonitorRead
import com.moqiu.monex.pulse.permissions.RootCommands
import java.time.Instant

internal object MonitorDiagnostics {
    private val entries = ArrayDeque<String>()
    private val lastEntries = mutableMapOf<String, Long>()
    private val disk = Any()
    private var revision = 0L
    private var savedRevision = 0L

    fun event(area: String, message: String, interval: Long = 0) = deferred(area, interval) { message }

    @Synchronized
    fun deferred(area: String, interval: Long, message: () -> String) {
        val now = elapsedMs()
        if (interval > 0 && now - (lastEntries[area] ?: -interval) < interval) return
        if (lastEntries.size >= 80) lastEntries.clear()
        lastEntries[area] = now
        if (entries.size >= 220) entries.removeFirst()
        entries.addLast("${Instant.now()} [+ ${now}ms] $area ${message().trim().take(4400)}")
        revision++
    }

    fun command(operation: MonitorRead, input: String, result: CommandResult, duration: Long) = deferred("cmd/${operation.name}", 6000) {
        val text = when (operation) {
            MonitorRead.Foreground, MonitorRead.Focus, MonitorRead.Layers, MonitorRead.Pids, MonitorRead.Identity ->
                " raw=${result.output.lineSequence().take(10).joinToString(" | ").take(900)}"
            else -> ""
        }
        "arg=$input exit=${result.exitCode} elapsed=${duration}ms " +
            "chars=${result.output.length} error=${result.error ?: "-"}$text"
    }

    private fun header() = "MoPulse ${BuildConfig.VERSION_NAME} · monitoring diagnostics\n" +
        "Android ${Build.VERSION.RELEASE} SDK ${Build.VERSION.SDK_INT} · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
        "Foreground packages, layer names and battery raw node values may appear below.\n"

    private fun file(context: Context) = AtomicFile(context.filesDir.resolve("monitor-diagnostics.txt"))

    fun checkpoint(context: Context) {
        synchronized(disk) {
            val (version, content) = synchronized(this) {
                if (revision == savedRevision) return
                revision to (header() + entries.joinToString("\n"))
            }
            val target = file(context)
            runCatching {
                val output = target.startWrite()
                try {
                    output.write(content.toByteArray())
                    target.finishWrite(output)
                    synchronized(this) { savedRevision = version }
                } catch (e: Exception) {
                    target.failWrite(output)
                    throw e
                }
            }
        }
    }


}

/** One verified channel for a sampling lane. */
internal class MonitorChannel(private var session: com.moqiu.monex.pulse.permissions.MonitorSession) : AutoCloseable {
    val owner get() = session.owner
    private var verifiedAt = elapsedMs()

    @Synchronized
    fun read(operation: MonitorRead, input: String = ""): CommandResult {
        val start = elapsedMs()
        if (!session.isAlive()) throw MonitorSessionLost("特权会话已退出")
        if (session is com.moqiu.monex.pulse.permissions.RootMonitorSession && start - verifiedAt >= 120_000) {
            session.close()
            session = RootCommands.openMonitor { MonitorDiagnostics.event("root/renew", it) }
                ?: throw MonitorSessionLost("Root 授权复验未通过")
            verifiedAt = elapsedMs()
        }
        val result = session.read(operation, input)
        MonitorDiagnostics.command(operation, input, result, elapsedMs() - start)
        if (!session.isAlive()) throw MonitorSessionLost("特权读取中断，退出码 ${result.exitCode}")
        return result
    }

    @Synchronized
    override fun close() = session.close()
}
