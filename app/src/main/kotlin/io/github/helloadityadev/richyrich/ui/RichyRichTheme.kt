package io.github.helloadityadev.richyrich.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Both themes from day one (MVP scope): follows the system setting; the
 * design system's real token set lands with Track 2 (core:designsystem,
 * DESIGN_SYSTEM_PLAN.md).
 */
@Composable
fun RichyRichTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(),
        content = content,
    )
}
