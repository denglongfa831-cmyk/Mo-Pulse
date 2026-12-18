package com.moqiu.monex.pulse.monitor

internal data class SmartSettings(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val saveOnExit: Boolean = true,
    val delaySeconds: Long = 15,
    val limitSeconds: Long? = null,
    val startDelaySeconds: Long = 0,
    val appStartDelays: Map<String, Long> = emptyMap(),
) {
    fun startDelayFor(pkg: String) = appStartDelays[pkg] ?: startDelaySeconds
    val watching get() = enabled && packages.isNotEmpty()
}

internal data class SmartAction(val finish: Boolean = false, val start: ForegroundApp? = null)

/** Confined to CaptureRecorder's writer. A timer tick carries no new foreground evidence. */
internal class SmartRecording(
    initiallyBlocked: String? = null,
    private val persist: (String?) -> Unit = {},
) {
    private data class Countdown(val pkg: String, val since: Long)
    @Volatile private var countdown: Countdown? = null
    val waiting get() = countdown != null

    fun cancelStart() {
        countdown = null
    }

    private fun entering(settings: SmartSettings, app: ForegroundApp, now: Long, finish: Boolean): SmartAction {
        val pkg = app.packageName
        val since = countdown?.takeIf { it.pkg == pkg }?.since ?: now
        if (now - since < settings.startDelayFor(pkg) * 1000L) {
            if (countdown == null) countdown = Countdown(pkg, since)
            return SmartAction(finish)
        }
        cancelStart()
        return SmartAction(finish, app)
    }

    private var awaySince: Long? = null
    private var session: String? = null
    private var blocked: String? = initiallyBlocked
        set(value) {
            if (field == value) return
            field = value
            persist(value)
        }

    fun suppress(target: String) {
        if (awaySince == null) blocked = target
    }

    fun decide(
        settings: SmartSettings, current: CaptureState, now: Long, foreground: ForegroundApp? = null,
    ): SmartAction {
        if (session != current.session) {
            session = current.session
            awaySince = null
        }
        val pkg = foreground?.packageName
        if (pkg != null && pkg != blocked) blocked = null
        // A switch can finish the previous session before the new countdown expires.
        // Keep that countdown across the transition to idle, but never across a manual start.
        countdown?.let { pending ->
            if (current.active || !settings.watching || pending.pkg !in settings.packages ||
                (pkg != null && pkg != pending.pkg)) cancelStart()
        }
        if (current.active && !current.smart) return SmartAction()
        val target = current.target.takeIf { current.active }
        if (!settings.watching || target != null && target !in settings.packages) {
            awaySince = null
            return SmartAction(finish = current.active)
        }
        val next = foreground?.takeIf { pkg in settings.packages && pkg != blocked }
        // Unknown focus preserves elapsed time. Only a fresh positive observation can start a session.
        if (target == null) return next?.let { entering(settings, it, now, false) } ?: SmartAction()
        if (next != null && pkg != target) return entering(settings, next, now, true)
        if (pkg != null && pkg != target && awaySince == null) awaySince = now
        val due = settings.saveOnExit && awaySince?.let { now - it >= settings.delaySeconds * 1000 } == true
        if (due) return next?.let { entering(settings, it, now, true) } ?: SmartAction(finish = true)
        if (pkg == target) awaySince = null
        return SmartAction()
    }
}
