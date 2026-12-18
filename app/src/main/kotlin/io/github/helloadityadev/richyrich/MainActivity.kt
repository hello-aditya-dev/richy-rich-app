package io.github.helloadityadev.richyrich

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dagger.hilt.android.AndroidEntryPoint
import io.github.helloadityadev.richyrich.app.navigation.RRTab
import io.github.helloadityadev.richyrich.app.ui.RRTabScreen
import io.github.helloadityadev.richyrich.app.ui.RichyRichAppShell
import io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme
import io.github.helloadityadev.richyrich.prototype.LedgerPrototypeScreen

/** Single-activity shell (blueprint: Navigation-Compose, single activity). */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RichyRichTheme {
                RichyRichAppShell(
                    startTab = RRTab.HOME,
                    tabContent = { tab ->
                        RRTabScreen(
                            tab = tab,
                            ledgerContent = { LedgerPrototypeScreen() },
                        )
                    },
                )
            }
        }
    }
}
