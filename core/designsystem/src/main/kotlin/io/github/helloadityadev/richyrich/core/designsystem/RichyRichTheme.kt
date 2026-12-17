package io.github.helloadityadev.richyrich.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRColor
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRMotion
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRShape
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRType

/**
 * The single theme entry point (nowinandroid convention): Material 3 as
 * the foundation, Richy Rich tokens as the skin (D-007). Both themes from
 * day one; motion envelope exposed via [LocalMotion] so features never
 * hardcode durations.
 */
@Composable
fun RichyRichTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) RRColor.DarkColors else RRColor.LightColors,
        typography = RRType.Typography,
        shapes = RRShape.Shapes,
        content = content,
    )
}

/** The motion budget for the current composition (reduced-motion aware). */
val LocalMotion = staticCompositionLocalOf { RRMotion }
