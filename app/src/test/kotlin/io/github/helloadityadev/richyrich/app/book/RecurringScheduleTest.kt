package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recurring scheduling engine (S-009 Slice 4): month-end clamp with
 * anchor preservation, leap years, interval stepping, end dates,
 * deterministic idempotency, and the confirm-before-post proposal.
 */
class RecurringScheduleTest {
    @Test
    fun `monthly on the 31st clamps to month end without decaying`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.MONTHLY, 1, LocalDate.of(2026, 1, 31))
        val dates =
            RecurringSchedule
                .occurrencesFrom(rule, LocalDate.of(2026, 1, 1))
                .take(12)
                .toList()
        assertEquals(LocalDate.of(2026, 1, 31), dates[0])
        assertEquals(LocalDate.of(2026, 2, 28), dates[1]) // Feb clamp
        assertEquals(LocalDate.of(2026, 3, 31), dates[2]) // anchor preserved
        assertEquals(LocalDate.of(2026, 4, 30), dates[3])
        assertEquals(LocalDate.of(2026, 5, 31), dates[4])
        assertEquals(LocalDate.of(2026, 4, 30), dates[3])
        // April→June: anchor 31 preserved after two short months.
        assertEquals(LocalDate.of(2026, 6, 30), dates[5])
        assertEquals(LocalDate.of(2026, 7, 31), dates[6])
    }

    @Test
    fun `yearly feb29 anchor lands feb28 in non-leap and feb29 in leap years`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.YEARLY, 1, LocalDate.of(2024, 2, 29))
        val dates =
            RecurringSchedule
                .occurrencesFrom(rule, LocalDate.of(2024, 2, 29))
                .take(3)
                .toList()
        assertEquals(LocalDate.of(2024, 2, 29), dates[0])
        assertEquals(LocalDate.of(2025, 2, 28), dates[1]) // non-leap clamp
        assertEquals(LocalDate.of(2026, 2, 28), dates[2])
        // …and back to 29 in 2028:
        val dates4 =
            RecurringSchedule
                .occurrencesFrom(rule, LocalDate.of(2024, 2, 29))
                .take(5)
                .toList()
        assertEquals(LocalDate.of(2028, 2, 29), dates4[4])
    }

    @Test
    fun `interval greater than one skips periods`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.MONTHLY, 3, LocalDate.of(2026, 1, 15))
        val dates =
            RecurringSchedule
                .occurrencesFrom(rule, LocalDate.of(2026, 1, 1))
                .take(3)
                .toList()
        assertEquals(LocalDate.of(2026, 1, 15), dates[0])
        assertEquals(LocalDate.of(2026, 4, 15), dates[1])
        assertEquals(LocalDate.of(2026, 7, 15), dates[2])
    }

    @Test
    fun `nextDue skips already-past occurrences`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.MONTHLY, 1, LocalDate.of(2026, 1, 31))
        val next = RecurringSchedule.nextDue(rule, LocalDate.of(2026, 3, 1))
        assertEquals(LocalDate.of(2026, 3, 31), next)
    }

    @Test
    fun `end date stops the sequence`() {
        val rule =
            RecurringSchedule.Rule(
                RecurringSchedule.Frequency.MONTHLY,
                1,
                anchor = LocalDate.of(2026, 1, 31),
                endDate = LocalDate.of(2026, 2, 28),
            )
        val all = RecurringSchedule.occurrencesFrom(rule, LocalDate.of(2026, 1, 1)).toList()
        assertEquals(listOf(LocalDate.of(2026, 1, 31), LocalDate.of(2026, 2, 28)), all)
        assertNull(RecurringSchedule.nextDue(rule, LocalDate.of(2026, 3, 1)))
    }

    @Test
    fun `zero interval rejected`() {
        assertFailsWith<IllegalArgumentException> {
            RecurringSchedule.Rule(RecurringSchedule.Frequency.DAILY, 0, LocalDate.of(2026, 1, 1))
        }
    }

    @Test
    fun `weekly steps seven days`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.WEEKLY, 1, LocalDate.of(2026, 1, 5))
        val next = RecurringSchedule.nextDue(rule, LocalDate.of(2026, 1, 6))
        assertEquals(LocalDate.of(2026, 1, 12), next)
    }

    @Test
    fun `idem key is deterministic per rule and occurrence`() {
        val t1 =
            RecurringRules.Template(
                RecurringSchedule.Frequency.MONTHLY,
                1,
                LocalDate.of(2026, 1, 31),
                null,
                TxnType.EXPENSE,
                5000L,
                "INR",
                "Assets:Cash",
                "Expenses:Rent",
                "rent",
            )
        val t2 = t1.copy(amountMinor = 6000L)
        assertEquals(
            RecurringRules.idemKey(t1, LocalDate.of(2026, 2, 28)),
            RecurringRules.idemKey(t1, LocalDate.of(2026, 2, 28)),
        )
        assertTrue(
            RecurringRules.idemKey(t1, LocalDate.of(2026, 2, 28)) !=
                RecurringRules.idemKey(t1, LocalDate.of(2026, 3, 31)),
        )
        assertTrue(
            RecurringRules.idemKey(t1, LocalDate.of(2026, 2, 28)) !=
                RecurringRules.idemKey(t2, LocalDate.of(2026, 2, 28)),
        )
    }

    @Test
    fun `proposed entry materialises the occurrence for confirmation`() {
        val t =
            RecurringRules.Template(
                RecurringSchedule.Frequency.MONTHLY,
                1,
                LocalDate.of(2026, 1, 31),
                null,
                TxnType.EXPENSE,
                5000L,
                "INR",
                "Assets:Cash",
                "Expenses:Rent",
                "rent",
            )
        val proposed = RecurringRules.proposedEntry(t, LocalDate.of(2026, 2, 28))
        assertEquals(TxnType.EXPENSE, proposed.type)
        assertEquals(5000L, proposed.amountMinor)
        assertEquals(LocalDate.of(2026, 2, 28), proposed.date)
        assertEquals("rent", proposed.note)
    }
}
