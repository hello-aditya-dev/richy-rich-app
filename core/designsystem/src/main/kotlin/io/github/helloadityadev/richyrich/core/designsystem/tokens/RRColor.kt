package io.github.helloadityadev.richyrich.core.designsystem.tokens

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * PROPOSAL tokens (S-004). Direction: "rich ink + gold + spring mint" —
 * the confidence of the FOMO/pump.fun references translated into
 * trustworthy money-app form: a deep, calm dark theme with one vivid
 * accent family, and a warm paper light theme with the same accents
 * grounded. No urgency reds outside errors, no casino loops.
 */
object RRColor {
    // accent family
    val Mint = Color(0xFF00E5A0) // income, primary action (dark)
    val MintDeep = Color(0xFF00A66E) // primary action (light)
    val Gold = Color(0xFFFFC94D) // "Richy" gold — secondary accent (dark)
    val GoldDeep = Color(0xFFB27B0E) // secondary accent (light)
    val Sky = Color(0xFF8FC3FF) // tertiary (dark)
    val SkyDeep = Color(0xFF3B6FD4) // tertiary (light)

    // money semantics (surface-independent roles)
    val Income = Mint
    val Expense = Color(0xFFFF7A6B) // warm coral — never pure alarm red
    val Transfer = Color(0xFF9BB0BF) // quiet slate — moves, not gains/losses

    // dark ink surfaces
    val InkBackground = Color(0xFF0E1114)
    val InkSurface = Color(0xFF171C20)
    val InkSurfaceHigh = Color(0xFF20262B)

    // light paper surfaces
    val PaperBackground = Color(0xFFF6F7F4)
    val PaperSurface = Color(0xFFFFFFFF)
    val PaperSurfaceHigh = Color(0xFFFDF3DE) // gold-tinted highlight

    val DarkColors =
        darkColorScheme(
            primary = Mint,
            onPrimary = Color(0xFF04130C),
            primaryContainer = Color(0xFF07402C),
            onPrimaryContainer = Mint,
            secondary = Gold,
            onSecondary = Color(0xFF1A1203),
            secondaryContainer = Color(0xFF40300B),
            onSecondaryContainer = Gold,
            tertiary = Sky,
            onTertiary = Color(0xFF081829),
            tertiaryContainer = Color(0xFF10314F),
            onTertiaryContainer = Sky,
            background = InkBackground,
            onBackground = Color(0xFFE7ECEF),
            surface = InkSurface,
            onSurface = Color(0xFFE7ECEF),
            surfaceVariant = InkSurfaceHigh,
            onSurfaceVariant = Color(0xFFB6C2CA),
            error = Color(0xFFFF5C5C),
            onError = Color(0xFF250505),
            outline = Color(0xFF5A6770),
        )

    val LightColors =
        lightColorScheme(
            primary = MintDeep,
            onPrimary = Color(0xFFF2FFFB),
            primaryContainer = Color(0xFFB9F4DC),
            onPrimaryContainer = Color(0xFF01341F),
            secondary = GoldDeep,
            onSecondary = Color(0xFFFFF8EC),
            secondaryContainer = Color(0xFFFCEBC4),
            onSecondaryContainer = Color(0xFF3B2B05),
            tertiary = SkyDeep,
            onTertiary = Color(0xFFF4F8FF),
            tertiaryContainer = Color(0xFFD9E4F8),
            onTertiaryContainer = Color(0xFF0D2440),
            background = PaperBackground,
            onBackground = Color(0xFF1A1F22),
            surface = PaperSurface,
            onSurface = Color(0xFF1A1F22),
            surfaceVariant = Color(0xFFE6E9E6),
            onSurfaceVariant = Color(0xFF5A6569),
            error = Color(0xFFB3261E),
            onError = Color(0xFFF9ECEB),
            outline = Color(0xFF75828A),
        )
}
