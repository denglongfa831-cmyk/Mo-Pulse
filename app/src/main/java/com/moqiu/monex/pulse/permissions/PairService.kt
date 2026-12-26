package com.moqiu.monex.pulse.permissions

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ResultReceiver
import android.os.SystemClock
import android.widget.Toast
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.preferences.PulsePreferences
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal fun validPairCode(code: String) = code.length == 6 && code.all { it in '0'..'9' }

internal fun Context.canDiscover() = Build.VERSION.SDK_INT < 37 ||
    checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED

internal fun Context.canNotifyPair(): Boolean {
    val manager = requireNotNull(getSystemService(NotificationManager::class.java))
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel("pair")?.importance != NotificationManager.IMPORTANCE_NONE
}

// All session ownership and notification changes happen on the main thread.
internal object AdbSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var silent: Job? = null
    var service: PairService? = null
        private set

    fun reconnect(context: Context) {
        val app = context.applicationContext
        if (service != null || silent?.isActive == true || AdbCommands.link.value.verified ||
            AdbCommands.link.value.probing || !app.canDiscover() || PulsePreferences(app).state.value.mode != WorkMode.Adb) return
        val previous = AdbCommands.link.value
        silent = scope.launch {
            try {
                withTimeoutOrNull(35000) {
                    repeat(3) {
                        LocalDiscovery.scan(app)
                        val port = withTimeoutOrNull(6000) {
                            LocalDiscovery.ports.first { it.connectionPort() != null }.connectionPort()
                        } ?: return@repeat
                        val current = AdbCommands.link.value
                        if (current.verified || current.probing ||
                            !AdbCommands.link.compareAndSet(current, Link(busy = true, text = "连接中"))
                        ) return@withTimeoutOrNull
                        if (AdbCommands.attempt(port, silent = true)) return@withTimeoutOrNull
                        delay(2500)
                    }
                }
            } finally {
                if (service == null && currentCoroutineContext().isActive) {
                    LocalDiscovery.stop(app)
                    val current = AdbCommands.link.value
                    if (current.busy) AdbCommands.link.compareAndSet(current, previous)
                }
            }
        }
    }

    fun attach(owner: PairService) {
        silent?.cancel()
        service = owner
        LocalDiscovery.scan(owner)
    }

    fun release(owner: PairService) {
        if (service !== owner) return
        service = null
        LocalDiscovery.stop(owner)
    }

    fun cancel(context: Context) {
        silent?.cancel()
        service?.finish()
        LocalDiscovery.stop(context)
        AdbCommands.disconnect("未连接")
    }
}

class PairService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private var deadline: Job? = null
    private var reply: PendingIntent? = null
    private var pending: String? = null
    private var submittedAt = 0L

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ready = intent?.getParcelableExtra("ready", ResultReceiver::class.java)
        if (PulsePreferences(this).state.value.mode != WorkMode.Adb || !canDiscover() ||
            !canNotifyPair() || AdbCommands.link.value.verified) {
            ready?.send(0, null)
            if (AdbSession.service === this && !AdbCommands.link.value.verified)
                AdbCommands.link.value = Link(text = "连接已断开")
            finish()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            START -> {
                if (AdbSession.service !== this) {
                    val manager = requireNotNull(getSystemService(NotificationManager::class.java))
                    manager.createNotificationChannel(NotificationChannel("pair", "无线调试配对",
                        NotificationManager.IMPORTANCE_DEFAULT))
                    try {
                        startForeground(ID, notification(WAIT), if (Build.VERSION.SDK_INT >= 34)
                            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0)
                    } catch (_: RuntimeException) {
                        ready?.send(0, null)
                        finish()
                        return START_NOT_STICKY
                    }
                    AdbSession.attach(this)
                    deadline = scope.launch {
                        delay(150000)
                        if (!AdbCommands.link.value.verified) {
                            AdbCommands.link.value = Link(text = "连接已断开")
                            Toast.makeText(this@PairService, "连接超时，请重新开启无线调试", Toast.LENGTH_SHORT).show()
                        }
                        finish()
                    }
                    work = scope.launch { listen() }
                }
                ready?.send(1, null)
            }
            REPLY -> {
                if (AdbSession.service !== this) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (reply == null) return START_NOT_STICKY
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("code")?.toString()?.trim().orEmpty()
                if (!validPairCode(code)) {
                    show("配对失败", "请输入六位数字")
                } else {
                    pending = code
                    submittedAt = SystemClock.elapsedRealtime()
                    show("配对中", "正在查找配对设备", false)
                }
            }
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private suspend fun listen() {
        var scanned = SystemClock.elapsedRealtime()
        var retryAt = 0L
        var tried: Int? = null
        var pairedPort: Int? = null
        var failures = 0
        AdbCommands.link.value = Link(text = "等待配对")
        while (currentCoroutineContext().isActive) {
            if (AdbCommands.link.value.verified) { finish(); return }
            val now = SystemClock.elapsedRealtime()
            val ports = LocalDiscovery.ports.value
            val code = pending
            val pair = ports.pairingPort
            val connect = ports.connectionPort(pairedPort)
            if (code != null && now - submittedAt >= 25000) {
                pending = null
                show("配对失败", "请重新打开配对码窗口并回复")
            } else if (code != null && pair != null) {
                pending = null
                show("配对中", "正在配对", false)
                val ok = AdbCommands.attempt(pair, code)
                pairedPort = if (ok) pair else null
                if (ok) {
                    tried = null
                    failures = 0
                    show("连接中", "已配对，正在连接", false)
                } else {
                    show("配对失败", "请重新打开配对码窗口并回复")
                }
                LocalDiscovery.scan(this)
                scanned = SystemClock.elapsedRealtime()
                continue
            } else if (code == null && connect != null &&
                (connect != tried || now >= retryAt) && (tried == null || pairedPort != null || pair == null)) {
                tried = connect
                AdbCommands.link.value = Link(busy = true, text = "连接中")
                if (AdbCommands.attempt(connect)) {
                    Toast.makeText(this, "ADB 已连接", Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                failures++
                retryAt = SystemClock.elapsedRealtime() + if (failures < 3) 3000 else 15000
                if (pending == null) {
                    if (failures >= 3) pairedPort = null
                    if (pairedPort == null) show("等待配对", WAIT)
                    else show("连接中", "正在重试连接", false)
                }
            }
            if (now - scanned >= 12000) {
                if (pending == null && ports == Ports()) {
                    if (pairedPort == null) show("等待配对", "请开启无线调试，正在重试")
                    else show("连接中", "请保持无线调试开启，正在重试", false)
                }
                LocalDiscovery.scan(this)
                scanned = now
            }
            delay(300)
        }
    }

    private fun show(state: String, hint: String, allowReply: Boolean = true) {
        AdbCommands.link.value = Link(busy = !allowReply, text = state)
        requireNotNull(getSystemService(NotificationManager::class.java)).notify(ID, notification(hint, allowReply))
    }

    private fun notification(hint: String, allowReply: Boolean = true): Notification {
        val builder = Notification.Builder(this, "pair")
            .setSmallIcon(R.drawable.ic_monitor_status).setContentTitle("MoPulse 无线调试")
            .setContentText(hint).setOnlyAlertOnce(true).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(Notification.VISIBILITY_SECRET)
        if (allowReply) {
            val request = reply ?: PendingIntent.getService(this, ID,
                Intent(this, PairService::class.java).setAction(REPLY),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT).also { reply = it }
            builder.addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "输入配对码", request)
                .setAuthenticationRequired(true)
                .addRemoteInput(RemoteInput.Builder("code").setLabel("六位配对码").build()).build())
        } else {
            reply?.cancel()
            reply = null
        }
        return builder.build()
    }

    internal fun finish() {
        work?.cancel()
        deadline?.cancel()
        pending = null
        reply?.cancel()
        reply = null
        AdbSession.release(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int) {
        if (!AdbCommands.link.value.verified) AdbCommands.link.value = Link(text = "连接已断开")
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        if (AdbSession.service === this) {
            reply?.cancel()
            AdbSession.release(this)
            if (!AdbCommands.link.value.verified) AdbCommands.link.value = Link(text = "连接已断开")
        }
        super.onDestroy()
    }

    companion object {
        const val START = "com.moqiu.monex.pulse.START_PAIRING"
        private const val REPLY = "com.moqiu.monex.pulse.PAIR"
        private const val ID = 52110
        private const val WAIT = "在无线调试中打开配对码窗口，回复六位配对码"
    }
}
