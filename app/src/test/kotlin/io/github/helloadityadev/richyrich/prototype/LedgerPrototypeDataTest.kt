package io.github.helloadityadev.richyrich.prototype

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The spike's data invariants — running-balance continuity and identity. */
class LedgerPrototypeDataTest {
    @Test fun runningBalanceIsContinuousAndClosed() {
        val rows = LedgerPrototypeData.generate(count = 2_000)
        var expected = LedgerPrototypeData.openingBalanceMinor
        for (row in rows) {
            if (!row.isTransfer) expected += row.amountMinor
            assertEquals(expected, row.runningBalanceMinor, "balance continuity broke at ${row.id}")
        }
        assertEquals(
            LedgerPrototypeData.openingBalanceMinor + rows.filter { !it.isTransfer }.sumOf { it.amountMinor },
            rows.last().runningBalanceMinor,
        )
    }

    @Test fun generatorIsDeterministicAndWellFormed() {
        val a = LedgerPrototypeData.generate(count = 500)
        val b = LedgerPrototypeData.generate(count = 500)
        assertEquals(a, b, "the LCG seed must make every generation identical")
        assertTrue(a.all { it.id in 0 until 500 })
        assertTrue(a.all { it.payee.isNotBlank() && it.category.isNotBlank() && it.date.isNotBlank() })
        assertTrue(a.count { it.isIncome } > 0)
        assertTrue(a.count { it.isTransfer } > 0)
        assertTrue(a.count { !it.isIncome && !it.isTransfer } > 0)
    }

    @Test fun formatterUsesIndianGroupingAndSigns() {
        assertEquals("₹0.00", formatMinor(0))
        assertEquals("₹12.34", formatMinor(1_234))
        assertEquals("₹1,234.56", formatMinor(1_23_456))
        assertEquals("₹12,34,567.89", formatMinor(1_23_45_678_9L))
        assertEquals("−₹9.99", formatMinor(-999))
    }
}
