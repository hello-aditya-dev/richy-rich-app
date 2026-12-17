package io.github.helloadityadev.richyrich.domain.model

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Backlog task 1.1 verification: "Unit tests incl. JPY=0, BHD=3, overflow
 * guards."
 */
class MoneyTest {
    @Test fun minorUnitsAndExponents() {
        assertEquals(123456L, Money(123456, Currencies.INR).minor)
        assertEquals(100L, Currencies.INR.minorPerMajor)
        assertEquals(1L, Currencies.JPY.minorPerMajor)
        assertEquals(1_000L, Currencies.BHD.minorPerMajor)
        assertEquals(Money(120000, Currencies.USD), Money.ofMajor(1200, Currencies.USD))
        assertEquals(Money(1234, Currencies.JPY), Money.ofMajor(1234, Currencies.JPY))
        assertEquals(Money(1234, Currencies.BHD), Money.of(1, 234, Currencies.BHD))
    }

    @Test fun jpyExponentZeroHasNoDecimals() {
        assertEquals("¥1,234", Money(1234, Currencies.JPY).format())
        assertEquals("¥100,000", Money(100_000, Currencies.JPY).format())
        assertEquals("−¥9", Money(-9, Currencies.JPY).format())
    }

    @Test fun bhdExponentThreeHasThreeDecimals() {
        assertEquals("BD1.234", Money(1234, Currencies.BHD).format())
        assertEquals("BD12.345", Money(12345, Currencies.BHD).format())
        assertEquals("KD0.500", Money(500, Currencies.KWD).format())
        assertFailsWith<IllegalArgumentException> { Money.of(1, 1000, Currencies.BHD) }
    }

    @Test fun inrFormatsWithLakhGrouping() {
        assertEquals("₹0.00", Money(0, Currencies.INR).format())
        assertEquals("₹12.34", Money.of(12, 34, Currencies.INR).format())
        assertEquals("₹1,234.56", Money(123456, Currencies.INR).format())
        assertEquals("₹12,34,567.89", Money(123_45_678_9L, Currencies.INR).format())
        assertEquals("−₹9.99", Money(-999, Currencies.INR).format())
    }

    @Test fun westernGroupingForOtherCurrencies() {
        assertEquals("$1,234.56", Money(123456, Currencies.USD).format())
        assertEquals("€1,000.00", Money.ofMajor(1000, Currencies.EUR).format())
        assertEquals("£0.01", Money(1, Currencies.GBP).format())
    }

    @Test fun arithmeticStaysInMinorUnits() {
        val a = Money(1000, Currencies.INR)
        val b = Money(234, Currencies.INR)
        assertEquals(Money(1234, Currencies.INR), a + b)
        assertEquals(Money(766, Currencies.INR), a - b)
        assertEquals(Money(-1000, Currencies.INR), -a)
        assertEquals(Money(3000, Currencies.INR), a * 3)
        assertTrue(a.isNegative.not())
        assertTrue((-a).isNegative)
        assertFalse(a.isNegative)
    }

    @Test fun mixedCurrencyArithmeticIsRejected() {
        val inr = Money(1000, Currencies.INR)
        val usd = Money(1000, Currencies.USD)
        assertFailsWith<CurrencyMismatch> { inr + usd }
        assertFailsWith<CurrencyMismatch> { inr - usd }
    }

    @Test fun overflowGuardsFailLoudly() {
        val max = Money(Long.MAX_VALUE, Currencies.INR)
        val min = Money(Long.MIN_VALUE, Currencies.INR)
        assertFailsWith<ArithmeticException> { max + Money(1, Currencies.INR) }
        assertFailsWith<ArithmeticException> { min + Money(-1, Currencies.INR) }
        assertFailsWith<ArithmeticException> { Money(0, Currencies.INR) - min }
        assertFailsWith<ArithmeticException> { Money.ofMajor(Long.MAX_VALUE, Currencies.INR) }
        assertFailsWith<ArithmeticException> { Money(2, Currencies.INR) * Long.MAX_VALUE }
        // the maximum representable INR amount is well beyond any personal ledger
        assertEquals(Long.MAX_VALUE, Money(Long.MAX_VALUE, Currencies.INR).minor)
    }

    @Test fun decimalViewMatchesMinorUnits() {
        assertEquals(0, BigDecimal("1234.56").compareTo(Money(123456, Currencies.INR).toMajorDecimal()))
        assertEquals(0, BigDecimal("1234").compareTo(Money(1234, Currencies.JPY).toMajorDecimal()))
        assertEquals(0, BigDecimal("1.234").compareTo(Money(1234, Currencies.BHD).toMajorDecimal()))
    }

    @Test fun currencyTableIsWellFormed() {
        assertEquals(Currencies.INR, Currencies.forCode("INR"))
        assertEquals(Currencies.JPY, Currencies.forCode("JPY"))
        assertFailsWith<IllegalArgumentException> { Currencies.forCode("XYZ") }
        assertFailsWith<IllegalArgumentException> { Currency("inr", 2, "₹", "Indian Rupee") }
        assertFailsWith<IllegalArgumentException> { Currency("INR", 1, "₹", "Indian Rupee") }
        assertEquals(7, Currencies.all.size)
        // INR and USD share exponent 2; JPY/KWD anchor the 0/3 corners
        assertEquals(0, Currencies.JPY.exponent)
        assertEquals(3, Currencies.KWD.exponent)
    }
}
