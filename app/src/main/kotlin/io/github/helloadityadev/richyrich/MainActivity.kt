package io.github.helloadityadev.richyrich

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dagger.hilt.android.AndroidEntryPoint
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.app.book.ui.DashboardScreen
import io.github.helloadityadev.richyrich.app.book.ui.LedgerScreen
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModel
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModelFactory
import io.github.helloadityadev.richyrich.app.lock.LockState
import io.github.helloadityadev.richyrich.app.lock.ui.LockOverlayHost
import io.github.helloadityadev.richyrich.app.navigation.RRTab
import io.github.helloadityadev.richyrich.app.settings.OnboardingViewModel
import io.github.helloadityadev.richyrich.app.settings.SettingsRepository
import io.github.helloadityadev.richyrich.app.settings.SettingsViewModel
import io.github.helloadityadev.richyrich.app.settings.ui.FirstRunBaseCurrencyScreen
import io.github.helloadityadev.richyrich.app.settings.ui.LockSummary
import io.github.helloadityadev.richyrich.app.settings.ui.OnboardingScreen
import io.github.helloadityadev.richyrich.app.settings.ui.SettingsScreen
import io.github.helloadityadev.richyrich.app.ui.RRTabScreen
import io.github.helloadityadev.richyrich.app.ui.RichyRichAppShell
import io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme

/**
 * Single-activity shell (blueprint: Navigation-Compose, single activity).
 *
 * Track 2.5: theme preference drives [RichyRichTheme]; More tab hosts
 * the settings surface; first-run base-currency gate before the shell.
 *
 * S-008 Sprint C: the four tabs are REAL data surfaces — dashboard,
 * ledger, insights (placeholder P1) and more (settings + accounts hub
 * reachable from Home); the hero-add opens the real EntrySheet. The
 * first-account setup runs after the base-currency choice so the book
 * starts with a genuine opening balance.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val gate: LockGateViewModel = viewModel(factory = LockGateViewModelFactory.default(this))
            val settings: SettingsViewModel = viewModel()
            val book: BookViewModel = viewModel()
            val library: io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel = viewModel()
            val onboarding: OnboardingViewModel = viewModel()
            val bookState by book.state.collectAsState()
            val onboardingState by onboarding.state.collectAsState()
            val settingsBook by settings.bookState.collectAsState()
            val lockState: LockState = gate.state.collectAsState().value
            applySecureFlag(lockState.enabled)
            observeLockLifecycle(gate)

            val darkTheme =
                when (settingsBook.theme) {
                    SettingsRepository.ThemeMode.LIGHT -> {
                        false
                    }

                    SettingsRepository.ThemeMode.DARK -> {
                        true
                    }

                    SettingsRepository.ThemeMode.SYSTEM -> {
                        androidx.compose.foundation.isSystemInDarkTheme()
                    }
                }

            RichyRichTheme(darkTheme = darkTheme) {
                when {
                    lockState.enabled && lockState.phase == LockState.Phase.Locked -> {
                        LockOverlayHost(gate = gate)
                    }

                    !settingsBook.isBaseCurrencyChosen -> {
                        OnboardingScreen(
                            onboardingViewModel = onboarding,
                            settingsViewModel = settings,
                            bookViewModel = book,
                            lockGateViewModel = gate,
                            onFinished = {
                                book.refresh()
                            },
                        )
                    }

                    onboardingState.step != OnboardingViewModel.Step.DONE -> {
                        // Journey interrupted mid-way (process death etc.):
                        // resume the guided steps; the base-currency gate
                        // above already passed for this book.
                        OnboardingScreen(
                            onboardingViewModel = onboarding,
                            settingsViewModel = settings,
                            bookViewModel = book,
                            lockGateViewModel = gate,
                            onFinished = {
                                book.refresh()
                            },
                        )
                    }

                    bookState.accounts.none { it.type == "asset" || it.type == "liability" } -> {
                        io.github.helloadityadev.richyrich.app.book.ui.FirstAccountSetupScreen(
                            bookViewModel = book,
                        )
                    }

                    else -> {
                        RichyRichAppShell(
                            startTab = RRTab.HOME,
                            tabContent = { tab ->
                                RRTabScreen(
                                    tab = tab,
                                    ledgerContent = { LedgerScreen(viewModel = book, library = library) },
                                    moreContent = {
                                        SettingsScreen(
                                            viewModel = settings,
                                            lockSummary =
                                                LockSummary(
                                                    enabled = lockState.enabled,
                                                    biometricAvailable = false,
                                                ),
                                            library = library,
                                        )
                                    },
                                    homeContent = { DashboardScreen(viewModel = book) },
                                    insightsContent = {
                                        io.github.helloadityadev.richyrich.app.book.ui
                                            .AccountsScreen(viewModel = book)
                                    },
                                )
                            },
                            entrySheet = { onDismiss ->
                                io.github.helloadityadev.richyrich.app.book.ui.EntrySheet(
                                    viewModel = book,
                                    library = library,
                                    onDismiss = onDismiss,
                                )
                            },
                            splitSheet = { onDismiss ->
                                io.github.helloadityadev.richyrich.app.book.ui.SplitEntrySheet(
                                    viewModel = book,
                                    library = library,
                                    onDismiss = onDismiss,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    /** Applies/clears FLAG_SECURE as the lock setting changes. */
    private fun applySecureFlag(enabled: Boolean) {
        if (enabled) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE,
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /**
     * Relocks when the activity leaves the foreground (the user left the
     * app). `onStop` - not onPause - so quick overlays never falsely relock.
     */
    private fun observeLockLifecycle(gate: LockGateViewModel) {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    gate.onBackgrounded()
                }
            },
        )
    }
}
