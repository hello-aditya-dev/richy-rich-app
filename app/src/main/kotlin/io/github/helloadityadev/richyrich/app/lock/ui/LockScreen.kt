package io.github.helloadityadev.richyrich.app.lock.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.lock.LockState
import io.github.helloadityadev.richyrich.app.lock.LockTimeout
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * The Track 2.2 lock screen — the app's privacy boundary, in the Richy
 * Rich design system (SCREEN_SPECIFICATIONS.md § 16; SECURITY_AND_PRIVACY
 * "App protection"). Appears over the shell whenever the lock is enabled
 * and the app is cold-started/backgrounded beyond the timeout.
 *
 * UX notes:
 * - The typed PIN lives in `rememberSaveable`: rotation-safe, but the
 *   field is always EMPTY on cold start (never pre-filled) — a locked
 *   session exposes no partial credential.
 * - Wrong attempts surface a calm consequence-first line ("N wrong
 *   tries; after 5 a short cooldown protects your ledger") — no alarm
 *   theatrics, per the design philosophy.
 * - During cooldown the submit action is disabled and announced.
 * - The biometric chip appears only when enrolment exists (checked by the
 *   caller with BiometricManager); TalkBack labels everything.
 */
@Composable
fun LockScreen(
    onUnlock: (pin: String) -> Unit,
    modifier: Modifier = Modifier,
    failedAttempts: Int = 0,
    cooldownRemainingMillis: Long = 0,
    biometricAvailable: Boolean = false,
    onBiometric: () -> Unit = {},
) {
    var pin by rememberSaveable { mutableStateOf("") }

    // A local echo of "wrong PIN" keeps the composer honest without
    // storing the failed candidate anywhere.
    var wrongFlash by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(failedAttempts) { wrongFlash = true }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = RRSpacing.Screen),
    ) {
        Column(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = stringResource(R.string.lock_title),
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.lock_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it.filter(Char::isDigit) },
                label = { Text(stringResource(R.string.lock_pin_label)) },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                    ),
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "PIN entry"
                        },
                isError = wrongFlash,
                supportingText = {
                    if (cooldownRemainingMillis > 0) {
                        Text(stringResource(R.string.lock_cooldown_active))
                    } else if (failedAttempts > 0) {
                        Text(stringResource(R.string.lock_wrong_pin, failedAttempts))
                    } else if (wrongFlash) {
                        Text(stringResource(R.string.lock_try_again))
                    }
                },
            )
            RRPrimaryButton(
                text = stringResource(R.string.lock_unlock),
                onClick = { onUnlock(pin) },
                modifier = Modifier.fillMaxWidth(),
                enabled = cooldownRemainingMillis == 0L,
            )
            if (biometricAvailable) {
                TextButton(onClick = onBiometric) {
                    Icon(
                        imageVector = Icons.Filled.LockOpen,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.lock_biometric),
                        modifier = Modifier.padding(start = RRSpacing.Sm),
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.lock_footer),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = RRSpacing.Xl),
        )
    }
}

/** Timeout choices shown on the security-setup surface. */
val LockTimeout.labelRes: Int
    get() =
        when (this) {
            LockTimeout.IMMEDIATE -> R.string.lock_timeout_immediate
            LockTimeout.ONE_MINUTE -> R.string.lock_timeout_1m
            LockTimeout.FIVE_MINUTES -> R.string.lock_timeout_5m
            LockTimeout.SESSION -> R.string.lock_timeout_session
        }
