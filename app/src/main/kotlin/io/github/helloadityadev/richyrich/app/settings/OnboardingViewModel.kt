package io.github.helloadityadev.richyrich.app.settings

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helloadityadev.richyrich.app.lock.PinStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/**
 * S-012 Sprint 1 — the guided first-run onboarding journey
 * (SCREEN_SPECIFICATIONS.md § 15/16): welcome → base currency (the only
 * required gate, F-006) → appearance → first account + opening balance →
 * PIN create/confirm → biometric offer (only when the platform genuinely
 * reports it) → auto-lock timeout → done.
 *
 * Persistence model: EVERY step writes its own completion marker into the
 * settings table the moment it commits (`onboarding.step`), so process
 * death, recreation or app restart resumes at the exact interrupted step —
 * the same key doubles as the resume cursor and the completion marker.
 * All financial/security actions delegate to the REAL services
 * (SettingsRepository, BookViewModel/BookService, PinVerifierStore,
 * LockGateViewModel); this ViewModel owns no accounting or crypto logic.
 *
 * The step AFTER the last completed one is where the journey resumes;
 * `STEP_DONE` means onboarding is finished and never replays
 * (MainActivity's pre-existing gate chain remains the enforcement).
 */
@HiltViewModel
class OnboardingViewModel
    @Inject
    constructor(
        private val settings: SettingsRepository,
        private val pinStore: PinStore,
    ) : ViewModel() {
        private val _state =
            MutableStateFlow(loadState())
        val state: StateFlow<OnboardingState> = _state.asStateFlow()

        /** Ordered journey steps; the stored index is the resume cursor. */
        enum class Step(
            val key: String,
        ) {
            WELCOME("welcome"),
            CURRENCY("currency"),
            APPEARANCE("appearance"),
            FIRST_ACCOUNT("first_account"),
            PIN("pin"),
            BIOMETRIC("biometric"),
            AUTO_LOCK("auto_lock"),
            DONE("done"),
            ;

            companion object {
                fun fromIndex(index: Int): Step = entries[index.coerceIn(0, entries.size - 1)]

                /** Index of the stored cursor value; unknown → WELCOME. */
                fun fromStored(value: String?): Step = entries.firstOrNull { it.key == value } ?: WELCOME
            }
        }

        data class OnboardingState(
            val step: Step = Step.WELCOME,
            val baseCurrencyChosen: Boolean = false,
            val theme: SettingsRepository.ThemeMode = SettingsRepository.ThemeMode.SYSTEM,
            /** PIN entry/confirmation fields — transient by design, never persisted. */
            val pinEntry: String = "",
            val pinConfirm: String = "",
            val pinMismatch: Boolean = false,
            val pinTooShort: Boolean = false,
            val pinSetComplete: Boolean = false,
            val biometricOffered: Boolean = false,
        )

        private fun loadState(): OnboardingState {
            val book = settings.state.value
            return OnboardingState(
                step = Step.fromStored(settings.settingValue(KEY_STEP)),
                baseCurrencyChosen = book.profile.baseCurrency != null,
                theme = book.theme,
                pinSetComplete = pinStore.isPinSet(),
            )
        }

        /** The persisted resume cursor (exposed for tests and MainActivity). */
        val isOnboardingComplete: Boolean
            get() = _state.value.step == Step.DONE

        fun goTo(step: Step) {
            persistStep(step)
            _state.value =
                _state.value.copy(
                    step = step,
                    pinEntry = "",
                    pinConfirm = "",
                    pinMismatch = false,
                    pinTooShort = false,
                )
        }

        /** Back is always available and never destroys completed work. */
        fun back() {
            val current = _state.value.step
            if (current == Step.WELCOME) return
            goTo(Step.fromIndex(current.ordinal - 1))
        }

        fun skipToNext() {
            val next = Step.fromIndex(_state.value.step.ordinal + 1)
            goTo(next)
        }

        fun chooseBaseCurrency(code: String) {
            if (settings.chooseBaseCurrency(code)) {
                _state.value = _state.value.copy(baseCurrencyChosen = true)
                goTo(Step.APPEARANCE)
            }
        }

        fun setTheme(mode: SettingsRepository.ThemeMode) {
            settings.setTheme(mode)
            _state.value = _state.value.copy(theme = mode)
        }

        fun onPinEntryChange(value: String) {
            _state.value = _state.value.copy(pinEntry = value, pinMismatch = false, pinTooShort = false)
        }

        fun onPinConfirmChange(value: String) {
            _state.value = _state.value.copy(pinConfirm = value, pinMismatch = false)
        }

        /**
         * Validates length per LockPolicy then routes through the REAL
         * [PinVerifierStore.setPin] (Keystore-wrapped, no plaintext). The
         * raw PIN lives only in this transient state and is never written
         * to preferences, DB, logs or SavedState.
         */
        fun submitPin(onPinStored: (String) -> Unit) {
            val s = _state.value
            if (s.pinEntry.length < MIN_PIN) {
                _state.value = s.copy(pinTooShort = true)
                return
            }
            if (s.pinEntry != s.pinConfirm) {
                _state.value = s.copy(pinMismatch = true)
                return
            }
            onPinStored(s.pinEntry)
            _state.value =
                _state.value.copy(
                    pinEntry = "",
                    pinConfirm = "",
                    pinMismatch = false,
                    pinTooShort = false,
                    pinSetComplete = true,
                )
            goTo(Step.BIOMETRIC)
        }

        /** User declined biometrics (or none available): move on, PIN stays. */
        fun declineBiometric() {
            _state.value = _state.value.copy(biometricOffered = true)
            goTo(Step.AUTO_LOCK)
        }

        fun biometricEnrolled() {
            _state.value = _state.value.copy(biometricOffered = true)
            goTo(Step.AUTO_LOCK)
        }

        fun selectAutoLockMinutes(minutes: Int) {
            settings.setLockTimeoutMinutes(minutes)
        }

        fun completeOnboarding() {
            goTo(Step.DONE)
        }

        private fun persistStep(step: Step) {
            settings.setOnboardingStep(step.key)
        }

        companion object {
            const val KEY_STEP = "onboarding.step"
            const val MIN_PIN = 4
        }
    }
