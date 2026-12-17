package io.github.helloadityadev.richyrich.domain.engine

import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.ADJUSTMENT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.TRANSFER
import io.github.helloadityadev.richyrich.domain.verification.baseJournal
import io.github.helloadityadev.richyrich.domain.verification.line
import io.github.helloadityadev.richyrich.domain.verification.rejects
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Track 1.2–1.5 audit gap-closers: validation-gate rules the E-suite
 * exercises only implicitly (or not at all), pinned here so the acceptance
 * criteria "every invalid shape rejected with typed errors" and the E13
 * FX-transfer rule have direct, named evidence.
 *
 * The byte-exact harness reproduction lives in WorkedExamplesTest /
 * HarnessOutputTest and is untouched by these additions.
 */
class ValidationGateRulesTest {
    @Test
    fun postingInAWrongCurrencyIsRejected() {
        // INV-3's currency half: a posting's currency must be the account's
        // own or the base currency — anything else is a validation failure.
        val j = baseJournal()
        rejects<ValidationFailure>("posting USD on an INR account") {
            j.post(
                "c1",
                "2027-01-01",
                EXPENSE,
                listOf(
                    Line(
                        "Expenses:Food",
                        DEBIT,
                        100,
                        "USD",
                        100,
                    ),
                    line("Assets:Bank", CREDIT, 100),
                ),
            )
        }
        // and the account's own currency is, of course, fine
        val ok =
            j.post(
                "c2",
                "2027-01-01",
                EXPENSE,
                listOf(
                    Line(
                        "Assets:USD Wallet",
                        DEBIT,
                        100,
                        "USD",
                        800,
                    ),
                    line("Income:Cashback", CREDIT, 800),
                ),
            )
        assertEquals("posted", ok.status)
    }

    @Test
    fun transferThroughUserCategoryIsRejected() {
        // E13's FX-transfer rule, negative case: a transfer may only touch
        // asset/liability accounts (plus the reserved FX:* realisation
        // accounts) — user categories never ride on transfers.
        val j = baseJournal()
        rejects<ValidationFailure>("user category on a transfer") {
            j.post(
                "t1",
                "2027-01-01",
                TRANSFER,
                listOf(
                    line("Expenses:Food", DEBIT, 100),
                    line("Assets:Cash", CREDIT, 100),
                ),
            )
        }
        rejects<ValidationFailure>("equity account on a transfer") {
            j.post(
                "t2",
                "2027-01-01",
                TRANSFER,
                listOf(
                    line("Equity:Opening Balances", DEBIT, 100),
                    line("Assets:Cash", CREDIT, 100),
                ),
            )
        }
    }

    @Test
    fun transferThroughReservedFxAccountsIsAllowed() {
        // the positive case: cross-currency conversions post their basis
        // difference to FX:* realisation accounts on transfer entries
        val j = baseJournal()
        j.post(
            null,
            "2027-01-01",
            ADJUSTMENT,
            listOf(
                line("Assets:Cash", DEBIT, 10_000),
                line("Equity:Opening Balances", CREDIT, 10_000),
            ),
        )
        val fx =
            j.post(
                "fx",
                "2027-01-02",
                TRANSFER,
                listOf(
                    line("Assets:USD Wallet", DEBIT, 100, "USD", 800),
                    line("Assets:Cash", CREDIT, 750),
                    line("FX:Realised gain", CREDIT, 50),
                ),
            )
        assertEquals("posted", fx.status)
        assertTrue(j.balance("FX:Realised gain") == 50L)
    }

    @Test
    fun refundOfAReversalIsRejected() {
        val j = baseJournal()
        val expense =
            j.post(
                "e1",
                "2027-01-01",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 1_000),
                    line("Assets:Cash", CREDIT, 1_000),
                ),
            )
        j.void(expense.guid, "wrong amount", "2027-01-02")
        rejects<LinkError>("refunding a reversal") {
            j.refund("2027-01-03", j.reversalOf.getValue(expense.guid), "Assets:Cash", 1_000)
        }
    }

    @Test
    fun refundOfARefundIsRejected() {
        val j = baseJournal()
        val expense =
            j.post(
                "e1",
                "2027-01-01",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 1_000),
                    line("Assets:Cash", CREDIT, 1_000),
                ),
            )
        val refund = j.refund("2027-01-02", expense.guid, "Assets:Cash", 400, key = "r1")
        rejects<LinkError>("refunding a refund") {
            j.refund("2027-01-03", refund.guid, "Assets:Cash", 100)
        }
    }

    @Test
    fun emptyEntryIsRejected() {
        val j = baseJournal()
        rejects<ValidationFailure>("empty entry") {
            j.post("e1", "2027-01-01", EXPENSE, emptyList())
        }
    }

    @Test
    fun ratesMustBeNonNegativeWithPositiveDenominators() {
        rejects<ValidationFailure>("negative rate") { rate(-1) }
        rejects<ValidationFailure>("zero denominator") { rate(85, 0) }
        assertEquals(85L, rate(85).roundHalfUp())
    }

    @Test
    fun reversalTargetMustExist() {
        val j = baseJournal()
        rejects<LinkError>("reversing a nonexistent entry") {
            j.void("t999999", "ghost", "2027-01-02")
        }
    }
}
