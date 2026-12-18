package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Track 3 P0: the amount-entry parser's exactness contract (the entry
 * flow's numeric heart — no Float/Double anywhere, per the accounting
 * rules). Covers INR (2), JPY (0), BHD (3), separators, overflow,
 * rejection of silent rounding.
 */
class AmountParserTest {
    @Test
    fun `plain digits parse to exact minor units`() {
        val r = AmountParser.parse("123456", Currencies.INR).getOrThrow()
        assertEquals(12_345_600L, r.minor) // 123456.00 INR in paise
    }

    @Test
    fun `decimal point parses with exponent 2`() {
        assertEquals(123_456L, AmountParser.parse("1234.56", Currencies.INR).getOrThrow().minor)
    }

    @Test
    fun `comma as decimal separator also works`() {
        assertEquals(123_456L, AmountParser.parse("1234,56", Currencies.INR).getOrThrow().minor)
    }

    @Test
    fun `thousands separators are ignored`() {
        // Indian grouping then a decimal point: both comma forms stripped.
        assertEquals(12_345_600L, AmountParser.parse("1,23,456.00", Currencies.INR).getOrThrow().minor)
        // Western grouping, whole units only.
        assertEquals(12_345_600L, AmountParser.parse("1,23,456", Currencies.INR).getOrThrow().minor)
    }

    @Test
    fun `indian grouping with commas parses exactly`() {
        // "12,34,567" (Indian grouping) — all commas are thousands groups
        // because the last separator is followed by 3 digits and no decimal.
        assertEquals(1_234_567L, AmountParser.parse("12,34,567", Currencies.JPY).getOrThrow().minor)
    }

    @Test
    fun `zero exponent currency parses whole units`() {
        assertEquals(1234L, AmountParser.parse("1234", Currencies.JPY).getOrThrow().minor)
    }

    @Test
    fun `fraction digits rejected beyond exponent - never silently rounded`() {
        val err = AmountParser.parse("1234.567", Currencies.INR).exceptionOrNull()
        assertIs<AmountParser.Error.TooManyFractionDigits>(err)
    }

    @Test
    fun `three fraction digits accepted for BHD`() {
        assertEquals(1_234_567L, AmountParser.parse("1234.567", Currencies.BHD).getOrThrow().minor)
    }

    @Test
    fun `empty and whitespace-only input rejected`() {
        assertIs<AmountParser.Error.Empty>(AmountParser.parse("", Currencies.INR).exceptionOrNull())
        assertIs<AmountParser.Error.Empty>(AmountParser.parse("   ", Currencies.INR).exceptionOrNull())
    }

    @Test
    fun `zero amount rejected as empty`() {
        assertIs<AmountParser.Error.Empty>(AmountParser.parse("0", Currencies.INR).exceptionOrNull())
        assertIs<AmountParser.Error.Empty>(AmountParser.parse("0.00", Currencies.INR).exceptionOrNull())
    }

    @Test
    fun `letters and symbols rejected`() {
        assertIs<AmountParser.Error.Invalid>(AmountParser.parse("12a", Currencies.INR).exceptionOrNull())
        assertIs<AmountParser.Error.Invalid>(AmountParser.parse("₹123", Currencies.INR).exceptionOrNull())
    }

    @Test
    fun `double decimal rejected`() {
        assertIs<AmountParser.Error.Invalid>(AmountParser.parse("12.3.4", Currencies.INR).exceptionOrNull())
    }

    @Test
    fun `trailing separator rejected`() {
        assertIs<AmountParser.Error.Invalid>(AmountParser.parse("123.", Currencies.INR).exceptionOrNull())
    }

    @Test
    fun `preview shows grouped amount with symbol`() {
        assertEquals("₹12,345.60", AmountParser.preview(1_234_560L, Currencies.INR))
        assertEquals("¥12,345", AmountParser.preview(12_345L, Currencies.JPY))
    }

    @Test
    fun `very large amounts overflow-checked not wrapped`() {
        val huge = "9".repeat(19)
        assertTrue(AmountParser.parse(huge, Currencies.INR).isFailure)
    }
}
