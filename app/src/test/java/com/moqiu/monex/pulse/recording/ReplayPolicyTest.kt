package com.moqiu.monex.pulse.recording

import com.moqiu.monex.pulse.tiles.replayTile
import org.junit.Assert.*
import org.junit.Test

class ReplayPolicyTest {
    @Test fun autoIsOptInAndAcceptsOnlySelectedPackages() {
        val manual = ReplayConfig()
        assertFalse(manual.watching)
        assertTrue(manual.accepts("racer", true))
        assertFalse(manual.accepts("chat", false))
        val enabled = ReplayConfig(true, setOf("racer", "other"))
        assertTrue(enabled.watching)
        assertTrue(enabled.accepts("other", false))
        assertFalse(enabled.accepts("another", true))
        assertFalse(enabled.copy(games = emptySet()).watching)
    }

    @Test fun transientFocusCannotLaunchConsent() {
        val policy = ReplayPolicy()
        assertFalse(policy.observe("game", 0, false))
        assertFalse(policy.observe(null, 500, true))
        assertFalse(policy.observe("game", 900, false))
        assertFalse(policy.observe("game", 1799, false))
        assertTrue(policy.observe("game", 1800, false))
    }

    @Test fun rejectionSurvivesShadeLockAndBriefAppSwitch() {
        val policy = ReplayPolicy()
        assertTrue(policy.request("game"))
        for (time in listOf(0L, 9000, 62000)) {
            policy.observe(null, time, true)
            assertFalse(policy.request("game"))
        }
        policy.observe(null, 63000, false)
        policy.observe(null, 92000, false)
        policy.observe("game", 92100, false)
        assertFalse(policy.request("game"))
        policy.observe(null, 93000, false)
        policy.observe(null, 123000, false)
        assertTrue(policy.request("game"))
    }

    @Test fun exitDoesNotExtendDeadlineAndReturnKeepsSameBuffer() {
        val p = ReplayPolicy()
        assertFalse(p.resume("game"))
        p.pause(1200)
        p.pause(25000)
        assertFalse(p.expired(31199))
        assertFalse(p.resume("game"))
        assertFalse(p.expired(31200))
        p.pause(42000)
        assertTrue(p.expired(72000))
        p.release()
        assertNull(p.owner)
        assertNull(p.deadline)
    }

    @Test fun differentGameRequiresFreshBufferBeforeFirstFrame() {
        val p = ReplayPolicy()
        p.resume("first")
        p.pause(4000)
        assertTrue(p.resume("second"))
        assertFalse(p.expired(40000))
        assertFalse(p.request("second"))
        assertTrue(p.resume("first"))
    }

    @Test fun tileUsesSessionPresetAndVerifiedSaveDuration() {
        assertEquals("已关闭", replayTile(false, false, 0, 30, null).subtitle)
        assertEquals("等待游戏", replayTile(true, false, 0, 30, null).subtitle)
        assertEquals("已缓冲9秒", replayTile(true, true, 9_123_000, 30, null).subtitle)
        assertEquals("保存回放", replayTile(true, false, 9_123_000, 30, null).label)
        for ((limit, label) in listOf(15L to "15秒", 30L to "30秒", 60L to "1分钟", 120L to "2分钟"))
            assertEquals("最近$label", replayTile(true, true, limit * 1_000_000, limit, null).subtitle)
        val saved = replayTile(true, true, 40_000_000, 60, 35280)
        assertEquals("已保存 ✓", saved.label)
        assertEquals("00:35", saved.subtitle)
    }

    @Test fun libraryUnderstandsOldAndNewFilenamesOnly() {
        val time = 1798438168210L
        assertEquals(time to null, replayIdentity("MoPulse_Replay_$time.mp4"))
        assertEquals(time to "games.a_b", replayIdentity("MoPulse_Replay_${time}_games.a_b.mp4"))
        for (file in listOf("MoPulse_$time.mp4", "MoPulse_Screen_$time.mp4", "Replay_$time.mp4",
            "MoPulse_Replay_$time.mp4.bak", "MoPulse_Replay_123.mp4", "camera.mp4"))
            assertNull(replayIdentity(file))
    }
}
