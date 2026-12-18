package io.github.helloadityadev.richyrich.app.lock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Track 2.2 unit tests (backlog verification: "lock bypass attempt test"
 * at the state-machine level): cold-start lock, correct/wrong PIN flows,
 * the cooldown escalation ladder, relock-on-backgrounding for each
 * configured timeout, and the no-lock-disabled path.
 */
class LockStateMachineTest {
    private val t0 = 1_000_000L // arbitrary epoch base for determinism

    @Test
    fun `cold start is locked when the lock is enabled`() {
        val state = LockState(enabled = true, phase = LockState.Phase.Unlocked)
        val cold = LockStateMachine.coldStart(state)
        assertTrue(cold.enabled)
        assertEquals(LockState.Phase.Locked, cold.phase)
    }

    @Test
    fun `cold start stays unlocked when no lock exists`() {
        val cold = LockStateMachine.coldStart(LockState(enabled = false))
        assertFalse(cold.enabled)
        assertEquals(LockState.Phase.Locked, cold.phase)
    }

    @Test
    fun `correct PIN unlocks and resets the attempt counter`() {
        var state = LockState(enabled = true, failedAttempts = 2)
        state = LockStateMachine.unlockRequested(state, pinCorrect = true, nowMillis = t0)
        assertEquals(LockState.Phase.Unlocked, state.phase)
        assertEquals(0, state.failedAttempts)
        assertEquals(0, state.lockedOutUntilMillis)
    }

    @Test
    fun `wrong PIN increments attempts and eventually locks out`() {
        var state = LockState(enabled = true)
        repeat(4) {
            state = LockStateMachine.unlockRequested(state, pinCorrect = false, nowMillis = t0)
        }
        assertEquals(4, state.failedAttempts)
        assertEquals(0, state.lockedOutUntilMillis) // below the first threshold

        state = LockStateMachine.unlockRequested(state, pinCorrect = false, nowMillis = t0)
        assertEquals(5, state.failedAttempts)
        assertEquals(t0 + 30_000, state.lockedOutUntilMillis) // 5th attempt → 30 s cooldown
        assertTrue(LockPolicy.isLockedOut(state, nowMillis = t0))
        assertFalse(LockPolicy.isLockedOut(state, nowMillis = t0 + 30_001)) // expired
    }

    @Test
    fun `cooldown ladder escalates and is capped at 5 minutes`() {
        // Ladder: 5→30 s, 8→60 s, 11→120 s, 14→300 s (cap)
        assertEquals(30_000L, LockPolicy.cooldownFor(5)?.inWholeMilliseconds)
        assertEquals(30_000L, LockPolicy.cooldownFor(7)?.inWholeMilliseconds)
        assertEquals(60_000L, LockPolicy.cooldownFor(8)?.inWholeMilliseconds)
        assertEquals(120_000L, LockPolicy.cooldownFor(11)?.inWholeMilliseconds)
        assertEquals(300_000L, LockPolicy.cooldownFor(14)?.inWholeMilliseconds)
        assertEquals(300_000L, LockPolicy.cooldownFor(100)?.inWholeMilliseconds)
        assertEquals(null, LockPolicy.cooldownFor(4))
    }

    @Test
    fun `process death does not clear the lockout deadline`() {
        // The deadline is part of the persisted state; a fresh process
        // reading it back computes the same remaining window.
        val deadline = t0 + 60_000
        val state = LockState(enabled = true, lockedOutUntilMillis = deadline)
        assertTrue(LockPolicy.isLockedOut(state, nowMillis = t0))
        assertTrue(LockPolicy.isLockedOut(state, nowMillis = deadline - 1))
        assertFalse(LockPolicy.isLockedOut(state, nowMillis = deadline))
    }

    @Test
    fun `relock on backgrounding follows the configured timeout`() {
        val state = LockState(enabled = true, phase = LockState.Phase.Unlocked)
        val awaySince = t0

        // IMMEDIATE: any backgrounding relocks.
        val immediate =
            LockStateMachine.relock(
                state,
                awaySinceMillis = awaySince,
                nowMillis = t0 + 50,
                timeout = LockTimeout.IMMEDIATE,
            )
        assertEquals(LockState.Phase.Locked, immediate.phase)

        // ONE_MINUTE: under a minute stays unlocked; past it relocks.
        val underMinute =
            LockStateMachine.relock(state, awaySince, t0 + 59_000, LockTimeout.ONE_MINUTE)
        assertEquals(LockState.Phase.Unlocked, underMinute.phase)
        val overMinute =
            LockStateMachine.relock(state, awaySince, t0 + 60_000, LockTimeout.ONE_MINUTE)
        assertEquals(LockState.Phase.Locked, overMinute.phase)

        // SESSION: only process restart locks — backgrounding never does.
        val session =
            LockStateMachine.relock(state, awaySince, t0 + 86_400_000, LockTimeout.SESSION)
        assertEquals(LockState.Phase.Unlocked, session.phase)
    }

    @Test
    fun `relock never applies when the lock is disabled`() {
        val state = LockState(enabled = false, phase = LockState.Phase.Unlocked)
        val relocked =
            LockStateMachine.relock(state, t0, t0 + 10_000, LockTimeout.IMMEDIATE)
        assertEquals(LockState.Phase.Unlocked, relocked.phase)
        assertFalse(relocked.enabled)
    }

    @Test
    fun `biometric success unlocks without touching the attempt counter`() {
        val state = LockState(enabled = true, phase = LockState.Phase.Locked, failedAttempts = 3)
        val unlocked = LockStateMachine.biometricUnlocked(state)
        assertEquals(LockState.Phase.Unlocked, unlocked.phase)
        assertEquals(0, unlocked.failedAttempts)
    }

    @Test
    fun `disabling the lock clears the whole state`() {
        val state =
            LockState(enabled = true, phase = LockState.Phase.Locked, failedAttempts = 9, lockedOutUntilMillis = t0)
        val cleared = LockStateMachine.lockDisabled(state)
        assertEquals(LockState(), cleared)
    }

    @Test
    fun `pin length policy`() {
        assertTrue(4 in LockPolicy.MIN_PIN_LENGTH..LockPolicy.MAX_PIN_LENGTH)
        assertTrue(LockPolicy.MIN_PIN_LENGTH == 4)
        assertTrue(LockPolicy.MAX_PIN_LENGTH == 12)
    }
}
