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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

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

internal object AdbCommands : Backend {
    val link = MutableStateFlow(Link())
    private val pool = Executors.newFixedThreadPool(6)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var client: Client? = null
    private var generation = 0L
    @Volatile private var watching = false

    private fun <T> bounded(seconds: Long, task: () -> T): T {
        val future = pool.submit<T> { task() }
        return try { future.get(seconds, TimeUnit.SECONDS) } finally { future.cancel(true) }
    }

    fun shizukuReady(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0
    }.getOrDefault(false)

    private var probe: Job? = null
    private val probeLock = Mutex()

    init {
        Shizuku.addBinderReceivedListenerSticky { if (watching) refreshShizuku() }
        Shizuku.addBinderDeadListener { invalidateShizuku("Shizuku 服务已断开") }
        Shizuku.addRequestPermissionResultListener { _, grant ->
            if (grant != 0) invalidateShizuku("Shizuku 未授权")
            else if (watching) refreshShizuku()
        }
    }

    @Synchronized fun watchShizuku(enabled: Boolean) {
        watching = enabled
        if (enabled) refreshShizuku()
        else probe?.cancel()
    }

    @Synchronized private fun invalidateShizuku(reason: String) {
        if (client != null || !watching) return
        probe?.cancel()
        if (!link.value.busy) link.value = Link(text = reason)
        refreshShizuku()
    }

    // Permission and binder presence alone never establish an execution identity.
    @Synchronized fun refreshShizuku() {
        if (client != null) return
        probe?.cancel()
        val ticket = generation
        if (!link.value.verified && !link.value.busy && shizukuReady())
            link.value = Link(text = "正在核对 Shizuku 身份", probing = true)
        probe = scope.launch {
            do {
                val binder = Shizuku.getBinder()
                val result = probeLock.withLock {
                    ensureActive()
                    if (binder == null || !shizukuReady()) null else runCatching {
                        bounded(6) { shizukuRun(ReadCommand.Identity.arguments.toList(), 80) }
                    }.getOrElse { CommandResult.failure("Shizuku 身份验证超时") }
                }
                val identity = result?.let { ExecutionIdentity.verify(Transport.Shizuku, it) }
                    ?.takeIf { it.uid == runCatching { Shizuku.getUid() }.getOrNull() && shizukuReady() }
                synchronized(this@AdbCommands) {
                    if (!isActive || ticket != generation || client != null) return@launch
                    when {
                        binder !== Shizuku.getBinder() -> return@launch refreshShizuku()
                        identity != null -> link.value = Link(identity)
                        link.value.busy -> Unit
                        result == null || result.error == "Shizuku 未授权" ->
                            link.value = Link(text = if (Shizuku.pingBinder()) "Shizuku 未授权" else "未连接")
                        else -> link.value = Link(text = result.error ?: "Shizuku 身份待复核", probing = true)
                    }
                }
                // A provider can arrive before the service finishes attaching our permission.
                if (!watching) return@launch
                delay(if (identity == null) 3000 else 15000)
            } while (isActive)
        }
    }

    private fun shizukuRun(args: List<String>, limit: Int): CommandResult {
        if (!shizukuReady()) return CommandResult.failure("Shizuku 未授权")
        return try {
            val command = args.joinToString(" ", transform = DisplayGuardTransport::quote)
            val method = Shizuku::class.java.getDeclaredMethod("newProcess",
                Array<String>::class.java, Array<String>::class.java, String::class.java)
                .apply { isAccessible = true }
            val process = method.invoke(null, arrayOf("/system/bin/sh", "-c", "$command 2>&1"), null, null) as Process
            val output = process.inputStream.bufferedReader().use { it.readText() }.take(limit)
            val code = process.waitFor()
            CommandResult(code, output.trim(), if (code == 0) null else output.trim().take(240).ifEmpty { "Shizuku 退出码 $code" })
        } catch (e: Exception) {
            if (generateSequence<Throwable>(e) { it.cause }.any { it is SecurityException })
                CommandResult.failure("Shizuku 未授权")
            else CommandResult.failure("Shizuku 命令失败")
        }
    }

    @Synchronized fun disconnect(reason: String = "连接已断开") {
        generation++
        val old = client
        client = null
        probe?.cancel()
        link.value = Link(text = reason)
        if (watching) refreshShizuku()
        if (old != null) scope.launch { runCatching { old.disconnect() } }
    }

    // Pairing and connecting are separate operations. Only a verified connection is published.
    suspend fun attempt(port: Int, code: String? = null, silent: Boolean = false): Boolean {
        require(port in 1024..65535 && (code == null || validPairCode(code)))
        val ticket = synchronized(this) {
            if (link.value.identity?.transport == Transport.Shizuku) return false
            // Silent wireless discovery must not cancel an in-flight Shizuku probe.
            if (silent) generation else ++generation
        }
        var next: Client? = null
        try {
            val candidate = withContext(Dispatchers.IO) {
                check(org.conscrypt.Conscrypt.isAvailable())
                val c = Client()
                next = c
                if (code != null) {
                    check(bounded(8) { c.pair(LOCAL, port, code) })
                } else {
                    check(bounded(10) { c.connect(LOCAL, port) })
                    ensureActive()
                    check(identity(c))
                }
                c
            }
            synchronized(this) {
                if (ticket != generation || link.value.identity?.transport == Transport.Shizuku) return false
                if (silent && shizukuReady()) {
                    refreshShizuku()
                    return false
                }
                if (code == null) {
                    val previous = client
                    client = candidate
                    if (previous != null) scope.launch { runCatching { previous.disconnect() } }
                    link.value = Link(ExecutionIdentity.Wireless)
                    heartbeat(candidate)
                }
            }
            return true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return false
        } catch (_: LinkageError) {
            return false
        } finally {
            next?.takeUnless { it === client }?.let { unused ->
                scope.launch { runCatching { unused.disconnect() } }
            }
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
        if (client === c) disconnect("连接已断开")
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
        if (c == null) {
            val owner = link.value.identity
            if (owner?.transport != Transport.Shizuku) return CommandResult.failure("Shizuku 身份待复核")
            val result = shizukuRun(args, limit)
            if (result.exitCode == 42 || result.error == "Shizuku 未授权")
                invalidateShizuku("Shizuku 身份待复核")
            else if (result.exitCode == -1) refreshShizuku()
            return if (owner == link.value.identity) result else CommandResult.failure("Shizuku 会话已变更")
        }
        if (c !== client) return CommandResult.failure("ADB 未连接")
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
        val c = client
        if (command.owner == null || command.owner != link.value.identity ||
            (c != null) != (command.owner == ExecutionIdentity.Wireless))
            return@withContext CommandResult.failure("显示事务的授权身份已改变")
        DisplayGuardTransport.arguments(command, adb = true)?.let { run(it, c = c) }
            ?: CommandResult.failure("拒绝无效显示参数")
    }
    override suspend fun collapseShade() = withContext(Dispatchers.IO) {
        run(listOf("/system/bin/timeout", "2", "/system/bin/cmd", "statusbar", "collapse"))
    }

    fun rate(owner: ExecutionIdentity, arguments: List<String>): CommandResult {
        val c = client
        if (owner != link.value.identity || (c != null) != (owner == ExecutionIdentity.Wireless))
            return CommandResult.failure("刷新率授权身份已改变")
        val args = rateArguments(owner, arguments) ?: return CommandResult.failure("无效刷新率请求")
        return run(args, c = c)
    }

    override fun openMonitor(report: (String) -> Unit): MonitorSession? {
        val c = client ?: run {
            val verified = link.value.identity ?: return null
            if (verified.transport != Transport.Shizuku || !shizukuReady()) return null
            return object : MonitorSession {
                override val owner = verified
                private var closed = false
                override fun isAlive() = !closed && owner == link.value.identity && shizukuReady()
                override fun close() { closed = true }
                override fun read(operation: MonitorRead, value: String): CommandResult {
                    val args = operation.arguments(value) ?: return CommandResult.failure("无效监测参数")
                    if (!isAlive()) return CommandResult.failure("Shizuku 会话已变更")
                    val checked = if (operation == MonitorRead.TimeStatsStart || operation == MonitorRead.TimeStatsStop)
                        listOf("/system/bin/sh", "-c", """[ "$(id -u)" = "${owner.uid}" ] || exit 42; exec "$@" """, "pulse") + args
                    else args
                    return run(checked, if (operation == MonitorRead.Trace) MAX_TRACE_BYTES * 2 else 200000, null)
                }
            }
        }
        if (!runCatching { identity(c) }.getOrDefault(false)) { lost(c); return null }
        return object : MonitorSession {
            override val owner = ExecutionIdentity.Wireless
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

internal fun CommandResult.isShellIdentity() = ExecutionIdentity.verify(Transport.Wireless, this) != null

internal fun shellRequest(args: List<String>, marker: String, trace: Boolean = false): ByteArray {
    require(marker.matches(Regex("MP[a-f0-9]{32}")))
    val command = args.joinToString(" ", transform = DisplayGuardTransport::quote)
    // Perfetto emits progress on stderr. Its framed Base64 payload must stay byte-exact.
    val stderr = if (trace) "2>/dev/null" else "2>&1"
    return ("$command </dev/null $stderr; printf '\\n$marker%d\\n' \"$?\"; exit\n").encodeToByteArray()
}
