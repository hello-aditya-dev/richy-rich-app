package io.github.helloadityadev.richyrich.core.designsystem.tokens

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * PROPOSAL tokens (S-004). The financial-numeral rule: every style that
 * can carry a money figure enables TABULAR figures (`tnum`) so columns
 * of amounts align — the single most legibility-critical typography
 * decision in a ledger (UI_UX_REFERENCE_AUDIT.md §design guidance).
 */
object RRType {
    /** Tabular figures + no ligature runts in number columns. */
    const val TABULAR_NUMERALS = "tnum"

    private val Tabular = TextStyle(fontFeatureSettings = TABULAR_NUMERALS)

    val Display =
        Tabular.copy(
            fontSize = 34.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.25).sp,
        )

    val Headline =
        Tabular.copy(
            fontSize = 26.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.SemiBold,
        )

    val Title =
        Tabular.copy(
            fontSize = 19.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )

    /** Ledger amounts, dashboard balances. */
    val Amount =
        Tabular.copy(
            fontSize = 17.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Medium,
        )

    val AmountLarge =
        Tabular.copy(
            fontSize = 28.sp,
            lineHeight = 34.sp,
            fontWeight = FontWeight.Bold,
        )

    val Body =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Normal,
        )

    val Label =
        Tabular.copy(
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.1.sp,
        )

    val Caption =
        TextStyle(
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.2.sp,
        )

    val Typography =
        Typography(
            displayLarge = Display,
            headlineMedium = Headline,
            titleMedium = Title,
            bodyLarge = Body,
            bodyMedium = Body.copy(fontSize = 14.sp, lineHeight = 20.sp),
            labelMedium = Label,
            labelSmall = Caption,
        )
}
