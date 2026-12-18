package com.moqiu.monex.pulse.monitor

import org.junit.Assert.*
import org.junit.Test

class SmartRecordingTest {
    private val a = ForegroundApp("game.delta", "game.delta.Main", 1)
    private val b = ForegroundApp("game.king", "game.king.Main", 2)
    private val home = ForegroundApp("sys.home", "sys.home.Home", 3)
    private val settings = SmartSettings(true, setOf(a.packageName, b.packageName))
    private val idle = CaptureState()
    private val active = CaptureState(smart = true, pinned = a, session = "first", owner = "monitor")
    private val logic = SmartRecording()
    private val keep = SmartAction()
    private val finish = SmartAction(finish = true)

    @Test fun oneStartPerSessionAndSwitchIsAtomic() {
        assertEquals(keep, logic.decide(settings, idle, 0, home))
        assertEquals(SmartAction(start = a), logic.decide(settings, idle, 1, a))
        repeat(100) { assertEquals(keep, logic.decide(settings, active, it + 2L, a.copy(task = it))) }
        assertEquals(SmartAction(true, b), logic.decide(settings, active, 102, b))
        assertEquals(keep, logic.decide(settings, active.copy(session = "second", pinned = b), 103, b))
    }

    @Test fun delayCancelsAndRestartsFromNewExit() {
        assertEquals(keep, logic.decide(settings, active, 1000, home))
        assertEquals(keep, logic.decide(settings, active, 15999, a))
        assertEquals(keep, logic.decide(settings, active, 17000))
        assertEquals(keep, logic.decide(settings, active, 18000, home))
        assertEquals(keep, logic.decide(settings, active, 32999, home))
        assertEquals(finish, logic.decide(settings, active, 33000))
    }

    @Test fun lateReturnCreatesNewSessionEvenBeforeClockTick() {
        logic.decide(settings, active, 50, home)
        assertEquals(SmartAction(true, a), logic.decide(settings, active, 15050, a))
    }

    @Test fun interruptedSessionCannotExpireItsSuccessor() {
        logic.decide(settings, active, 0, home)
        val recovered = active.copy(session = "after-reconnect", owner = "new-monitor")
        assertEquals(keep, logic.decide(settings, recovered, 30000))
        assertEquals(keep, logic.decide(settings, recovered, 31000, a))
    }

    @Test fun manualIsNeverPreempted() {
        val manual = active.copy(smart = false)
        assertEquals(keep, logic.decide(settings, manual, 1, b))
        assertEquals(keep, logic.decide(settings.copy(enabled = false), manual, 20000, home))
    }

    @Test fun stopAndLimitSuppressUntilConfirmedExit() {
        val timed = active.copy(limitSeconds = 5, startedAt = 1000)
        assertFalse(timed.expired(5999))
        assertTrue(timed.expired(6000))
        logic.decide(settings, timed, 5999, a)
        logic.suppress(a.packageName)
        assertEquals(keep, logic.decide(settings, idle, 6000))
        assertEquals(keep, logic.decide(settings, idle, 10000, a))
        assertEquals(keep, logic.decide(settings, idle, 12000, home))
        assertEquals(SmartAction(start = a), logic.decide(settings, idle, 13000, a))
    }

    @Test fun processRestartKeepsSuppressionAndClearsItOnExit() {
        var saved: String? = null
        SmartRecording { saved = it }.suppress(a.packageName)
        val restored = SmartRecording(saved) { saved = it }
        assertEquals(keep, restored.decide(settings, idle, 1, a))
        assertEquals(SmartAction(start = b), restored.decide(settings, idle, 2, b))
        assertNull(saved)
    }

    @Test fun unlabelledWindowNeedsMatchingLayer() {
        val view = ForegroundSnapshot(a, "mCurrentFocus=Window{1 u0 GameWindow}", emptyList())
        assertNull(view.smartForeground("app.pulse"))
        assertNull(view.smartForeground("app.pulse", "SurfaceView[game.king/.Main]"))
        assertEquals(a, view.smartForeground("app.pulse", "SurfaceView[game.delta/.Main]"))
    }

    @Test fun disableAndRemovalFinishOnlySmart() {
        val off = settings.copy(enabled = false)
        assertEquals(finish, logic.decide(off, active, 1))
        assertEquals(keep, logic.decide(off, idle, 2, a))
        assertEquals(finish, logic.decide(settings.copy(packages = setOf(b.packageName)), active, 3))
    }

    @Test fun zeroDelayAndNoAutoSave() {
        assertEquals(finish, logic.decide(settings.copy(delaySeconds = 0), active, 0, home))
        val noSave = settings.copy(saveOnExit = false)
        assertEquals(keep, logic.decide(noSave, active, 50000, home))
        assertEquals(SmartAction(true, b), logic.decide(noSave, active, 50001, b))
    }

    @Test fun notificationFreeformAndUnknownAreNotExits() {
        val own = "app.pulse"
        fun view(title: String, vararg windows: String) = foregroundSnapshot(
            "mCurrentFocus=Window{1 u0 $title}\nmFocusedApp=ActivityRecord{1 u0 game.delta/.Main t1}",
            windows.toList(),
        )
        for (snapshot in listOf(
            view("NotificationShade"), view("com.android.systemui/.Panel"),
            view("app.chat/.Chat", "Window{2 u0 app.chat/.Chat} freeform"),
            view("game.king/.Main", "Window{3 u0 game.king/.Main} freeform"),
            view("sys.home/.Home").copy(focusKnown = false),
            view("sys.home/.Home").copy(windowsKnown = false),
        )) {
            assertNull(snapshot.smartForeground(own))
            assertEquals(keep, logic.decide(settings, active, 100, snapshot.smartForeground(own)))
            assertEquals(keep, logic.decide(settings, active, 30100))
        }
        assertEquals("sys.home", view("sys.home/.Home").smartForeground(own)?.packageName)
    }

    @Test fun delaySurvivesPanelsAndTaskChangesAndLimitStartsAtCreation() {
        val config = settings.copy(startDelaySeconds = 15, limitSeconds = 5)
        assertEquals(keep, logic.decide(config, idle, 100, a))
        for (title in listOf("NotificationShade", "chat.app/.Chat", "game.king/.Main")) {
            val view = foregroundSnapshot("mCurrentFocus=Window{1 u0 $title}", listOf("Window{2 u0 $title} freeform"))
            assertNull(view.smartForeground("app.pulse"))
            assertEquals(keep, logic.decide(config, idle, 10000, view.smartForeground("app.pulse")))
        }
        assertEquals(keep, logic.decide(config, idle, 15099, a))
        assertEquals(keep, logic.decide(config, idle, 15100))
        val rebuilt = a.copy(task = 9)
        assertEquals(SmartAction(start = rebuilt), logic.decide(config, idle, 15101, rebuilt))
        val capture = active.copy(startedAt = 15101, limitSeconds = config.limitSeconds)
        assertFalse(capture.expired(20100))
        assertTrue(capture.expired(20101))
    }

    @Test fun realExitRestartsEvenWithoutAutoSave() {
        val config = settings.copy(startDelaySeconds = 30, saveOnExit = false)
        assertEquals(keep, logic.decide(config, idle, 0, a))
        assertEquals(keep, logic.decide(config, idle, 29000, home))
        assertFalse(logic.waiting)
        assertEquals(keep, logic.decide(config, idle, 30000, a))
        assertEquals(keep, logic.decide(config, idle, 59999, a))
        assertEquals(SmartAction(start = a), logic.decide(config, idle, 60000, a))
    }

    @Test fun switchUsesOwnDelayFromEitherPendingOrActiveSession() {
        val config = settings.copy(startDelaySeconds = 60, appStartDelays = mapOf(b.packageName to 73L))
        assertEquals(keep, logic.decide(config, idle, 0, a))
        assertEquals(keep, logic.decide(config, idle, 59000, b))
        assertEquals(keep, logic.decide(config, idle, 131999, b))
        assertEquals(SmartAction(start = b), logic.decide(config, idle, 132000, b))
        assertEquals(finish, logic.decide(config, active.copy(pinned = b), 150000, a))
        assertEquals(keep, logic.decide(config, idle, 209999, a))
        assertEquals(SmartAction(start = a), logic.decide(config, idle, 210000, a))
        val immediate = config.copy(appStartDelays = mapOf(b.packageName to 0L))
        assertEquals(SmartAction(true, b), logic.decide(immediate, active, 210001, b))
    }

    @Test fun manualDisableAndRemovalDiscardCountdown() {
        val config = settings.copy(startDelaySeconds = 15)
        for ((change, state) in listOf(
            config to active.copy(smart = false),
            config.copy(enabled = false) to idle,
            config.copy(packages = setOf(b.packageName)) to idle,
        )) {
            assertEquals(keep, logic.decide(config, idle, 0, a))
            assertEquals(keep, logic.decide(change, state, 1000))
            assertFalse(logic.waiting)
            assertEquals(keep, logic.decide(config, idle, 15000, a))
            assertEquals(SmartAction(start = a), logic.decide(config, idle, 30000, a))
        }
    }
}
