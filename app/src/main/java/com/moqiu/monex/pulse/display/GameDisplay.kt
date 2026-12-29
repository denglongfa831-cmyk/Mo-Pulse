package com.moqiu.monex.pulse.display

import android.app.*
import android.content.*
import com.moqiu.monex.pulse.R
import com.moqiu.monex.pulse.device.readDefaultPanel
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.recording.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// One queue for entry, exit and recovery. Never cancel an in-flight system transaction.
internal object GameDisplay {
    private const val NOTICE = 3104
    private const val CHANNEL = "game_display"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private var revision = 0L
    val status = MutableStateFlow<String?>(null)

    fun recover(app: Context, session: DisplaySession, owner: ExecutionIdentity) {
        if (RatePolicy(app,owner,true).receipt || (0..1).any { session.controls.gameReceipt(owner,it) != null } ||
            GameProfiles.all.value[GameProfiles.active.value]?.display == true) {
            status.value = "正在检查恢复凭据"
            transition(app, GameProfiles.active.value, GameProfiles.all.value[GameProfiles.active.value])
        }
    }

    fun transition(app: Context, pkg: String?, profile: GameProfile?) {
        val version = ++revision
        if (profile?.display != true && status.value == null) return
        scope.launch {
            lock.withLock {
                if (revision != version) return@withLock
                try {
                    val session = DisplaySession.get(app)
                    val mode = session.preferences.state.value.mode
                    val owner = session.permissions.identity(mode)
                    if (owner == null) {
                        status.value = "等待原授权连接"
                        if (mode == WorkMode.Root && !session.permissions.state.value.checking)
                            session.permissions.authorize(mode)
                        return@withLock
                    }
                    val controls = session.controls
                    fun current() = revision == version && session.preferences.state.value.mode == mode &&
                        session.permissions.identity(mode) == owner
                    if (controls.state.value.busy || session.rates.state.value.writing) {
                        withTimeoutOrNull(30000) {
                            controls.state.first { !it.busy }
                            session.rates.state.first { !it.writing }
                        }
                    }
                    if (!current()) return@withLock
                    if (controls.state.value.busy || session.rates.state.value.writing) {
                        status.value = "显示操作进行中"
                        return@withLock
                    }
                    val policy = RatePolicy(app,owner,true)
                    suspend fun rate(hz: Float?): Boolean {
                        session.rates.gameWriting = true
                        try {
                            val error = withContext(Dispatchers.IO) { policy.change(hz, ::current) }
                            if (error != null) status.value = error
                            return error == null
                        } finally {
                            session.rates.gameWriting = false
                            session.rates.refresh()
                        }
                    }
                    status.value = "正在核对显示参数"
                    var ok = !policy.receipt || rate(null)
                    if (controls.state.value.recoveryRequired) {
                        controls.recover()
                        controls.state.first { !it.busy }
                    }
                    for (i in 0..1) {
                        val saved = controls.gameReceipt(owner,i) ?: continue
                        if (!current()) return@withLock
                        change(app,session,owner,i,saved.original,null,::current)
                        if (controls.gameReceipt(owner,i) != null) ok = false
                    }
                    if (!ok) {
                        status.value = "显示设置待恢复"
                        return@withLock
                    }
                    if (!current()) return@withLock
                    if (profile == null || !profile.display) {
                        status.value = null
                        return@withLock
                    }
                    val panel = readDefaultPanel(app)
                    val size = profile.size?.let { preset -> panel.size?.let(preset::size) }
                    val fields = listOf(size?.let { it.width.toString()+"x"+it.height },profile.dpi?.toString())
                    for ((i,target) in fields.withIndex()) {
                        if (target == null) continue
                        if (!current()) return@withLock
                        if (!change(app,session,owner,i,target,pkg,::current)) ok = false
                    }
                    if (current() && profile.hz != null && !rate(profile.hz)) ok = false
                    status.value = if (ok) "已核对游戏显示设置" else "部分设置未确认"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { status.value = "显示设置待核对" }
            }
        }
    }

    private suspend fun change(app: Context, session: DisplaySession, owner: ExecutionIdentity, index: Int,
                               target: String, pkg: String?, current: () -> Boolean): Boolean {
        val notice = app.getSystemService(NotificationManager::class.java)
        notice.createNotificationChannel(NotificationChannel(CHANNEL,"游戏显示确认",NotificationManager.IMPORTANCE_HIGH))
        if (!notice.areNotificationsEnabled() || notice.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val controls = session.controls
        val mode = session.preferences.state.value.mode
        controls.refresh(mode,true,0)
        if (withTimeoutOrNull(4000) { controls.state.first { it.capability.canChangeSize } } == null || !current()) return false
        controls.gameApply(owner,index,target,pkg)
        val token = controls.gameToken() ?: return false
        try {
            val result = controls.state.first { !it.busy || it.confirmation != null }
            val ask = result.confirmation
            if (ask != null && current()) {
                fun action(keep: Boolean, label: String): Notification.Action {
                    val intent = Intent(app,GameDecision::class.java).setAction(token).putExtra("keep",keep)
                    return Notification.Action.Builder(null as android.graphics.drawable.Icon?, label,
                        PendingIntent.getBroadcast(app,if (keep) 1 else 0,intent,PendingIntent.FLAG_IMMUTABLE)).build()
                }
                val text = ask.requested.joinToString { it.first+"  "+it.second }
                notice.notify(NOTICE,Notification.Builder(app,CHANNEL).setSmallIcon(R.drawable.ic_tile_replay)
                    .setContentTitle(if (pkg == null) "确认恢复显示设置" else "确认游戏显示设置")
                    .setContentText("$text · 15 秒内未确认将回退").setTimeoutAfter(15000)
                    .addAction(action(false,"回退")).addAction(action(true,"保留")).build())
            } else if (ask != null) controls.revert()
            controls.state.first { !it.busy }
            return !controls.state.value.recoveryRequired &&
                (if (pkg != null) controls.gameReceipt(owner,index)?.applied == target else controls.gameReceipt(owner,index) == null)
        } finally { notice.cancel(NOTICE) }
    }
}

class GameDecision : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val controls = DisplaySession.get(context).controls
        val ask = controls.state.value.confirmation ?: return
        if (intent.action != controls.gameToken() || android.os.SystemClock.elapsedRealtime() >= ask.deadline) return
        if (intent.getBooleanExtra("keep",false)) controls.confirm() else controls.revert()
    }
}
