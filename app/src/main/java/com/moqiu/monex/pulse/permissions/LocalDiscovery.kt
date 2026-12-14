package com.moqiu.monex.pulse.permissions

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.NetworkInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class Ports(val pair: Int? = null, val connect: Int? = null) {
    val pairingPort get() = pair?.takeIf { it in 1024..65535 && it != connect }
    fun connectionPort(lastPair: Int? = null) =
        connect?.takeIf { it in 1024..65535 && it != pair && it != lastPair }
}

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
        listeners.forEach { runCatching { manager?.stopServiceDiscovery(it) } }
        listeners.clear()
        ports.value = Ports()
    }

    fun scan(context: Context) {
        val app = context.applicationContext
        stop(app)
        val ticket = epoch
        val manager = app.getSystemService(NsdManager::class.java) ?: return

        for (pairing in listOf(true, false)) {
            val type = if (pairing) "_adb-tls-pairing._tcp." else "_adb-tls-connect._tcp."
            val listener = object : NsdManager.DiscoveryListener {
                var active: String? = null
                val found = mutableSetOf<String>()
                override fun onDiscoveryStarted(type: String) {}
                override fun onDiscoveryStopped(type: String) {}
                override fun onStartDiscoveryFailed(type: String, error: Int) {}
                override fun onStopDiscoveryFailed(type: String, error: Int) {}
                override fun onServiceLost(info: NsdServiceInfo) {
                    found.remove(info.serviceName)
                    if (ticket == epoch && active == info.serviceName) {
                        ports.update { if (pairing) it.copy(pair = null) else it.copy(connect = null) }
                    }
                }
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (ticket != epoch) return
                    found.add(info.serviceName)
                    runCatching {
                        manager.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(service: NsdServiceInfo, error: Int) {
                                // Android 13 allows only one concurrent resolution.
                                if (error == NsdManager.FAILURE_ALREADY_ACTIVE) handler.postDelayed({
                                    if (ticket == epoch && info.serviceName in found) onServiceFound(info)
                                }, 800)
                            }
                            override fun onServiceResolved(service: NsdServiceInfo) {
                                val host = service.host ?: return
                                if (ticket != epoch || info.serviceName !in found || service.port !in 1024..65535 ||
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
