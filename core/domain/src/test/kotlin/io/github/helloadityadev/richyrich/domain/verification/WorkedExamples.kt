package io.github.helloadityadev.richyrich.domain.verification

import io.github.helloadityadev.richyrich.domain.engine.DuplicateKey
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.engine.ModelError
import io.github.helloadityadev.richyrich.domain.engine.Rational
import io.github.helloadityadev.richyrich.domain.engine.RefundExceeded
import io.github.helloadityadev.richyrich.domain.engine.ValidationFailure
import io.github.helloadityadev.richyrich.domain.engine.rate
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.ADJUSTMENT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import io.github.helloadityadev.richyrich.domain.model.TxnType.TRANSFER

/**
 * The E1–E33 worked-example port (backlog task 0.3): every example from
 * `ACCOUNTING_ENGINE.md` § 10, posted to the domain engine and asserted
 * against values the engine computes from first principles. Expected
 * numbers are the SPECIFIED documented outcomes; the engine's arithmetic
 * is the independent check.
 *
 * The names and the run-loop output format are byte-identical to the
 * Python harness so `HarnessOutputTest` can reproduce
 * `scripts/verification/run_all.py`'s output exactly.
 */
@Suppress("TooManyFunctions") // one function per spec example (E1–E33) + run plumbing
object WorkedExamples {
    // E1–E15 — the corrected original set ---------------------------------

    private fun e01IncomeSalary(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e1",
                    "2027-01-01",
                    INCOME,
                    listOf(
                        line("Assets:Bank", DEBIT, 10_000 * PAISE_PER_RUPEE),
                        line("Income:Salary", CREDIT, 10_000 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == 10_000 * PAISE_PER_RUPEE, "E1 net worth +₹10,000, got ${rs(d)}")
        expect(j.balance("Assets:Bank") == 10_000 * PAISE_PER_RUPEE, "E1 bank balance")
        expect(j.balance("Income:Salary") == 10_000 * PAISE_PER_RUPEE, "E1 income balance")
    }

    private fun e02ExpenseCash(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e2",
                    "2027-01-02",
                    EXPENSE,
                    listOf(
                        line("Expenses:Food", DEBIT, 2_000 * PAISE_PER_RUPEE),
                        line("Assets:Cash", CREDIT, 2_000 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == -2_000 * PAISE_PER_RUPEE, "E2 net worth −₹2,000, got ${rs(d)}")
        expect(j.balance("Assets:Cash") == -2_000 * PAISE_PER_RUPEE, "E2 cash balance")
        expect(j.balance("Expenses:Food") == 2_000 * PAISE_PER_RUPEE, "E2 food balance")
    }

    private fun e03TransferInvariant(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e3",
                    "2027-01-03",
                    TRANSFER,
                    listOf(
                        line("Assets:Cash", DEBIT, 3_000 * PAISE_PER_RUPEE),
                        line("Assets:Bank", CREDIT, 3_000 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == 0L, "E3 transfer must not change net worth, got ${rs(d)}")
        expect(
            !j.touchesIncomeOrExpense(j.byKey.getValue("e3").guid),
            "E3 must not touch income/expense accounts",
        )
    }

    private fun e04CreditCardPurchase(j: Journal) {
        // CORRECTED SPEC: a card purchase is an expense NOW — net worth falls by
        // the purchase amount (assets unchanged, liability up, equity down via
        // the expense). The old "net worth unchanged" claim was wrong.
        val d =
            delta(j) {
                j.post(
                    "e4",
                    "2027-01-04",
                    EXPENSE,
                    listOf(
                        line("Expenses:Food", DEBIT, 1_500 * PAISE_PER_RUPEE),
                        line("Liabilities:CC", CREDIT, 1_500 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(
            d == -1_500 * PAISE_PER_RUPEE,
            "E4 net worth must FALL by ₹1,500 on purchase, got ${rs(d)}",
        )
        expect(j.balance("Liabilities:CC") == 1_500 * PAISE_PER_RUPEE, "E4 owed ₹1,500")
        expect(j.balance("Assets:Bank") == 7_000 * PAISE_PER_RUPEE, "E4 assets unchanged")
    }

    private fun e05CcRepayment(j: Journal) {
        val before = j.netWorth()
        j.post(
            "e5",
            "2027-01-10",
            TRANSFER,
            listOf(
                line("Liabilities:CC", DEBIT, 1_500 * PAISE_PER_RUPEE),
                line("Assets:Bank", CREDIT, 1_500 * PAISE_PER_RUPEE),
            ),
        )
        expect(j.balance("Liabilities:CC") == 0L, "E5 owed ₹0 after repayment")
        expect(j.balance("Assets:Bank") == 5_500 * PAISE_PER_RUPEE, "E5 bank −₹1,500")
        expect(j.netWorth() == before, "E5 repayment must not change net worth")
        // and no second expense exists
        expect(
            j.balance("Expenses:Food") == 3_500 * PAISE_PER_RUPEE,
            "E5 no expense recorded on repayment",
        )
    }

    private fun e06RefundBeforePayment(j: Journal) {
        // purchase on card, then full refund before any repayment
        j.post(
            "e6a",
            "2027-01-11",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, 1_500 * PAISE_PER_RUPEE),
                line("Liabilities:CC", CREDIT, 1_500 * PAISE_PER_RUPEE),
            ),
        )
        val d =
            delta(j) {
                j.refund(
                    "2027-01-12",
                    j.byKey.getValue("e6a").guid,
                    "Liabilities:CC",
                    1_500 * PAISE_PER_RUPEE,
                    key = "e6b",
                )
            }
        expect(j.balance("Liabilities:CC") == 0L, "E6 owed back to ₹0")
        expect(j.balance("Expenses:Food") == 3_500 * PAISE_PER_RUPEE, "E6 net food spend ₹0")
        expect(d == 1_500 * PAISE_PER_RUPEE, "E6 refund restores net worth by ₹1,500")
    }

    private fun e07Split(j: Journal) {
        j.post(
            "e7",
            "2027-01-13",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, 700 * PAISE_PER_RUPEE),
                line("Expenses:Household", DEBIT, 300 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 1_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(j.balance("Assets:Cash") == 0L, "E7 cash fully consumed: ₹0")
        // parts sum exactly to the payment — enforced by balance + same currency
        expect(j.balance("Expenses:Food") - 3_500 * PAISE_PER_RUPEE == 700 * PAISE_PER_RUPEE, "E7 food part")
        expect(j.balance("Expenses:Household") == 300 * PAISE_PER_RUPEE, "E7 household part")
        // a split whose parts do NOT sum is rejected
        rejects<ValidationFailure>("E7 unbalanced split") {
            j.post(
                "e7x",
                "2027-01-13",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 700 * PAISE_PER_RUPEE),
                    line("Expenses:Household", DEBIT, 400 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 1_000 * PAISE_PER_RUPEE),
                ),
            )
        }
    }

    private fun e08OpeningBalance(j: Journal) {
        val fresh = baseJournal()
        fresh.post(
            null,
            "2027-01-01",
            ADJUSTMENT,
            listOf(
                line("Assets:Bank", DEBIT, 50_000 * PAISE_PER_RUPEE),
                line("Equity:Opening Balances", CREDIT, 50_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(fresh.netWorth() == 50_000 * PAISE_PER_RUPEE, "E8 opening equity → net worth")
        expect(fresh.equityIdentityGap() == 0L, "E8 identity A−L = Q+I−E")
    }

    private fun e09Reversal(j: Journal) {
        val beforeCash = j.balance("Assets:Cash")
        val beforeFood = j.balance("Expenses:Food")
        val beforeNw = j.netWorth()
        val original = j.byKey.getValue("e2").guid
        j.void(original, "wrong amount", "2027-01-14")
        expect(
            j.balance("Assets:Cash") == beforeCash + 2_000 * PAISE_PER_RUPEE,
            "E9 cash restored to pre-entry",
        )
        expect(
            j.balance("Expenses:Food") == beforeFood - 2_000 * PAISE_PER_RUPEE,
            "E9 food net of reversal",
        )
        expect(j.netWorth() == beforeNw + 2_000 * PAISE_PER_RUPEE, "E9 reversal restores net worth")
        expect(j.isVoided(original), "E9 original reads as voided (derived)")
        // a retry of the same void is idempotent: it can never create a second
        // reversal (once-per-entry by key construction)
        val retry = j.void(original, "wrong amount", "2027-01-14")
        expect(retry.guid == j.reversalOf.getValue(original), "E9 void retry returns the existing reversal")
        expect(
            reversalsOf(j, original).size == 1,
            "E9 exactly one reversal exists (no double void)",
        )
        // and a different-payload second void is rejected as a duplicate key
        rejects<DuplicateKey>("E9 second void with new payload rejected") {
            j.void(original, "another reason", "2027-01-15")
        }
    }

    private fun e10Edit(j: Journal) {
        val original = j.byKey.getValue("e7").guid
        val cashBefore = j.balance("Assets:Cash")
        val foodBefore = j.balance("Expenses:Food")
        j.correct(
            original,
            listOf(
                line("Expenses:Food", DEBIT, 900 * PAISE_PER_RUPEE),
                line("Expenses:Household", DEBIT, 350 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 1_250 * PAISE_PER_RUPEE),
            ),
            date = "2027-01-15",
        )
        // net effect = the corrected entry only (original + mirror cancel):
        // mirror restores ₹1,000 to cash, the repost takes ₹1,250
        expect(
            j.balance("Assets:Cash") == cashBefore + 1_000 * PAISE_PER_RUPEE - 1_250 * PAISE_PER_RUPEE,
            "E10 cash shows the corrected amount only",
        )
        expect(
            j.balance("Expenses:Food") == foodBefore - 700 * PAISE_PER_RUPEE + 900 * PAISE_PER_RUPEE,
            "E10 food shows the corrected amount only",
        )
        expect(
            j.balance("Expenses:Household") == 300 * PAISE_PER_RUPEE - 300 * PAISE_PER_RUPEE + 350 * PAISE_PER_RUPEE,
            "E10 household shows the corrected amount only",
        )
        expect(j.isCorrected(original), "E10 original reads as corrected")
        expect(successorsOf(j, original).size == 1, "E10 exactly one successor entry linked")
        expect(j.equityIdentityGap() == 0L, "E10 identity holds")
    }

    private fun e11VoidSemantics(j: Journal) {
        // Voided entries REMAIN IN THE JOURNAL: the mirror cancels them
        // numerically. No balance query may exclude them, or the mirror would
        // double-count. "Voided" is a display state (derived), never a filter.
        val original = j.byKey.getValue("e4").guid
        val beforeNw = j.netWorth()
        j.void(original, "duplicate entry", "2027-01-16")
        expect(j.netWorth() == beforeNw + 1_500 * PAISE_PER_RUPEE, "E11 void cancels the financial effect")
        // both entries are still in history
        val guids = j.history().map { it.guid }.toSet()
        expect(original in guids, "E11 original retained in history")
        val reversal = j.reversalOf.getValue(original)
        expect(reversal in guids, "E11 counter-entry retained in history")
        expect(j.isVoided(original), "E11 voided display state derived")
    }

    private fun e12FxAverageCost(j: Journal) {
        // CORRECTED SPEC (weighted-average cost): open $100 @ ₹80; spend $10
        // when the rate is ₹85. The expense is ₹850 (transaction rate) but the
        // wallet releases only ₹800 of book — the ₹50 basis gain is realised
        // EXPLICITLY at the moment of spending.
        j.post(
            "e12a",
            "2027-01-17",
            TRANSFER,
            listOf(
                Line("Assets:USD Wallet", DEBIT, 10_000, "USD", 8_000 * PAISE_PER_RUPEE),
                line("Assets:Bank", CREDIT, 8_000 * PAISE_PER_RUPEE),
            ),
        )
        val beforeNw = j.netWorth()
        j.fxExpense("2027-01-18", "Assets:USD Wallet", "Expenses:Food", 1_000, rate(85), key = "e12b")
        val (n, b) = j.book("Assets:USD Wallet")
        expect(
            n == 9_000L && b == 7_200 * PAISE_PER_RUPEE,
            "E12 wallet book $90/₹7,200, got ${'$'}${n / 100.0}/${rs(b)}",
        )
        expect(
            j.balance("FX:Realised gain") == 50 * PAISE_PER_RUPEE,
            "E12 ₹50 realised at spend (was missing in v1)",
        )
        expect(
            j.netWorth() - beforeNw == -800 * PAISE_PER_RUPEE,
            "E12 net worth −₹800 of book value (₹850 groceries − ₹50 realised FX gain)",
        )
        // market view is DERIVED and DISCLOSED, never journalled (MVP policy):
        val market = (Rational.of(9_000) * rate(85)).toLongExact()
        val unrealised = market - b
        expect(unrealised == 450 * PAISE_PER_RUPEE, "E12 unrealised ₹450 disclosed, not booked")
        // realise: sell the remaining $90 at 85
        val nw = j.netWorth()
        j.fxSell("2027-01-19", "Assets:USD Wallet", "Assets:Bank", 9_000, rate(85), key = "e12c")
        expect(j.book("Assets:USD Wallet") == 0L to 0L, "E12 wallet emptied")
        expect(
            j.balance("FX:Realised gain") == 500 * PAISE_PER_RUPEE,
            "E12 total realised gain ₹500 (50 + 450)",
        )
        expect(
            j.netWorth() - nw == 450 * PAISE_PER_RUPEE,
            "E12 sale converts unrealised into realised ₹450",
        )
        expect(j.equityIdentityGap() == 0L, "E12 identity holds")
    }

    private fun e13InvalidEntries(j: Journal) {
        rejects<ValidationFailure>("E13 zero amount") {
            j.post(
                "e13a",
                "2027-01-20",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 0),
                    line("Assets:Cash", CREDIT, 0),
                ),
            )
        }
        rejects<ValidationFailure>("E13 negative amount") {
            j.post(
                "e13b",
                "2027-01-20",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, -100),
                    line("Assets:Cash", CREDIT, 100),
                ),
            )
        }
        rejects<ValidationFailure>("E13 unbalanced") {
            j.post(
                "e13c",
                "2027-01-20",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 100 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 90 * PAISE_PER_RUPEE),
                ),
            )
        }
        rejects<ValidationFailure>("E13 unknown account") {
            j.post(
                "e13d",
                "2027-01-20",
                EXPENSE,
                listOf(
                    line("Expenses:Nope", DEBIT, 100 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 100 * PAISE_PER_RUPEE),
                ),
            )
        }
        rejects<ValidationFailure>("E13 self-transfer") {
            j.post(
                "e13e",
                "2027-01-20",
                TRANSFER,
                listOf(
                    line("Assets:Cash", DEBIT, 100 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 100 * PAISE_PER_RUPEE),
                ),
            )
        }
        rejects<ValidationFailure>("E13 extra unbalanced line") {
            j.post(
                "e13f",
                "2027-01-20",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 100 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 100 * PAISE_PER_RUPEE),
                    line("Liabilities:CC", CREDIT, 50 * PAISE_PER_RUPEE),
                ),
            )
        }
    }

    private fun e14Duplicate(j: Journal) {
        fun payload() =
            j.post(
                "same-key",
                "2027-01-21",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 300 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 300 * PAISE_PER_RUPEE),
                ),
            )
        val first = payload()
        val again = payload() // same key, same payload -> idempotent, no double post
        expect(again.guid == first.guid, "E14 retry returns the original entry")
        val foodBefore = j.balance("Expenses:Food")
        rejects<DuplicateKey>("E14 key reuse with new payload") {
            j.post(
                "same-key",
                "2027-01-21",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 999 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 999 * PAISE_PER_RUPEE),
                ),
            )
        }
        expect(j.balance("Expenses:Food") == foodBefore, "E14 no duplicate posting created")
    }

    private fun e15Atomicity(j: Journal) {
        val snapshot = journalSizeAndNetWorth(j) to journalSnapshot15(j)
        // a posting that fails validation at ANY line must leave nothing behind
        rejects<ValidationFailure>("E15 rejected entry") {
            j.post(
                "e15",
                "2027-01-22",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 100 * PAISE_PER_RUPEE),
                    line("Assets:Cash", CREDIT, 50 * PAISE_PER_RUPEE), // unbalanced
                ),
            )
        }
        val after = journalSizeAndNetWorth(j) to journalSnapshot15(j)
        expect(snapshot == after, "E15 journal byte-identical after rejection")
    }

    // E16–E33 — the extended set required by the Phase 0.1 directive ------

    private fun e16PartialRefund(j: Journal) {
        val cashBefore = j.balance("Assets:Cash")
        j.post(
            "e16a",
            "2027-02-01",
            EXPENSE,
            listOf(
                line("Expenses:Transport", DEBIT, 2_000 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 2_000 * PAISE_PER_RUPEE),
            ),
        )
        val cashAfterPurchase = j.balance("Assets:Cash")
        expect(
            cashAfterPurchase == cashBefore - 2_000 * PAISE_PER_RUPEE,
            "E16 purchase reduces cash by ₹2,000",
        )
        val d =
            delta(j) {
                j.refund(
                    "2027-02-02",
                    j.byKey.getValue("e16a").guid,
                    "Assets:Cash",
                    800 * PAISE_PER_RUPEE,
                    key = "e16b",
                )
            }
        expect(d == 800 * PAISE_PER_RUPEE, "E16 partial refund raises net worth by ₹800")
        expect(j.balance("Expenses:Transport") == 1_200 * PAISE_PER_RUPEE, "E16 transport net ₹1,200")
        expect(
            j.balance("Assets:Cash") == cashAfterPurchase + 800 * PAISE_PER_RUPEE,
            "E16 cash net −₹1,200 vs before",
        )
    }

    private fun e17MultipleRefunds(j: Journal) {
        val original = j.byKey.getValue("e16a").guid
        j.refund("2027-02-03", original, "Assets:Cash", 500 * PAISE_PER_RUPEE, key = "e17a")
        expect(j.balance("Expenses:Transport") == 700 * PAISE_PER_RUPEE, "E17 two refunds leave ₹700 net")
        // third refund of ₹700 would exceed the remaining ₹700? exactly equal ok:
        j.refund("2027-02-04", original, "Assets:Cash", 700 * PAISE_PER_RUPEE, key = "e17b")
        expect(j.balance("Expenses:Transport") == 0L, "E17 fully refunded net ₹0")
        rejects<RefundExceeded>("E17 refund beyond remaining rejected") {
            j.refund("2027-02-05", original, "Assets:Cash", 1 * PAISE_PER_RUPEE, key = "e17c")
        }
    }

    private fun e18RefundAfterCardPayment(j: Journal) {
        val ccBefore = j.balance("Liabilities:CC")
        j.post(
            "e18a",
            "2027-02-06",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, 1_500 * PAISE_PER_RUPEE),
                line("Liabilities:CC", CREDIT, 1_500 * PAISE_PER_RUPEE),
            ),
        )
        j.post(
            "e18b",
            "2027-02-07",
            TRANSFER,
            listOf(
                line("Liabilities:CC", DEBIT, 1_500 * PAISE_PER_RUPEE),
                line("Assets:Bank", CREDIT, 1_500 * PAISE_PER_RUPEE),
            ),
        )
        expect(
            j.balance("Liabilities:CC") == ccBefore,
            "E18 purchase + repayment: card back where it started",
        )
        val d =
            delta(j) {
                j.refund(
                    "2027-02-08",
                    j.byKey.getValue("e18a").guid,
                    "Liabilities:CC",
                    1_500 * PAISE_PER_RUPEE,
                    key = "e18c",
                )
            }
        expect(
            j.balance("Liabilities:CC") == ccBefore - 1_500 * PAISE_PER_RUPEE,
            "E18 refund after full payment → card CREDIT balance (displayed as money the card owes the user)",
        )
        expect(d == 1_500 * PAISE_PER_RUPEE, "E18 refund raises net worth by ₹1,500")
    }

    private fun e19Cashback(j: Journal) {
        val before = j.balance("Liabilities:CC") // −3,000: card owes the user
        val d =
            delta(j) {
                j.post(
                    "e19",
                    "2027-02-09",
                    INCOME,
                    listOf(
                        line("Liabilities:CC", DEBIT, 100 * PAISE_PER_RUPEE),
                        line("Income:Cashback", CREDIT, 100 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(
            j.balance("Liabilities:CC") == before - 100 * PAISE_PER_RUPEE,
            "E19 cashback debits the card (the card owes ₹100 more)",
        )
        expect(j.balance("Income:Cashback") == 100 * PAISE_PER_RUPEE, "E19 cashback is income (policy)")
        expect(d == 100 * PAISE_PER_RUPEE, "E19 cashback raises net worth by ₹100")
    }

    private fun e20CcFeesAndInterest(j: Journal) {
        val ccBefore = j.balance("Liabilities:CC")
        val d =
            delta(j) {
                j.post(
                    "e20",
                    "2027-02-10",
                    EXPENSE,
                    listOf(
                        line("Expenses:CC Fees", DEBIT, 500 * PAISE_PER_RUPEE),
                        line("Expenses:Interest", DEBIT, 812 * PAISE_PER_RUPEE),
                        line("Liabilities:CC", CREDIT, 1_312 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == -1_312 * PAISE_PER_RUPEE, "E20 fees + interest reduce net worth immediately")
        expect(
            j.balance("Liabilities:CC") == ccBefore + 1_312 * PAISE_PER_RUPEE,
            "E20 fees are added to the card balance",
        )
    }

    private fun e21LoanDraw(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e21",
                    "2027-02-11",
                    TRANSFER,
                    listOf(
                        line("Assets:Bank", DEBIT, 500_000 * PAISE_PER_RUPEE),
                        line("Liabilities:Home Loan", CREDIT, 500_000 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == 0L, "E21 borrowing does not change net worth")
        expect(j.balance("Liabilities:Home Loan") == 500_000 * PAISE_PER_RUPEE, "E21 loan owed ₹5,00,000")
    }

    private fun e22LoanEmi(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e22",
                    "2027-03-05",
                    EXPENSE,
                    listOf(
                        line("Liabilities:Home Loan", DEBIT, 8_200 * PAISE_PER_RUPEE),
                        line("Expenses:Interest", DEBIT, 1_800 * PAISE_PER_RUPEE),
                        line("Assets:Bank", CREDIT, 10_000 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(
            j.balance("Liabilities:Home Loan") == 491_800 * PAISE_PER_RUPEE,
            "E22 principal reduced to ₹4,91,800",
        )
        expect(d == -1_800 * PAISE_PER_RUPEE, "E22 only the interest part reduces net worth")
    }

    private fun e23ExtraPrincipalRepayment(j: Journal) {
        val before = j.balance("Liabilities:Home Loan")
        j.post(
            "e23",
            "2027-03-20",
            TRANSFER,
            listOf(
                line("Liabilities:Home Loan", DEBIT, 50_000 * PAISE_PER_RUPEE),
                line("Assets:Bank", CREDIT, 50_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(
            j.balance("Liabilities:Home Loan") == before - 50_000 * PAISE_PER_RUPEE,
            "E23 extra principal payment reduces the loan",
        )
        expect(j.netWorth() > 0, "E23 net worth positive throughout")
    }

    private fun e24FxBuyAndSell(j: Journal) {
        // buy $200 as two lots at different rates, then sell $100 at a gain
        j.fxBuy("2027-03-21", "Assets:Bank", "Assets:USD Wallet", 10_000, rate(82), key = "e24a")
        j.fxBuy("2027-03-22", "Assets:Bank", "Assets:USD Wallet", 10_000, rate(80), key = "e24b")
        val (n, b) = j.book("Assets:USD Wallet")
        expect(
            n == 20_000L && b == 16_200 * PAISE_PER_RUPEE,
            "E24 book $200/₹16,200 (weighted average ₹81), got ${'$'}${n / 100.0}/${rs(b)}",
        )
        val d =
            delta(j) {
                j.fxSell("2027-03-23", "Assets:USD Wallet", "Assets:Bank", 10_000, rate(84), key = "e24c")
            }
        // sell $100 at 84 = ₹8,400; released at average 81 = ₹8,100 → gain ₹300
        expect(d == 300 * PAISE_PER_RUPEE, "E24 conversion raises net worth by the FX gain")
        val (n2, b2) = j.book("Assets:USD Wallet")
        expect(
            n2 == 10_000L && b2 == 8_100 * PAISE_PER_RUPEE,
            "E24 remaining $100 at average ₹8,100",
        )
        j.checkFxConsistency()
    }

    private fun e25FxLoss(j: Journal) {
        // sell the remaining $100 at 79 (below the ₹81 average) → realised loss
        val d =
            delta(j) {
                j.fxSell("2027-03-24", "Assets:USD Wallet", "Assets:Bank", 10_000, rate(79), key = "e25")
            }
        expect(
            j.balance("FX:Realised loss") == 200 * PAISE_PER_RUPEE,
            "E24+E25: loss ₹200 booked explicitly",
        )
        expect(d == -200 * PAISE_PER_RUPEE, "E25 conversion at a loss reduces net worth")
        expect(j.book("Assets:USD Wallet") == 0L to 0L, "E25 wallet emptied")
        j.checkFxConsistency()
    }

    private fun e26FxPurchaseJpy(j: Journal) {
        // exponent-0 currency: a JPY wallet. ¥100,000 bought at ₹0.58/¥;
        // ¥10,000 spent when the rate is ₹0.60/¥.
        j.post(
            "e26a",
            "2027-03-25",
            TRANSFER,
            listOf(
                Line("Assets:JPY Wallet", DEBIT, 100_000, "JPY", 58_000 * PAISE_PER_RUPEE),
                line("Assets:Bank", CREDIT, 58_000 * PAISE_PER_RUPEE),
            ),
        )
        val foodBefore = j.balance("Expenses:Food")
        val gainBefore = j.balance("FX:Realised gain")
        j.fxExpense("2027-03-26", "Assets:JPY Wallet", "Expenses:Food", 10_000, rate(60), key = "e26b")
        expect(
            j.balance("Expenses:Food") - foodBefore == 6_000 * PAISE_PER_RUPEE,
            "E26 ¥10,000 expense = ₹6,000 at the transaction rate",
        )
        val (n, b) = j.book("Assets:JPY Wallet")
        expect(
            n == 90_000L && b == 52_200 * PAISE_PER_RUPEE,
            "E26 JPY book ¥90,000/₹52,200, got ¥$n/${rs(b)}",
        )
        expect(
            j.balance("FX:Realised gain") - gainBefore == 200 * PAISE_PER_RUPEE,
            "E26 ₹200 realised: expense ₹6,000 vs release ₹5,800",
        )
        j.checkFxConsistency()
    }

    private fun e27FxRefund(j: Journal) {
        // open a fresh USD wallet, buy at 80, spend $10 at 85, refund $10 at 90
        j.fxBuy("2027-04-01", "Assets:Bank", "Assets:USD Wallet", 10_000, rate(80), key = "e27a")
        val purchase = j.fxExpense("2027-04-02", "Assets:USD Wallet", "Expenses:Food", 1_000, rate(85), key = "e27b")
        val foodWithPurchase = j.balance("Expenses:Food")
        val d =
            delta(j) {
                j.fxRefund("2027-04-03", purchase.guid, "Assets:USD Wallet", 1_000, rate(90), key = "e27c")
            }
        // the expense is fully reversed at its original rate (₹850); the $10
        // re-enters the wallet as a new lot worth ₹900 → ₹50 explicit FX gain
        expect(
            j.balance("Expenses:Food") == foodWithPurchase - 850 * PAISE_PER_RUPEE,
            "E27 expense reversed at the original rate",
        )
        val (n, b) = j.book("Assets:USD Wallet")
        expect(
            n == 10_000L && b == 8_100 * PAISE_PER_RUPEE,
            "E27 wallet $100/₹8,100 (returned lot at ₹90), got ${'$'}${n / 100.0}/${rs(b)}",
        )
        expect(d == 900 * PAISE_PER_RUPEE, "E27 net worth +₹900 (₹850 reversal + ₹50 FX gain)")
        j.checkFxConsistency()
    }

    private fun e28ReconciliationShortage(j: Journal) {
        // counted cash ₹150 less than the ledger says
        val d =
            delta(j) {
                j.post(
                    "e28",
                    "2027-04-04",
                    ADJUSTMENT,
                    listOf(
                        line("Expenses:Reconciliation", DEBIT, 150 * PAISE_PER_RUPEE),
                        line("Assets:Cash", CREDIT, 150 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == -150 * PAISE_PER_RUPEE, "E28 shortage reduces net worth by ₹150")
        expect(
            j.balance("Expenses:Reconciliation") == 150 * PAISE_PER_RUPEE,
            "E28 shortage visible as an expense with a reason",
        )
    }

    private fun e29ReconciliationExcess(j: Journal) {
        val d =
            delta(j) {
                j.post(
                    "e29",
                    "2027-04-05",
                    ADJUSTMENT,
                    listOf(
                        line("Assets:Cash", DEBIT, 70 * PAISE_PER_RUPEE),
                        line("Income:Reconciliation", CREDIT, 70 * PAISE_PER_RUPEE),
                    ),
                )
            }
        expect(d == 70 * PAISE_PER_RUPEE, "E29 excess raises net worth by ₹70")
        expect(
            j.balance("Income:Reconciliation") == 70 * PAISE_PER_RUPEE,
            "E29 excess visible as income with a reason",
        )
    }

    private fun e30NegativeBalances(j: Journal) {
        // assets may go negative (overdraft reality): data is data; the UI
        // warns, the model allows and keeps reporting honestly
        val cashBefore = j.balance("Assets:Cash")
        j.post(
            "e30",
            "2027-04-06",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, 4_000 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 4_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(j.balance("Assets:Cash") == cashBefore - 4_000 * PAISE_PER_RUPEE, "E30 the balance is what it is")
        expect(j.balance("Assets:Cash") < 0, "E30 asset balance may be negative")
        // a liability may show a credit balance (E18 already proved it)
        expect(j.equityIdentityGap() == 0L, "E30 identity holds with negatives")
    }

    private fun e31AccountClosing(j: Journal) {
        // closing an account requires a ZERO balance; the app blocks closure
        // while money remains and offers a final adjustment entry
        val j2 = Journal()
        j2.addAccount("Assets:Cash", AccountType.ASSET)
        j2.addAccount("Equity:Opening Balances", AccountType.EQUITY)
        j2.addAccount("Equity:Closing Balances", AccountType.EQUITY)
        j2.post(
            null,
            "2027-01-01",
            ADJUSTMENT,
            listOf(
                line("Assets:Cash", DEBIT, 1_000 * PAISE_PER_RUPEE),
                line("Equity:Opening Balances", CREDIT, 1_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(j2.balance("Assets:Cash") != 0L, "E31 closure blocked: balance is non-zero")
        // the final adjustment records where the remaining money went
        j2.post(
            null,
            "2027-01-02",
            ADJUSTMENT,
            listOf(
                line("Equity:Closing Balances", DEBIT, 1_000 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 1_000 * PAISE_PER_RUPEE),
            ),
        )
        expect(j2.balance("Assets:Cash") == 0L, "E31 after the closing adjustment the balance is zero → closable")
        expect(j2.netWorth() == 0L, "E31 closing a book leaves net worth zero")
    }

    private fun e32DateChangeAcrossPeriods(j: Journal) {
        // changing a posted entry's date = void + repost with the new date;
        // totals stay identical, but period reports shift correctly
        val original = j.byKey.getValue("e30").guid
        val foodBefore = j.balance("Expenses:Food")
        j.void(original, "date was wrong — belongs to March", "2027-04-07")
        j.post(
            "e32",
            "2027-03-31",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, 4_000 * PAISE_PER_RUPEE),
                line("Assets:Cash", CREDIT, 4_000 * PAISE_PER_RUPEE),
            ),
            supersedes = original,
        )
        expect(
            j.balance("Expenses:Food") == foodBefore,
            "E32 total expense unchanged by the date correction",
        )
        // the original + mirror (both dated April) cancel inside April:
        val aprilFood = signedFoodSumForMonth(j, "2027-04")
        val marchFood = foodDebitsForMonth(j, "2027-03", unlinkedOnly = true)
        expect(aprilFood == 0L, "E32 the corrected pair nets to zero in April")
        expect(marchFood > 0, "E32 the corrected entry reports in March")
        expect(j.isCorrected(original), "E32 audit trail keeps both dates")
    }

    private fun e33RoundingResidual(j: Journal) {
        // $9.99 bought at ₹83.455/$ (base ₹833.72 after half-up), then spent as
        // a 3-way split of ¥-style minor units: 333+333+333 cents. Each part's
        // base rounds to ₹277.91 (₹833.73 total) — one paisa more than the
        // wallet's ₹833.72 release. The residual posts to FX:Rounding; it
        // never vanishes and never blocks the entry.
        val j2 = Journal()
        j2.addAccount("Assets:Bank", AccountType.ASSET)
        j2.addAccount("Assets:USD Wallet", AccountType.ASSET, "USD")
        j2.addAccount("Equity:Opening Balances", AccountType.EQUITY)
        j2.addAccount("Expenses:Food", AccountType.EXPENSE)
        j2.addAccount("Expenses:Household", AccountType.EXPENSE)
        j2.addAccount("Expenses:Transport", AccountType.EXPENSE)
        j2.addAccount("FX:Rounding", AccountType.INCOME)
        j2.post(
            null,
            "2027-05-01",
            ADJUSTMENT,
            listOf(
                line("Assets:Bank", DEBIT, 10_000 * PAISE_PER_RUPEE),
                line("Equity:Opening Balances", CREDIT, 10_000 * PAISE_PER_RUPEE),
            ),
        )
        val r = rate(83455, 1000) // 83.455 paise per USD cent (₹83.455/$)
        j2.fxBuy("2027-05-02", "Assets:Bank", "Assets:USD Wallet", 999, r, key = "e33a")
        val (n, b) = j2.book("Assets:USD Wallet")
        expect(n == 999L && b == 83_372L, "E33 buy $9.99 → book 999 cents / ₹833.72, got $n/$b")
        val (release, gain) = j2.fxOutflow("Assets:USD Wallet", 999, r)
        expect(release == 83_372L && gain == 0L, "E33 full release at the same rate: no FX gain")
        // the split's independently rounded legs total one paisa more
        val part = (Rational.of(333) * r).roundHalfUp() // 27,791 paise per part
        expect(part == 27_791L, "E33 each split part rounds to ₹277.91")
        j2.post(
            "e33b",
            "2027-05-03",
            EXPENSE,
            listOf(
                line("Expenses:Food", DEBIT, part),
                line("Expenses:Household", DEBIT, part),
                line("Expenses:Transport", DEBIT, part),
                Line("Assets:USD Wallet", CREDIT, 999, "USD", 83_372),
                line("FX:Rounding", CREDIT, 1),
            ),
        )
        expect(j2.balance("FX:Rounding") == 1L, "E33 the one-paise residual is journalled, not lost")
        expect(j2.book("Assets:USD Wallet") == 0L to 0L, "E33 wallet emptied")
        expect(j2.equityIdentityGap() == 0L, "E33 identity holds")
        j2.checkFxConsistency()
    }

    // The list, in shared-journal order — names are byte-identical to the
    // Python harness (they are the verification output).
    val EXAMPLES: List<Pair<String, (Journal) -> Unit>> =
        listOf(
            "E1  income ₹10,000 salary to bank" to ::e01IncomeSalary,
            "E2  expense ₹2,000 groceries from cash" to ::e02ExpenseCash,
            "E3  transfer ₹3,000 bank→cash (net-worth invariant)" to ::e03TransferInvariant,
            "E4  credit-card purchase ₹1,500 (net worth −1,500)" to ::e04CreditCardPurchase,
            "E5  credit-card repayment ₹1,500 (net-worth neutral)" to ::e05CcRepayment,
            "E6  refund before payment" to ::e06RefundBeforePayment,
            "E7  split ₹1,000 = ₹700 + ₹300" to ::e07Split,
            "E8  opening balance ₹50,000" to ::e08OpeningBalance,
            "E9  reversal (exact opposite; no double reversal)" to ::e09Reversal,
            "E10 edit = void + repost (audit trail kept)" to ::e10Edit,
            "E11 void stays in the journal (mirror cancels)" to ::e11VoidSemantics,
            "E12 FX weighted-average cost ($ wallet @80/85)" to ::e12FxAverageCost,
            "E13 zero/negative/unbalanced/self-transfer rejected" to ::e13InvalidEntries,
            "E14 duplicate idempotency key" to ::e14Duplicate,
            "E15 interrupted/rejected write leaves no partial state" to ::e15Atomicity,
            "E16 partial refund ₹800 of ₹2,000" to ::e16PartialRefund,
            "E17 multiple refunds capped at refundable" to ::e17MultipleRefunds,
            "E18 refund after full card repayment (credit balance)" to ::e18RefundAfterCardPayment,
            "E19 credit-card cashback as income" to ::e19Cashback,
            "E20 CC fees and interest on the card" to ::e20CcFeesAndInterest,
            "E21 loan draw ₹5,00,000 (net-worth neutral)" to ::e21LoanDraw,
            "E22 loan EMI split principal/interest" to ::e22LoanEmi,
            "E23 extra principal repayment" to ::e23ExtraPrincipalRepayment,
            "E24 FX buy two lots, sell at gain (average cost)" to ::e24FxBuyAndSell,
            "E25 FX sell at loss (explicit loss posting)" to ::e25FxLoss,
            "E26 JPY exponent-0 purchase" to ::e26FxPurchaseJpy,
            "E27 foreign-currency refund (original-rate reversal)" to ::e27FxRefund,
            "E28 cash reconciliation shortage" to ::e28ReconciliationShortage,
            "E29 cash reconciliation excess" to ::e29ReconciliationExcess,
            "E30 negative balances allowed" to ::e30NegativeBalances,
            "E31 account closing requires zero balance" to ::e31AccountClosing,
            "E32 date change across periods = void + repost" to ::e32DateChangeAcrossPeriods,
            "E33 rounding residual posts to FX:Rounding" to ::e33RoundingResidual,
        )

    /** The global invariant check run() performs after the loop. */
    fun globalInvariants(j: Journal) {
        expect(j.equityIdentityGap() == 0L, "identity gap must be 0")
        expect(
            j.history().all { t ->
                val dr = t.postings.filter { it.side == DEBIT }.sumOf { it.amountBase }
                val cr = t.postings.filter { it.side == CREDIT }.sumOf { it.amountBase }
                dr == cr
            },
            "every entry balances",
        )
        j.checkFxConsistency()
    }

    /**
     * Run every example in order on one shared journal, printing the exact
     * Python harness lines. Returns (pass, fail).
     */
    fun run(
        j: Journal,
        printer: (String) -> Unit,
    ): Pair<Int, Int> {
        var passed = 0
        var failed = 0
        for ((name, fn) in EXAMPLES) {
            try {
                fn(j)
                printer("  PASS  $name")
                passed++
            } catch (e: Throwable) {
                printer("  FAIL  $name")
                printer("        ${e::class.simpleName}: ${e.message}")
                failed++
            }
        }
        // global invariants over the fully loaded journal
        try {
            globalInvariants(j)
            printer("  PASS  global: accounting equation + INV-1 + FX consistency")
            passed++
        } catch (e: ModelError) {
            printer("  FAIL  global invariants: $e")
            failed++
        } catch (e: AssertionError) {
            printer("  FAIL  global invariants: ${e.message}")
            failed++
        }
        return passed to failed
    }
}
