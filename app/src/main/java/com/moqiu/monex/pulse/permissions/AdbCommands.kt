package com.moqiu.monex.pulse.permissions

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

private const val LOCAL = "127.0.0.1"
private const val KEY = "mopulse.adb.identity.v1"

private class Client : AbsAdbConnectionManager() {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    init {
        if (!store.containsAlias(KEY)) {
            KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048)
                    .setDigests("NONE", "SHA-1", "SHA-256", "SHA-384", "SHA-512")
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setSignaturePaddings("PKCS1", "PSS").build())
                generateKeyPair()
            }
        }
        setApi(Build.VERSION.SDK_INT)
        setTimeout(7, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }
    override fun getPrivateKey() = store.getKey(KEY, null) as java.security.PrivateKey
    override fun getCertificate() = store.getCertificate(KEY)
    override fun getDeviceName() = "MoPulse"
}

internal data class Link(val verified: Boolean = false, val busy: Boolean = false,
    val text: String = "请开启无线调试并配对，已配对可直接连接")

internal object AdbCommands : Backend {
    val link = MutableStateFlow(Link())
    private val pool = Executors.newFixedThreadPool(6)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var client: Client? = null
    private var generation = 0L

    private fun <T> bounded(seconds: Long, task: () -> T): T {
        val future = pool.submit<T> { task() }
        return try { future.get(seconds, TimeUnit.SECONDS) } finally { future.cancel(true) }
    }

    @Synchronized fun disconnect(reason: String = "已断开，可使用当前连接端口重连") {
        generation++
        val old = client
        client = null
        link.value = Link(text = reason)
        if (old != null) scope.launch { runCatching { old.disconnect() } }
    }

    @Synchronized fun start(pairPort: Int?, code: String?, port: Int?, finished: () -> Unit = {}) {
        if (link.value.busy || (code == null && port == null) ||
            (code != null && (!code.matches(Regex("[0-9]{6}")) || pairPort == null)) ||
            listOfNotNull(pairPort, port).any { it !in 1024..65535 } ||
            (port != null && port == pairPort)) {
            finished()
            return
        }
        disconnect()
        val ticket = generation
        link.value = Link(busy = true, text = if (code == null) "正在验证 ADB" else "正在配对")
        scope.launch {
            var paired = false
            var next: Client? = null
            try {
                check(org.conscrypt.Conscrypt.isAvailable())
                val c = Client()
                next = c
                if (code != null) {
                    check(bounded(8) { c.pair(LOCAL, requireNotNull(pairPort), code) })
                    paired = true
                }
                if (port != null) {
                    check(bounded(10) { c.connect(LOCAL, port) })
                    check(identity(c))
                }
                synchronized(this@AdbCommands) {
                    if (ticket == generation) {
                        if (port == null) link.value = Link(text = "已配对，请输入无线调试主页的连接端口")
                        else {
                            client = c
                            link.value = Link(true, text = "ADB 已验证 · Shell UID 2000")
                        }
                    }
                }
            } catch (_: Exception) {
                synchronized(this@AdbCommands) {
                    if (ticket == generation) disconnect(if (code != null && !paired)
                        "配对失败或超时，请重新打开配对码窗口并核对端口"
                    else "未验证 UID 2000，请开启无线调试、更新连接端口或重新配对")
                }
            } catch (_: LinkageError) {
                synchronized(this@AdbCommands) {
                    if (ticket == generation) disconnect("设备无法加载配对库")
                }
            } finally {
                finished()
                if (client !== next) runCatching { next?.disconnect() }
            }
            next?.let(::heartbeat)
        }
    }

    private fun heartbeat(c: Client) {
        scope.launch {
            while (client === c) {
                delay(15000)
                if (client === c && !runCatching { identity(c) }.getOrDefault(false)) lost(c)
            }
        }
    }

    @Synchronized private fun lost(c: Client) {
        if (client === c) disconnect("ADB 连接中断，请开启无线调试并重新连接")
    }
    private fun identity(c: Client) = raw(c, ReadCommand.Identity.arguments.toList(), 80).let {
        it.isShellIdentity()
    }

    // exec: is a raw stream without PTY translation. A unique trailer also detects truncated output.
    private fun raw(c: Client, args: List<String>, limit: Int, trace: Boolean = false): CommandResult = bounded(14) {
        val marker = "MP" + UUID.randomUUID().toString().replace("-", "")
        // libadb 3.1.1 sizes OPEN packets by UTF-16 length. Send UTF-8 (including
        // Chinese guard messages and layer names) only as raw WRTE payloads.
        val payload = shellRequest(args, marker, trace)
        c.openStream("exec:/system/bin/sh -s").use { stream ->
            stream.write(payload, 0, payload.size)
            val data = ByteArrayOutputStream()
            val bytes = ByteArray(16384)
            while (data.size() <= limit + 128) {
                val n = stream.read(bytes, 0, bytes.size)
                check(n > 0)
                data.write(bytes, 0, n)
                if (bytes[n - 1] != 10.toByte()) continue
                val text = data.toString("UTF-8").trimEnd()
                val status = text.substringAfterLast("\n$marker", "").toIntOrNull() ?: continue
                val body = text.substringBeforeLast("\n$marker").trimEnd()
                val denied = body.lineSequence().firstOrNull {
                    it.contains("Permission Denial", true) || it.contains("Permission denied", true) ||
                        it.contains("SecurityException") || it.contains("DUMP TIMEOUT") || it.startsWith("Can't find service")
                }
                return@bounded CommandResult(status, body, when {
                    status != 0 -> body.take(240).ifEmpty { "ADB 退出码 $status" }
                    denied != null -> denied.take(240)
                    else -> null
                })
            }
            CommandResult.failure("ADB 输出超过上限")
        }
    }

    private fun run(args: List<String>, limit: Int = 4096, c: Client? = client, trace: Boolean = false): CommandResult {
        if (c == null || c !== client) return CommandResult.failure("ADB 未连接")
        return try {
            val result = raw(c, args, limit, trace)
            if (client === c) result else CommandResult.failure("ADB 会话已变更")
        } catch (_: Exception) {
            lost(c)
            CommandResult.failure("ADB 已断开或命令超时")
        }
    }

    override suspend fun execute(command: ReadCommand) = withContext(Dispatchers.IO) {
        run(listOf("/system/bin/timeout", "5") + command.arguments)
    }
    override suspend fun display(command: GuardCommand) = withContext(Dispatchers.IO) {
        DisplayGuardTransport.arguments(command, adb = true)?.let { run(it) }
            ?: CommandResult.failure("拒绝无效显示参数")
    }
    override suspend fun collapseShade() = withContext(Dispatchers.IO) {
        run(listOf("/system/bin/timeout", "2", "/system/bin/cmd", "statusbar", "collapse"))
    }

    fun rate(values: List<String>): CommandResult {
        val args = if (values.isEmpty()) listOf("read") else {
            if (values.size != 4 || values.any { !it.matches(Regex("""null|[0-9]{1,4}([.][0-9]{1,6})?""")) })
                return CommandResult.failure("无效刷新率参数")
            listOf("write") + values
        }
        val body = javaClass.getResourceAsStream("/adb-rate.sh")?.bufferedReader()?.use { it.readText() }
            ?: return CommandResult.failure("ADB 策略资源不可用")
        return run(listOf("/system/bin/timeout", "11", "/system/bin/sh", "-c", body, "adb-rate") + args)
    }

    override fun openMonitor(report: (String) -> Unit): MonitorSession? {
        val c = client ?: return null
        if (!runCatching { identity(c) }.getOrDefault(false)) { lost(c); return null }
        return object : MonitorSession {
            private var closed = false
            override fun isAlive() = !closed && client === c
            override fun close() { closed = true }
            override fun read(operation: MonitorRead, value: String): CommandResult {
                val args = operation.arguments(value) ?: return CommandResult.failure("无效监测参数")
                return run(args, if (operation == MonitorRead.Trace) MAX_TRACE_BYTES * 2 else 200000, c, operation == MonitorRead.Trace)
            }
        }
    }
}

internal fun CommandResult.isShellIdentity() = success && output.trim() == "2000"

internal fun shellRequest(args: List<String>, marker: String, trace: Boolean = false): ByteArray {
    require(marker.matches(Regex("MP[a-f0-9]{32}")))
    val command = args.joinToString(" ", transform = DisplayGuardTransport::quote)
    // Perfetto emits progress on stderr. Its framed Base64 payload must stay byte-exact.
    val stderr = if (trace) "2>/dev/null" else "2>&1"
    return ("$command </dev/null $stderr; printf '\\n$marker%d\\n' \"$?\"; exit\n").encodeToByteArray()
}
