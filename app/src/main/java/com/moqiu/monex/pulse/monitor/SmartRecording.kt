package com.moqiu.monex.pulse.monitor

internal data class SmartSettings(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val saveOnExit: Boolean = true,
    val delaySeconds: Long = 15,
    val limitSeconds: Long? = null,
) {
    val watching get() = enabled && packages.isNotEmpty()
}

internal data class SmartAction(val finish: Boolean = false, val start: ForegroundApp? = null)

/** Confined to CaptureRecorder's writer. A timer tick carries no new foreground evidence. */
internal class SmartRecording(
    initiallyBlocked: String? = null,
    private val persist: (String?) -> Unit = {},
) {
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
        if (current.active && !current.smart) return SmartAction()
        val target = current.target.takeIf { current.active }
        if (!settings.watching || target != null && target !in settings.packages) {
            awaySince = null
            return SmartAction(finish = current.active)
        }
        val next = foreground?.takeIf { pkg in settings.packages && pkg != blocked }
        if (target == null) return SmartAction(start = next)
        if (next != null && pkg != target) return SmartAction(true, next)
        if (pkg != null && pkg != target && awaySince == null) awaySince = now
        val due = settings.saveOnExit && awaySince?.let { now - it >= settings.delaySeconds * 1000 } == true
        if (due) return SmartAction(true, next)
        if (pkg == target) awaySince = null
        return SmartAction()
    }
}
