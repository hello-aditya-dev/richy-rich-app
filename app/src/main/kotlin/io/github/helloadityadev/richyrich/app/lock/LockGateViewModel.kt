package io.github.helloadityadev.richyrich.app.lock

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * The runtime lock gate for Track 2.2: binds the pure [LockStateMachine]
 * to the persisted [PinVerifierStore] and exposes UI state. Hilt-injected
 * at the app level only (APPLICATION_STRUCTURE.md § DI).
 *
 * The gate's clock is injectable so the cooldown logic is testable
 * deterministically; in production it is the epoch clock, meaning the
 * lockout countdown survives process death (the deadline is persisted
 * with the [LockState]).
 */
@HiltViewModel
class LockGateViewModel
    @Inject
    constructor(
        private val store: PinVerifierStore,
        private val clock: () -> Long,
    ) : ViewModel() {
        private val _state =
            MutableStateFlow(
                LockStateMachine.coldStart(
                    LockState(enabled = store.isPinSet()),
                ),
            )
        val state: StateFlow<LockState> = _state.asStateFlow()

        val isLocked: Boolean
            get() = _state.value.enabled && _state.value.phase == LockState.Phase.Locked

        fun submitPin(pin: String) {
            val current = _state.value
            if (LockPolicy.isLockedOut(current, clock())) return // attempts rejected during lockout
            _state.value =
                LockStateMachine.unlockRequested(
                    current,
                    pinCorrect = store.verifyPin(pin),
                    nowMillis = clock(),
                )
        }

        fun onBiometricSuccess() {
            _state.value = LockStateMachine.biometricUnlocked(_state.value)
        }

        fun setPin(pin: String) {
            store.setPin(pin)
            _state.value = LockStateMachine.pinStored(_state.value)
        }

        fun disablePin() {
            store.clear()
            _state.value = LockStateMachine.lockDisabled(_state.value)
        }

        fun onBackgrounded() {
            _state.value = LockStateMachine.relock(_state.value, clock(), clock(), LockTimeout.IMMEDIATE)
        }

        fun onForegroundTimeout(
            awaySinceMillis: Long,
            timeout: LockTimeout,
        ) {
            _state.value = LockStateMachine.relock(_state.value, awaySinceMillis, clock(), timeout)
        }
    }
