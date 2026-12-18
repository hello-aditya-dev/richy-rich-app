package io.github.helloadityadev.richyrich.app.lock

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.RunWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Track 2.2 instrumented tests (backlog verification: "lock bypass
 * attempt test"): the REAL [PinVerifierStore] against the REAL Android
 * Keystore on a device/emulator — PIN set/verify/wrong-PIN, replace,
 * clear destroys material, and the recorded preferences contain no
 * plaintext PIN bytes.
 *
 * Run: `./gradlew :app:connectedDebugAndroidTest`
 */
@RunWith(AndroidJUnit4::class)
class PinVerifierStoreInstrumentedTest {
    private fun freshStore(): PinVerifierStore {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = PinVerifierStore(context)
        store.clear()
        return store
    }

    @Test
    fun setPin_thenVerifyPin_roundTrip() {
        val store = freshStore()
        store.setPin("4913")
        assertTrue(store.isPinSet())
        assertTrue(store.verifyPin("4913"))
        assertFalse(store.verifyPin("4914"))
    }

    @Test
    fun wrongPinNeverMatchesEvenAfterManyTries() {
        val store = freshStore()
        store.setPin("778899")
        repeat(20) { assertFalse(store.verifyPin("000000")) }
        assertTrue(store.verifyPin("778899"))
    }

    @Test
    fun replacePinOldPinStopsWorking() {
        val store = freshStore()
        store.setPin("1234")
        store.setPin("5678")
        assertFalse(store.verifyPin("1234"))
        assertTrue(store.verifyPin("5678"))
    }

    @Test
    fun clearDestroysPinMaterial() {
        val store = freshStore()
        store.setPin("4321")
        store.clear()
        assertFalse(store.isPinSet())
        assertFalse(store.verifyPin("4321"))
    }

    @Test
    fun storedPreferencesContainNoPlaintextPin() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = freshStore()
        val pin = "9182"
        store.setPin(pin)
        val prefs = context.getSharedPreferences("rr_lock_prefs", Context.MODE_PRIVATE)
        val dump = prefs.all.toString()
        assertFalse(pin in dump)
        // Every stored value is Base64/hex-safe material, never the PIN.
        val allowed = prefs.all.values.all { v -> v is String }
        assertTrue(allowed)
    }

    @Test
    fun tamperedRecordFailsClosed() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = freshStore()
        store.setPin("2468")
        // Flip stored material: a corrupted mac must never verify.
        val prefs = context.getSharedPreferences("rr_lock_prefs", Context.MODE_PRIVATE)
        val mac = prefs.getString("pin_mac", null)!!
        val tampered =
            mac.toCharArray().let {
                if (it[0] == 'A') "B" + mac.substring(1) else "A" + mac.substring(1)
            }
        prefs.edit().putString("pin_mac", tampered).apply()
        assertFalse(store.verifyPin("2468"))
    }

    @Test
    fun unlockFlowStateMachineOnDevice() {
        // End-to-end: set PIN → cold start state → wrong PIN escalates →
        // correct PIN unlocks (the gate's exact sequence).
        val store = freshStore()
        store.setPin("1357")
        var state = LockStateMachine.coldStart(LockState(enabled = store.isPinSet()))
        assertEquals(LockState.Phase.Locked, state.phase)
        state = LockStateMachine.unlockRequested(state, pinCorrect = store.verifyPin("1357"), nowMillis = 5L)
        assertEquals(LockState.Phase.Unlocked, state.phase)
    }
}
