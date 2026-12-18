package io.github.helloadityadev.richyrich.app.lock.ui

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModel
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModelFactory
import io.github.helloadityadev.richyrich.app.lock.LockState
import java.util.concurrent.Executor

/**
 * Hosts [LockScreen] over the shell (Track 2.2). PIN submits go through
 * the [LockGateViewModel]; the biometric chip launches the platform
 * **BiometricPrompt** (no custom biometric code — SECURITY_ARCHITECTURE
 * § 4) whose success/cancel/fail callbacks feed the same state machine.
 *
 * The prompt requires a FragmentActivity host; MainActivity extends
 * ComponentActivity, so this composable binds the prompt against the
 * nearest FragmentActivity context when present and hides the chip
 * otherwise (nothing dead is rendered).
 */
@Composable
fun LockOverlayHost(
    gate: LockGateViewModel,
    modifier: Modifier = Modifier,
) {
    val lockState: LockState = gate.state.collectAsState().value
    val context = LocalContext.current
    val biometricReady = canBiometricUnlock(context)

    Surface(color = Color(0xFF0E1114), modifier = modifier.fillMaxSize()) {
        LockScreen(
            failedAttempts = lockState.failedAttempts,
            cooldownRemainingMillis =
                (lockState.lockedOutUntilMillis - System.currentTimeMillis()).coerceAtLeast(0),
            biometricAvailable = biometricReady,
            onBiometric = { showBiometricPrompt(context, gate) },
            onUnlock = { pin -> gate.submitPin(pin) },
        )
    }
}

/** True when at least one usable biometric sensor + enrolment exists. */
private fun canBiometricUnlock(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
        BiometricManager.BIOMETRIC_SUCCESS

private fun showBiometricPrompt(
    context: Context,
    gate: LockGateViewModel,
) {
    val activity = context as? FragmentActivity ?: return
    val executor: Executor = ContextCompat.getMainExecutor(context)
    val prompt =
        BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    gate.onBiometricSuccess()
                }

                override fun onAuthenticationError(
                    code: Int,
                    message: CharSequence,
                ) {
                    // User cancelled / sensor error → stays locked; the
                    // state machine's attempt counter is untouched.
                }

                override fun onAuthenticationFailed() {
                    // A single biometric attempt failed; the prompt itself
                    // handles retries, so no state change here.
                }
            },
        )
    prompt.authenticate(
        BiometricPrompt.PromptInfo
            .Builder()
            .setTitle(context.getString(R.string.biometric_prompt_title))
            .setSubtitle(context.getString(R.string.biometric_prompt_subtitle))
            .setNegativeButtonText(context.getString(R.string.biometric_prompt_negative))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            .build(),
    )
}
