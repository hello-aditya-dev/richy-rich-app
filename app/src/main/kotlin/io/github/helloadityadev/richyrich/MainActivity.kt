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
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModel
import io.github.helloadityadev.richyrich.app.lock.LockGateViewModelFactory
import io.github.helloadityadev.richyrich.app.lock.LockState
import io.github.helloadityadev.richyrich.app.lock.ui.LockOverlayHost
import io.github.helloadityadev.richyrich.app.navigation.RRTab
import io.github.helloadityadev.richyrich.app.settings.SettingsRepository
import io.github.helloadityadev.richyrich.app.settings.SettingsViewModel
import io.github.helloadityadev.richyrich.app.settings.ui.FirstRunBaseCurrencyScreen
import io.github.helloadityadev.richyrich.app.settings.ui.LockSummary
import io.github.helloadityadev.richyrich.app.settings.ui.SettingsScreen
import io.github.helloadityadev.richyrich.app.ui.RRTabScreen
import io.github.helloadityadev.richyrich.app.ui.RichyRichAppShell
import io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme
import io.github.helloadityadev.richyrich.prototype.LedgerPrototypeScreen

/**
 * Single-activity shell (blueprint: Navigation-Compose, single activity).
 *
 * Track 2.2: this activity is the lock's host —
 * - FLAG_SECURE is set whenever the PIN lock is enabled, so the content
 *   is hidden in the app switcher and on screenshots of a locked device
 *   (SECURITY_AND_PRIVACY acceptance 1);
 * - leaving the foreground relocks via the [LockGateViewModel] state
 *   machine (immediate-timeout behaviour; configurable timeouts arrive
 *   with the settings surface in Track 2.5);
 * - the lock screen composes OVER the shell (never replaces it, so
 *   tab state survives unlocking);
 * - cold start always begins locked whenever a PIN is set (the gate's
 *   initial state machine pass is a cold-start pass).
 *
 * Track 2.5: the theme preference (light/dark/system, persisted in the
 * settings table with the book) drives [RichyRichTheme] immediately;
 * the More tab hosts the full settings surface; first-run base-currency
 * setup is enforced before the shell appears (the book's base must exist
 * before the first account — finding F-006).
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val gate: LockGateViewModel = viewModel(factory = LockGateViewModelFactory.default(this))
            val settings: SettingsViewModel = viewModel()
            val bookState by settings.bookState.collectAsState()
            val lockState: LockState = gate.state.collectAsState().value
            // FLAG_SECURE follows the lock: the privacy boundary is
            // active exactly when the user asked for one.
            applySecureFlag(lockState.enabled)
            observeLockLifecycle(gate)

            // Theme preference → immediate, persisted across restart
            // (SETTINGS.md acceptance: theme updates immediately).
            val darkTheme =
                when (bookState.theme) {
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
                if (lockState.enabled && lockState.phase == LockState.Phase.Locked) {
                    LockOverlayHost(gate = gate)
                } else if (!bookState.isBaseCurrencyChosen) {
                    FirstRunBaseCurrencyScreen(settingsViewModel = settings)
                } else {
                    RichyRichAppShell(
                        startTab = RRTab.HOME,
                        tabContent = { tab ->
                            RRTabScreen(
                                tab = tab,
                                ledgerContent = { LedgerPrototypeScreen() },
                                moreContent = {
                                    SettingsScreen(
                                        viewModel = settings,
                                        lockSummary =
                                            LockSummary(
                                                enabled = lockState.enabled,
                                                biometricAvailable = false,
                                            ),
                                    )
                                },
                            )
                        },
                    )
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
     * app). `onStop` — not onPause — so quick overlays (notification
     * shade, permission dialogs) never falsely relock.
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
