package io.github.miuzarte.scrcpyforandroid.services.lockwake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlledLockTimerTest {
    @Test
    fun firesOnceAtDeadline() {
        val timer = ControlledLockTimer()
        timer.onControlScreenOff(nowMs = 1_000L)
        assertTrue(timer.isArmed())
        assertFalse(timer.takeDue(nowMs = 60_999L, sessionActive = true))
        assertTrue(timer.takeDue(nowMs = 61_000L, sessionActive = true))
        // 已清零: 再取不重复发
        assertFalse(timer.takeDue(nowMs = 61_000L, sessionActive = true))
        assertFalse(timer.takeDue(nowMs = 999_999L, sessionActive = true))
        assertFalse(timer.isArmed())
    }

    @Test
    fun awakeCancels() {
        val timer = ControlledLockTimer()
        timer.onControlScreenOff(nowMs = 0L)
        timer.onControlAwake()
        assertFalse(timer.isArmed())
        assertFalse(timer.takeDue(nowMs = 60_000L, sessionActive = true))
    }

    @Test
    fun sessionEndCancels() {
        val timer = ControlledLockTimer()
        timer.onControlScreenOff(nowMs = 0L)
        timer.onSessionEnded()
        assertFalse(timer.takeDue(nowMs = 60_000L, sessionActive = true))
    }

    @Test
    fun inactiveSessionNeverFiresAndDisarms() {
        val timer = ControlledLockTimer()
        timer.onControlScreenOff(nowMs = 0L)
        assertFalse(timer.takeDue(nowMs = 60_000L, sessionActive = false))
        assertFalse(timer.isArmed())
        // 会话恢复后也不会补发
        assertFalse(timer.takeDue(nowMs = 60_000L, sessionActive = true))
    }

    @Test
    fun repeatedScreenOffDoesNotExtendOrDuplicate() {
        val timer = ControlledLockTimer()
        assertTrue(timer.onControlScreenOff(nowMs = 0L))
        assertFalse(timer.onControlScreenOff(nowMs = 50_000L))
        assertTrue(timer.takeDue(nowMs = 60_000L, sessionActive = true))
        assertFalse(timer.takeDue(nowMs = 60_001L, sessionActive = true))
    }

    @Test
    fun rearmAfterWakeIsFreshEpisode() {
        val timer = ControlledLockTimer()
        timer.onControlScreenOff(nowMs = 0L)
        timer.onControlAwake()
        timer.onControlScreenOff(nowMs = 100_000L)
        assertFalse(timer.takeDue(nowMs = 159_999L, sessionActive = true))
        assertTrue(timer.takeDue(nowMs = 160_000L, sessionActive = true))
    }

    @Test
    fun neverArmedNeverFires() {
        val timer = ControlledLockTimer()
        assertFalse(timer.takeDue(nowMs = 10_000_000L, sessionActive = true))
    }
}
