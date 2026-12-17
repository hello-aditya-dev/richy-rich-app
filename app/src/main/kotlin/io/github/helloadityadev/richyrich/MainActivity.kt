package io.github.helloadityadev.richyrich

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.helloadityadev.richyrich.prototype.LedgerPrototypeScreen
import io.github.helloadityadev.richyrich.ui.RichyRichTheme

/** Single-activity shell (blueprint: Navigation-Compose, single activity). */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RichyRichTheme {
                LedgerPrototypeScreen()
            }
        }
    }
}
