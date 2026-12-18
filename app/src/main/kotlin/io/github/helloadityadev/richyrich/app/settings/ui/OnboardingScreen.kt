package io.github.helloadityadev.richyrich.app.settings.ui

import androidx.biometric.BiometricManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModel
import io.github.helloadityadev.richyrich.app.settings.OnboardingViewModel
import io.github.helloadityadev.richyrich.app.settings.OnboardingViewModel.Step
import io.github.helloadityadev.richyrich.app.settings.SettingsRepository
import io.github.helloadityadev.richyrich.app.settings.SettingsViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies

/**
 * S-012 Sprint 1 — the guided onboarding journey (SCREEN_SPECIFICATIONS
 * § 15/16). One composable per step, driven by [OnboardingViewModel]'s
 * persisted resume cursor: process death / recreation / restart resumes
 * at the exact interrupted step. Every step delegates to the real
 * services; back is always available and never destroys completed work;
 * only the base-currency step is a required gate.
 *
 * The journey runs inside the app's normal theme so the appearance step's
 * live preview acts on the real setting.
 */
@Composable
fun OnboardingScreen(
    onboardingViewModel: OnboardingViewModel,
    settingsViewModel: SettingsViewModel,
    bookViewModel: BookViewModel,
    lockGateViewModel: LockGateViewModel,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by onboardingViewModel.state.collectAsState()

    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(RRSpacing.Xl),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Lg),
        ) {
            StepHeader(step = state.step)
            when (state.step) {
                Step.WELCOME -> WelcomeStep(onboardingViewModel)
                Step.CURRENCY -> CurrencyStep(onboardingViewModel, state)
                Step.APPEARANCE -> AppearanceStep(onboardingViewModel, state)
                Step.FIRST_ACCOUNT -> FirstAccountStep(bookViewModel, onboardingViewModel)
                Step.PIN -> PinStep(onboardingViewModel, state, lockGateViewModel)
                Step.BIOMETRIC -> BiometricStep(onboardingViewModel)
                Step.AUTO_LOCK -> AutoLockStep(onboardingViewModel, settingsViewModel)
                Step.DONE -> LaunchedFinish(onFinished)
            }
        }
    }
}

@Composable
private fun StepHeader(step: Step) {
    Text(
        text =
            stringResource(
                R.string.onboarding_step_title,
                step.ordinal + 1,
                Step.entries.size,
            ),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WelcomeStep(vm: OnboardingViewModel) {
    Text(
        text = stringResource(R.string.welcome_title),
        style = MaterialTheme.typography.displayLarge,
        fontWeight = FontWeight.Bold,
    )
    Text(
        text = stringResource(R.string.welcome_privacy_promise),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(
        onClick = { vm.skipToNext() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.onboarding_continue))
    }
}

@Composable
private fun CurrencyStep(
    vm: OnboardingViewModel,
    state: OnboardingViewModel.OnboardingState,
) {
    Text(
        text = stringResource(R.string.welcome_base_currency_lede),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
        ) {
            Currencies.all.forEach { currency ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                role = androidx.compose.ui.semantics.Role.RadioButton,
                            ) { vm.chooseBaseCurrency(currency.code) }
                            .padding(vertical = RRSpacing.Md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                ) {
                    RadioButton(
                        selected = state.baseCurrencyChosen,
                        onClick = { vm.chooseBaseCurrency(currency.code) },
                    )
                    Text("${currency.code} — ${currency.name}")
                }
            }
        }
    }
}

@Composable
private fun AppearanceStep(
    vm: OnboardingViewModel,
    state: OnboardingViewModel.OnboardingState,
) {
    Text(stringResource(R.string.onboarding_appearance_lede))
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
        ) {
            SettingsRepository.ThemeMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                ) {
                    RadioButton(
                        selected = state.theme == mode,
                        onClick = { vm.setTheme(mode) },
                    )
                    Text(mode.name.lowercase().replaceFirstChar { it.uppercase() })
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
        OutlinedButton(onClick = { vm.skipToNext() }) {
            Text(stringResource(R.string.onboarding_skip))
        }
        Button(onClick = { vm.skipToNext() }) {
            Text(stringResource(R.string.onboarding_continue))
        }
    }
}

@Composable
private fun FirstAccountStep(
    bookViewModel: BookViewModel,
    vm: OnboardingViewModel,
) {
    // The real first-account creation with optional opening balance
    // (posts to equity through BookService) — delegated to the existing
    // screen's logic but inlined here as a compact guided form.
    var name by rememberSaveable { mutableStateOf("") }
    var openingRaw by rememberSaveable { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current

    Text(stringResource(R.string.onboarding_first_account_lede))
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.first_account_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = openingRaw,
                onValueChange = { openingRaw = it },
                label = { Text(stringResource(R.string.onboarding_opening_balance)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    val parsed =
                        io.github.helloadityadev.richyrich.app.book.AmountParser
                            .parse(
                                openingRaw,
                                io.github.helloadityadev.richyrich.domain.model.Currencies.INR,
                            ).getOrNull()
                    bookViewModel.addAccount(
                        name = name.ifBlank { context.getString(R.string.first_account_default_name) },
                        type = io.github.helloadityadev.richyrich.domain.model.AccountType.ASSET,
                        openingBalanceMinor = parsed?.minor ?: 0L,
                    )
                    vm.skipToNext()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.onboarding_create_account))
            }
        }
    }
    OutlinedButton(onClick = { vm.skipToNext() }) {
        Text(stringResource(R.string.onboarding_skip))
    }
}

@Composable
private fun PinStep(
    vm: OnboardingViewModel,
    state: OnboardingViewModel.OnboardingState,
    lockGateViewModel: LockGateViewModel,
) {
    Text(stringResource(R.string.onboarding_pin_lede))
    Text(
        text = stringResource(R.string.onboarding_pin_explainer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            OutlinedTextField(
                value = state.pinEntry,
                onValueChange = { vm.onPinEntryChange(it) },
                label = { Text(stringResource(R.string.onboarding_pin_create)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.pinConfirm,
                onValueChange = { vm.onPinConfirmChange(it) },
                label = { Text(stringResource(R.string.onboarding_pin_confirm)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                isError = state.pinMismatch || state.pinTooShort,
                supportingText = {
                    when {
                        state.pinTooShort -> {
                            Text(stringResource(R.string.onboarding_pin_too_short))
                        }

                        state.pinMismatch -> {
                            Text(stringResource(R.string.onboarding_pin_mismatch))
                        }

                        else -> {}
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { vm.submitPin(onPinStored = { lockGateViewModel.setPin(it) }) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.onboarding_pin_set))
            }
        }
    }
    OutlinedButton(onClick = { vm.skipToNext() }) {
        Text(stringResource(R.string.onboarding_pin_skip))
    }
}

@Composable
private fun BiometricStep(vm: OnboardingViewModel) {
    val context = LocalContext.current
    val canAuth =
        BiometricManager
            .from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
    Text(stringResource(R.string.onboarding_biometric_lede))
    when (canAuth) {
        BiometricManager.BIOMETRIC_SUCCESS -> {
            Text(
                text = stringResource(R.string.onboarding_biometric_available),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Button(
                onClick = { vm.biometricEnrolled() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.onboarding_biometric_enable))
            }
        }

        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> {
            Text(
                text = stringResource(R.string.onboarding_biometric_none_enrolled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        else -> {
            Text(
                text = stringResource(R.string.onboarding_biometric_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    OutlinedButton(onClick = { vm.declineBiometric() }) {
        Text(stringResource(R.string.onboarding_biometric_skip))
    }
}

@Composable
private fun AutoLockStep(
    vm: OnboardingViewModel,
    settingsViewModel: SettingsViewModel,
) {
    Text(stringResource(R.string.onboarding_autolock_lede))
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Lg),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
        ) {
            listOf(
                0 to R.string.autolock_immediate,
                1 to R.string.autolock_1m,
                5 to R.string.autolock_5m,
            ).forEach { (minutes, labelRes) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                ) {
                    RadioButton(
                        selected = false,
                        onClick = { vm.selectAutoLockMinutes(minutes) },
                    )
                    Text(stringResource(labelRes))
                }
            }
        }
    }
    Button(
        onClick = {
            vm.completeOnboarding()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(R.string.onboarding_finish))
    }
}

@Composable
private fun LaunchedFinish(onFinished: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { onFinished() }
    Spacer(modifier = Modifier.height(RRSpacing.Lg))
}
