package io.github.helloadityadev.richyrich.app.lock

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Track 2.2 gate-policy tests: the lockout guard the gate applies
 * (attempts rejected while locked out, even the correct PIN, until the
 * cooldown expires) and the store-level PIN contract semantics a fake
 * must honour so UI/instrumented tests stay honest.
 */
class LockGatePolicyTest {
    private class FakePinStore {
        var pin = "1234"
        var cleared = false

        fun isPinSet() = !cleared

        fun replacePin(next: String) {
            pin = next
        }

        fun verifyPin(candidate: String) = !cleared && candidate == pin

        fun clear() {
            cleared = true
        }
    }

    @Test
    fun `attempts during lockout are rejected by policy check`() {
        // The gate guard: while isLockedOut(state, now) the PIN submit
        // must be a no-op. Modelled directly on the pure state.
        var state = LockState(enabled = true)
        var now = 0L

        fun submit(correct: Boolean) {
            if (LockPolicy.isLockedOut(state, now)) return
            state = LockStateMachine.unlockRequested(state, correct, now)
        }
        repeat(5) { submit(false) }
        assertEquals(5, state.failedAttempts)
        // Now locked out: further submits (even the CORRECT pin) change nothing.
        submit(true)
        assertEquals(5, state.failedAttempts)
        assertEquals(LockState.Phase.Locked, state.phase)
        // After the cooldown expires, the correct pin works.
        now += 30_001
        submit(true)
        assertEquals(LockState.Phase.Unlocked, state.phase)
        assertEquals(0, state.failedAttempts)
    }

    @Test
    fun `fake store honours the pin contract`() {
        val store = FakePinStore()
        assertTrue(store.verifyPin("1234"))
        assertFalse(store.verifyPin("0000"))
        store.replacePin("9999")
        assertTrue(store.verifyPin("9999"))
        store.clear()
        assertFalse(store.verifyPin("9999"))
        assertFalse(store.isPinSet())
    }
}
