package io.github.helloadityadev.richyrich.core.designsystem

import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRColor
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRMotion
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Token discipline tests (the Finance-Manager habit, adopted via the
 * reference audit): the token VALUES are the contract the screens build
 * on — drift gets caught in CI, not in review.
 */
class DesignTokensTest {
    @Test fun moneyTypographyAlwaysUsesTabularNumerals() {
        for (style in listOf(
            RRType.Display,
            RRType.Headline,
            RRType.Title,
            RRType.Amount,
            RRType.AmountLarge,
            RRType.Label,
        )) {
            assertEquals(RRType.TABULAR_NUMERALS, style.fontFeatureSettings, "money style must set tnum")
        }
    }

    @Test fun moneySemanticsNeverShareAColor() {
        // income/expense/transfer must be distinguishable at a glance
        assertTrue(RRColor.Income != RRColor.Expense)
        assertTrue(RRColor.Income != RRColor.Transfer)
        assertTrue(RRColor.Expense != RRColor.Transfer)
    }

    @Test fun themesKeepDistinctAccentRoles() {
        for (dark in listOf(true, false)) {
            val scheme = if (dark) RRColor.DarkColors else RRColor.LightColors
            assertTrue(scheme.primary != scheme.secondary, "primary and secondary must differ (${'d'}ark=$dark)")
            assertTrue(scheme.primary != scheme.error)
            assertTrue(scheme.background != scheme.surface, "surfaces need layering (dark=$dark)")
            assertTrue(scheme.onBackground != scheme.background, "content must contrast its background (dark=$dark)")
        }
    }

    @Test fun motionStaysInsideTheDocumentedEnvelope() {
        assertTrue(RRMotion.TAP <= RRMotion.REVEAL)
        assertTrue(RRMotion.REVEAL <= RRMotion.SHEET)
        assertTrue(RRMotion.SHEET <= RRMotion.MAX)
        assertTrue(RRMotion.MAX <= 350, "the P-06 device budget caps choreography at 350 ms")
    }
}
