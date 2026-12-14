package com.moqiu.monex.pulse.permissions

import android.app.*
import android.content.*
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.preferences.PulsePreferences
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class Ports(val pair: Int? = null, val connect: Int? = null)

// Keep discovery running while the user is in Settings. Never connect to a discovered host.
@Suppress("DEPRECATION")
internal object LocalDiscovery {
    val ports = MutableStateFlow(Ports())
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    @Volatile private var epoch = 0

    fun stop(context: Context) {
        epoch++
        val manager = context.getSystemService(NsdManager::class.java)
        listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
        listeners.clear()
        ports.value = Ports()
    }

    fun scan(context: Context) {
        val app = context.applicationContext
        stop(app)
        val ticket = epoch
        val manager = app.getSystemService(NsdManager::class.java)
        handler.postDelayed({ if (ticket == epoch) stop(app) }, 120000)
        for (pairing in listOf(true, false)) {
            val type = if (pairing) "_adb-tls-pairing._tcp." else "_adb-tls-connect._tcp."
            val listener = object : NsdManager.DiscoveryListener {
                var active: String? = null
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onStartDiscoveryFailed(type: String, error: Int) {}
                override fun onStopDiscoveryFailed(type: String, error: Int) {}
                override fun onServiceLost(info: NsdServiceInfo) {
                    if (ticket == epoch && active == info.serviceName) {
                        ports.update { if (pairing) it.copy(pair = null) else it.copy(connect = null) }
                    }
                }
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (ticket != epoch) return
                    runCatching {
                        manager.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(service: NsdServiceInfo, error: Int) {
                                // Android 13 allows only one concurrent resolution.
                                if (error == NsdManager.FAILURE_ALREADY_ACTIVE) handler.postDelayed({
                                    if (ticket == epoch) onServiceFound(info)
                                }, 800)
                            }
                            override fun onServiceResolved(service: NsdServiceInfo) {
                                val host = service.host ?: return
                                if (ticket != epoch || service.port !in 1024..65535 ||
                                    !runCatching { NetworkInterface.getByInetAddress(host) != null }.getOrDefault(false)) return
                                active = info.serviceName
                                ports.update { if (pairing) it.copy(pair = service.port) else it.copy(connect = service.port) }
                            }
                        })
                    }
                }
            }
            listeners.add(listener)
            runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
        }
    }
}

class PairReply : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (AdbCommands.link.value.verified || intent.action != ACTION || PulsePreferences(context).state.value.mode != WorkMode.Adb) return
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("code")?.toString()?.trim().orEmpty()
        val found = LocalDiscovery.ports.value
        val pair = intent.getIntExtra("pair", 0).takeIf { it > 0 } ?: found.pair
        val port = intent.getIntExtra("port", 0).takeIf { it > 0 } ?: found.connect
        cancel(context)
        if (!code.matches(Regex("[0-9]{6}")) || pair == null || pair == port) {
            android.widget.Toast.makeText(context, "请返回 MoPulse 核对两种端口及六位配对码", 1).show()
            return
        }
        val result = goAsync()
        AdbCommands.start(pair, code, port) { result.finish() }
    }

    companion object {
        private const val ACTION = "com.moqiu.monex.pulse.PAIR"
        private const val ID = 52110
        fun cancel(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(ID)
            LocalDiscovery.stop(context)
        }
        fun show(context: Context, pair: Int?, port: Int?) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel("pair", "无线调试配对", NotificationManager.IMPORTANCE_DEFAULT))
            val request = PendingIntent.getBroadcast(context, ID,
                Intent(context, PairReply::class.java).setAction(ACTION)
                    .putExtra("pair", pair ?: 0).putExtra("port", port ?: 0),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT)
            val action = Notification.Action.Builder(null as android.graphics.drawable.Icon?, "输入配对码", request)
                .setAuthenticationRequired(true)
                .addRemoteInput(RemoteInput.Builder("code").setLabel("六位配对码").build()).build()
            manager.notify(ID, Notification.Builder(context, "pair")
                .setSmallIcon(R.drawable.ic_monitor_status).setContentTitle("MoPulse 无线调试")
                .setContentText("保持系统配对窗口打开，稍等片刻后回复六位配对码")
                .setVisibility(Notification.VISIBILITY_SECRET).setTimeoutAfter(120000).addAction(action).build())
        }
    }
}
