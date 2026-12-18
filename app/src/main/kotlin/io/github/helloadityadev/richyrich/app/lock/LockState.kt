package io.github.helloadityadev.richyrich.app.lock

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The pure lock-state machine for Track 2.2 (SECURITY_ARCHITECTURE.md § 4,
 * SECURITY_AND_PRIVACY.md "App protection"). No Android imports — the
 * entire policy is unit-testable on the JVM.
 *
 * Contract:
 * - The app starts LOCKED whenever the lock is enabled (process death,
 *   cold start, task switch after the timeout — "locked by default").
 * - Wrong-PIN attempts escalate: a cooldown window locks out further
 *   attempts (5 attempts → 30 s, then doubling to a hard cap of 5 min;
 *   the countdown is derived from the epoch clock, so restarting the
 *   process does NOT clear it).
 * - Correct PIN or biometric success → UNLOCKED; locking again (timeout
 *   or manual) resets the attempt counter.
 * - The lock is a PRIVACY boundary, honestly documented as such — the
 *   data underneath is encrypted regardless (threat-model table row 1).
 */
data class LockState(
    val enabled: Boolean = false,
    val phase: Phase = Phase.Locked,
    val failedAttempts: Int = 0,
    /** Epoch millis until which attempts are rejected; 0 = none. */
    val lockedOutUntilMillis: Long = 0,
) {
    enum class Phase { Locked, Unlocked }
}

/**
 * The auto-lock timeout is configurable per SECURITY_AND_PRIVACY.md; the
 * choices (immediate / 1 min / 5 min / never-during-session) mirror the
 * settings surface rows. `Immediate` means lock on backgrounding.
 */
enum class LockTimeout(
    val label: String,
    val duration: Duration?,
) {
    IMMEDIATE("Immediately", Duration.ZERO),
    ONE_MINUTE("After 1 minute", 1.minutes),
    FIVE_MINUTES("After 5 minutes", 5.minutes),
    SESSION("Only when app restarts", null),
}

object LockPolicy {
    const val MAX_PIN_LENGTH = 12
    const val MIN_PIN_LENGTH = 4

    /** Escalation ladder: attempts threshold → cooldown. */
    private val COOLDOWN_LADDER =
        listOf(
            5 to 30.seconds,
            8 to 60.seconds,
            11 to 120.seconds,
            14 to 300.seconds,
        )

    fun cooldownFor(attempts: Int): Duration? =
        COOLDOWN_LADDER
            .lastOrNull { (threshold, _) -> attempts >= threshold }
            ?.second

    /** True while the locked-out window is still active at [nowMillis]. */
    fun isLockedOut(
        state: LockState,
        nowMillis: Long,
    ): Boolean = state.lockedOutUntilMillis > nowMillis
}

/** Pure transitions — the UI and persistence layers only dispatch these. */
object LockStateMachine {
    fun pinStored(state: LockState): LockState =
        state.copy(enabled = true, failedAttempts = 0, lockedOutUntilMillis = 0)

    fun lockDisabled(state: LockState) = LockState(enabled = false)

    fun unlockRequested(
        state: LockState,
        pinCorrect: Boolean,
        nowMillis: Long,
    ): LockState =
        if (pinCorrect) {
            state.copy(phase = LockState.Phase.Unlocked, failedAttempts = 0, lockedOutUntilMillis = 0)
        } else {
            val attempts = state.failedAttempts + 1
            val cooldown = LockPolicy.cooldownFor(attempts)
            state.copy(
                phase = LockState.Phase.Locked,
                failedAttempts = attempts,
                lockedOutUntilMillis =
                    cooldown?.let { nowMillis + it.inWholeMilliseconds } ?: state.lockedOutUntilMillis,
            )
        }

    fun biometricUnlocked(state: LockState): LockState =
        state.copy(phase = LockState.Phase.Unlocked, failedAttempts = 0, lockedOutUntilMillis = 0)

    /** Backgrounding/timeout: relock when enabled and the timeout says so. */
    fun relock(
        state: LockState,
        awaySinceMillis: Long,
        nowMillis: Long,
        timeout: LockTimeout,
    ): LockState {
        if (!state.enabled) return state
        val away = nowMillis - awaySinceMillis
        val mustRelock =
            when (timeout.duration) {
                null -> false

                // SESSION: only process restart locks
                Duration.ZERO -> true

                // IMMEDIATE: any backgrounding
                else -> away >= timeout.duration.inWholeMilliseconds
            }
        return if (mustRelock) state.copy(phase = LockState.Phase.Locked) else state
    }

    /** Fresh process / cold start: locked whenever the lock is on. */
    fun coldStart(state: LockState): LockState =
        if (state.enabled) state.copy(phase = LockState.Phase.Locked) else state
}
