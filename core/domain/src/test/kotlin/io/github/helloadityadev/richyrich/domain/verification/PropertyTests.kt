package io.github.helloadityadev.richyrich.domain.verification

import io.github.helloadityadev.richyrich.domain.engine.DuplicateKey
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.engine.ModelError
import io.github.helloadityadev.richyrich.domain.engine.Rational
import io.github.helloadityadev.richyrich.domain.engine.RecurringBook
import io.github.helloadityadev.richyrich.domain.engine.RecurringPayload
import io.github.helloadityadev.richyrich.domain.engine.RefundExceeded
import io.github.helloadityadev.richyrich.domain.engine.ValidationFailure
import io.github.helloadityadev.richyrich.domain.engine.monthEndClamp
import io.github.helloadityadev.richyrich.domain.engine.rate
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.ADJUSTMENT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import io.github.helloadityadev.richyrich.domain.model.TxnType.TRANSFER

/**
 * The P01–P12 property-based invariant port: randomised journals generated
 * with the FIXED seed 20261217 (bit-exact MT19937 parity with the Python
 * harness via [PythonRandom]) and the specification's global properties
 * asserted after every step.
 */
@Suppress("TooManyFunctions") // one function per spec property (P01–P12) + run plumbing
object PropertyTests {
    const val SEED = 20261217L // fixed: every run is reproducible

    private fun fresh(): Journal {
        val j = Journal()
        j.addAccount("Assets:Bank", AccountType.ASSET)
        j.addAccount("Assets:Cash", AccountType.ASSET)
        j.addAccount("Assets:USD Wallet", AccountType.ASSET, "USD")
        j.addAccount("Liabilities:CC", AccountType.LIABILITY)
        j.addAccount("Income:Salary", AccountType.INCOME)
        j.addAccount("Income:Cashback", AccountType.INCOME)
        j.addAccount("Expenses:Food", AccountType.EXPENSE)
        j.addAccount("Expenses:Transport", AccountType.EXPENSE)
        j.addAccount("Equity:Opening Balances", AccountType.EQUITY)
        j.addAccount("FX:Realised gain", AccountType.INCOME)
        j.addAccount("FX:Realised loss", AccountType.EXPENSE)
        j.addAccount("FX:Rounding", AccountType.INCOME)
        // opening balances so expenses have something to draw from
        for ((account, amount) in listOf(
            "Assets:Bank" to 500_000 * PAISE_PER_RUPEE,
            "Assets:Cash" to 50_000 * PAISE_PER_RUPEE,
        )) {
            j.post(
                null,
                "2027-01-01",
                ADJUSTMENT,
                listOf(
                    line(account, DEBIT, amount),
                    line("Equity:Opening Balances", CREDIT, amount),
                ),
            )
        }
        return j
    }

    private fun randomDate(rng: PythonRandom): String {
        val month = rng.randint(1, 12)
        val day = rng.randint(1, 28)
        return "2027-%02d-%02d".format(month, day)
    }

    private fun p01(rng: PythonRandom) {
        // INV-1: every journal entry balances, in the base currency, always.
        val j = fresh()
        for (i in 0 until 200) {
            val kind = rng.choice(listOf("income", "expense_cc", "expense_cash", "transfer", "void"))
            when (kind) {
                "income" -> {
                    val amt = rng.randint(1, 100_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        INCOME,
                        listOf(
                            line("Assets:Bank", DEBIT, amt),
                            line("Income:Salary", CREDIT, amt),
                        ),
                    )
                }

                "expense_cash" -> {
                    val amt = rng.randint(1, 20_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Food", DEBIT, amt),
                            line("Assets:Cash", CREDIT, amt),
                        ),
                    )
                }

                "expense_cc" -> {
                    val amt = rng.randint(1, 30_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Transport", DEBIT, amt),
                            line("Liabilities:CC", CREDIT, amt),
                        ),
                    )
                }

                "transfer" -> {
                    val amt = rng.randint(1, 10_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        TRANSFER,
                        listOf(
                            line("Assets:Cash", DEBIT, amt),
                            line("Assets:Bank", CREDIT, amt),
                        ),
                    )
                }

                else -> {
                    val posts =
                        j
                            .history()
                            .filter { it.txnType == EXPENSE && !j.isVoided(it.guid) }
                    if (posts.isNotEmpty()) {
                        try {
                            j.void(rng.choice(posts).guid, "random void", randomDate(rng))
                        } catch (_: ModelError) {
                            // defensive: double-void attempts are rejected
                        }
                    }
                }
            }
            for (t in j.history()) {
                val dr = t.postings.filter { it.side == DEBIT }.sumOf { it.amountBase }
                val cr = t.postings.filter { it.side == CREDIT }.sumOf { it.amountBase }
                expect(dr == cr, "unbalanced entry ${t.guid}: $dr != $cr")
            }
        }
        expect(j.equityIdentityGap() == 0L, "identity must hold after 200 events")
    }

    private fun p02(rng: PythonRandom) {
        // Any valid single-currency transfer leaves net worth unchanged.
        val j = fresh()
        for (i in 0 until 100) {
            val before = j.netWorth()
            val amt = rng.randint(1, 5_000)
            j.post(
                "k$i",
                randomDate(rng),
                TRANSFER,
                listOf(
                    line("Assets:Cash", DEBIT, amt),
                    line("Assets:Bank", CREDIT, amt),
                ),
            )
            expect(j.netWorth() == before, "transfer changed net worth")
        }
        // a "transfer" to the same account is not a transfer: rejected
        try {
            j.post(
                "bad",
                "2027-01-01",
                TRANSFER,
                listOf(
                    line("Assets:Cash", DEBIT, 100),
                    line("Assets:Cash", CREDIT, 100),
                ),
            )
            throw AssertionError("self-transfer accepted")
        } catch (_: ValidationFailure) {
            // expected
        }
    }

    private fun p03(rng: PythonRandom) {
        // A card purchase reduces net worth by its amount; the repayment
        // changes net worth by exactly zero.
        val j = fresh()
        for (i in 0 until 50) {
            val amt = rng.randint(1, 100_000)
            val before = j.netWorth()
            j.post(
                "buy$i",
                "2027-01-05",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, amt),
                    line("Liabilities:CC", CREDIT, amt),
                ),
            )
            expect(j.netWorth() == before - amt, "purchase must cost net worth")
            val beforePay = j.netWorth()
            j.post(
                "pay$i",
                "2027-01-06",
                TRANSFER,
                listOf(
                    line("Liabilities:CC", DEBIT, amt),
                    line("Assets:Bank", CREDIT, amt),
                ),
            )
            expect(j.netWorth() == beforePay, "repayment must be net-worth neutral")
        }
        expect(j.balance("Liabilities:CC") == 0L, "card fully repaid after 50 cycles")
    }

    private fun p04(rng: PythonRandom) {
        // A complete reversal produces the exact opposite financial effect.
        val j = fresh()
        for (i in 0 until 50) {
            val amt = rng.randint(1, 10_000)
            val snap = j.accounts.keys.associateWith { j.balance(it) } // BEFORE the entry
            val t =
                j.post(
                    "k$i",
                    "2027-02-05",
                    EXPENSE,
                    listOf(
                        line("Expenses:Transport", DEBIT, amt),
                        line("Assets:Cash", CREDIT, amt),
                    ),
                )
            j.void(t.guid, "reversal test", "2027-02-06")
            for (a in j.accounts.keys) {
                expect(j.balance(a) == snap.getValue(a), "entry + void did not restore $a")
            }
            // and the void cannot be repeated with a different payload
            try {
                j.void(t.guid, "different reason", "2027-02-07")
                throw AssertionError("double void accepted")
            } catch (_: ModelError) {
                // expected: DuplicateKey is a ModelError
            }
        }
    }

    private fun p05(rng: PythonRandom) {
        // Refunds can never exceed the refundable remaining amount.
        val j = fresh()
        for (i in 0 until 30) {
            val amt = rng.randint(1_000, 50_000)
            val t =
                j.post(
                    "k$i",
                    "2027-03-01",
                    EXPENSE,
                    listOf(
                        line("Expenses:Food", DEBIT, amt),
                        line("Assets:Cash", CREDIT, amt),
                    ),
                )
            var refunded = 0L
            var refundIndex = 0
            val refundCount = rng.randint(1, 4)
            while (refundIndex < refundCount) {
                val part = rng.randint(1, amt)
                if (refunded + part > amt) {
                    try {
                        j.refund("2027-03-02", t.guid, "Assets:Cash", part, key = "r$i-$refundIndex")
                        throw AssertionError("over-refund accepted")
                    } catch (e: RefundExceeded) {
                        break
                    }
                }
                j.refund("2027-03-02", t.guid, "Assets:Cash", part, key = "r$i-$refundIndex")
                refunded += part
                refundIndex++
            }
            // the category can never go below the refunded-away amount
            expect(j.balance("Expenses:Food") >= 0, "category over-refunded")
        }
    }

    private fun p06(rng: PythonRandom) {
        // FX accounts reconcile exactly under the average-cost policy, and
        // no money is created or destroyed anywhere in the journal.
        val j = fresh()
        val usdRates = listOf(80L, 82L, 84L, 79L, 85L, 81L)
        loop@ for (i in 0 until 60) {
            val action = rng.choice(listOf("buy", "spend", "sell"))
            val r = rate(rng.choice(usdRates))
            try {
                when (action) {
                    "buy" -> {
                        val native = rng.randint(1, 20_000)
                        j.fxBuy(randomDate(rng), "Assets:Bank", "Assets:USD Wallet", native, r, key = "k$i")
                    }

                    "spend" -> {
                        val native = rng.randint(1, 5_000)
                        j.fxExpense(randomDate(rng), "Assets:USD Wallet", "Expenses:Food", native, r, key = "k$i")
                    }

                    else -> {
                        val n = j.book("Assets:USD Wallet").first
                        if (n <= 0) continue@loop
                        val native = rng.randint(1, n)
                        j.fxSell(randomDate(rng), "Assets:USD Wallet", "Assets:Bank", native, r, key = "k$i")
                    }
                }
            } catch (_: ModelError) {
                continue@loop // e.g. insufficient book — fine, property still holds
            }
            j.checkFxConsistency()
            expect(j.equityIdentityGap() == 0L, "money created or destroyed")
        }
        j.checkFxConsistency()
        expect(j.equityIdentityGap() == 0L, "money created or destroyed (final)")
    }

    private fun p07(rng: PythonRandom) {
        // Duplicate idempotency keys can never create duplicate postings.
        val j = fresh()
        for (i in 0 until 50) {
            val amt = rng.randint(1, 5_000)
            val lines =
                listOf(
                    line("Expenses:Food", DEBIT, amt),
                    line("Assets:Cash", CREDIT, amt),
                )
            val first = j.post("dup$i", "2027-04-01", EXPENSE, lines)
            val snapshot = j.balance("Expenses:Food")
            // retry with the same payload -> same entry, nothing new
            val again = j.post("dup$i", "2027-04-01", EXPENSE, lines)
            expect(again.guid == first.guid, "retry must return the original entry")
            expect(j.balance("Expenses:Food") == snapshot, "retry must not add a posting")
            // same key, different payload -> rejected
            try {
                j.post(
                    "dup$i",
                    "2027-04-01",
                    EXPENSE,
                    listOf(
                        line("Expenses:Food", DEBIT, amt + 1),
                        line("Assets:Cash", CREDIT, amt + 1),
                    ),
                )
                throw AssertionError("key reuse with new payload accepted")
            } catch (_: DuplicateKey) {
                // expected
            }
            expect(j.balance("Expenses:Food") == snapshot, "rejected write must not mutate")
        }
    }

    private fun p08(rng: PythonRandom) {
        // A rejected write leaves the journal identical — verified by deep
        // comparison after every failure.
        val j = fresh()
        for (i in 0 until 50) {
            val amt = rng.randint(1, 5_000)
            j.post(
                "k$i",
                "2027-05-01",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, amt),
                    line("Assets:Cash", CREDIT, amt),
                ),
            )
            val snapshot = journalSizeAndNetWorth(j) to journalSnapshotP08(j)
            // attempt an invalid write (unbalanced)
            try {
                j.post(
                    "bad$i",
                    "2027-05-02",
                    EXPENSE,
                    listOf(
                        line("Expenses:Food", DEBIT, amt),
                        line("Assets:Cash", CREDIT, amt - 1),
                    ),
                )
                throw AssertionError("unbalanced entry accepted")
            } catch (_: ValidationFailure) {
                // expected
            }
            val after = journalSizeAndNetWorth(j) to journalSnapshotP08(j)
            expect(snapshot == after, "rejected write mutated the journal")
        }
    }

    private fun p09(rng: PythonRandom) {
        // Export → import reproduces identical balances and net worth.
        val j = fresh()
        for (i in 0 until 40) {
            val kind = rng.choice(listOf("income", "expense", "transfer", "cc"))
            val amt = rng.randint(1, 20_000)
            when (kind) {
                "income" -> {
                    j.post(
                        "k$i",
                        randomDate(rng),
                        INCOME,
                        listOf(
                            line("Assets:Bank", DEBIT, amt),
                            line("Income:Salary", CREDIT, amt),
                        ),
                    )
                }

                "expense" -> {
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Food", DEBIT, amt),
                            line("Assets:Cash", CREDIT, amt),
                        ),
                    )
                }

                "transfer" -> {
                    j.post(
                        "k$i",
                        randomDate(rng),
                        TRANSFER,
                        listOf(
                            line("Assets:Cash", DEBIT, amt),
                            line("Assets:Bank", CREDIT, amt),
                        ),
                    )
                }

                else -> {
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Transport", DEBIT, amt),
                            line("Liabilities:CC", CREDIT, amt),
                        ),
                    )
                }
            }
        }
        j.fxBuy("2027-06-01", "Assets:Bank", "Assets:USD Wallet", 15_000, rate(82), key = "fx")
        j.fxExpense("2027-06-02", "Assets:USD Wallet", "Expenses:Food", 2_000, rate(84), key = "fx2")
        val restored = Journal.import(j.export())
        for (a in j.accounts.keys) {
            expect(j.balance(a) == restored.balance(a), "balance drift on $a")
        }
        expect(j.netWorth() == restored.netWorth(), "net-worth drift")
        expect(j.book("Assets:USD Wallet") == restored.book("Assets:USD Wallet"), "book drift")
        expect(j.history().size == restored.history().size, "history length drift")
    }

    private fun p10(rng: PythonRandom) {
        // A rule materialises exactly once per date, even under retries —
        // including process-death simulations between materialise and confirm.
        val book = RecurringBook()
        val j = fresh()
        val payload =
            RecurringPayload(
                null,
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, 5_000 * PAISE_PER_RUPEE),
                    line("Assets:Bank", CREDIT, 5_000 * PAISE_PER_RUPEE),
                ),
            )
        for (month in 1..12) {
            val date = "2027-%02d-05".format(month)
            // simulate a crash-retry loop: materialise called 1–3 times
            repeat(rng.randint(1, 3).toInt()) { book.materialise("rent", date, payload) }
            // and confirm called 1–2 times (retry after process death)
            payload.key = "rent:$date"
            repeat(rng.randint(1, 2).toInt()) { book.confirm("rent", date, j) }
        }
        val instances = book.instances.values.filter { it.ruleId == "rent" }
        expect(instances.size == 12, "one instance per month, exactly")
        expect(instances.all { it.state == "confirmed" }, "all instances confirmed")
        val rentPosts =
            j
                .history()
                .filter { it.idempotencyKey?.startsWith("rent:") == true }
        expect(rentPosts.size == 12, "12 postings, got ${rentPosts.size}")
        expect(j.balance("Expenses:Food") == 12 * 5_000 * PAISE_PER_RUPEE, "rent posted 12 times")
        // month-end clamping: a rule on the 31st runs on 28/29/30-day months
        expect(monthEndClamp(31, 2027, 2) == "2027-02-28", "February clamp")
        expect(monthEndClamp(31, 2027, 4) == "2027-04-30", "April clamp")
        expect(monthEndClamp(31, 2027, 1) == "2027-01-31", "January no clamp")
        expect(monthEndClamp(30, 2027, 2) == "2027-02-28", "February clamp from 30")
    }

    // (kept for signature parity with the Python suite; the rng is unused here)
    @Suppress("UnusedPrivateMember")
    private fun p11(rng: PythonRandom) {
        // Balance queries include voided originals and their reversals —
        // the pair always nets to zero. This is the property the v1 wording
        // violated ('voided entries are excluded from balances'), which
        // would have double-counted the mirror entry.
        val j = fresh()
        val amt = 2_000 * PAISE_PER_RUPEE
        val t =
            j.post(
                "k",
                "2027-07-01",
                EXPENSE,
                listOf(
                    line("Expenses:Food", DEBIT, amt),
                    line("Assets:Cash", CREDIT, amt),
                ),
            )
        val cashBeforeVoid = j.balance("Assets:Cash")
        j.void(t.guid, "test", "2027-07-02")
        // both entries still contribute to the SAME balances: net zero effect
        expect(j.balance("Assets:Cash") == cashBeforeVoid + amt, "void must restore cash through the mirror entry")
        // the two entries together must net to zero on every account
        val reversalGuid = j.reversalOf.getValue(t.guid)
        for (a in j.accounts.keys) {
            var sum = 0L
            for (tx in j.history()) {
                if (tx.guid != t.guid && tx.guid != reversalGuid) continue
                for (p in tx.postings) {
                    if (p.account == a) {
                        sum += if (p.side == DEBIT) p.amountBase else -p.amountBase
                    }
                }
            }
            expect(sum == 0L, "void pair does not net to zero on $a")
        }
    }

    private fun p12(rng: PythonRandom) {
        // Net worth == equity + income − expenses, at all times, on random
        // journals (the accounting equation as an independent check).
        val j = fresh()
        for (i in 0 until 150) {
            val kind = rng.choice(listOf("income", "expense", "transfer", "cc", "void"))
            when (kind) {
                "income" -> {
                    val amt = rng.randint(1, 50_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        INCOME,
                        listOf(
                            line("Assets:Bank", DEBIT, amt),
                            line("Income:Salary", CREDIT, amt),
                        ),
                    )
                }

                "expense" -> {
                    val amt = rng.randint(1, 20_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Food", DEBIT, amt),
                            line("Assets:Cash", CREDIT, amt),
                        ),
                    )
                }

                "transfer" -> {
                    val amt = rng.randint(1, 10_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        TRANSFER,
                        listOf(
                            line("Assets:Cash", DEBIT, amt),
                            line("Assets:Bank", CREDIT, amt),
                        ),
                    )
                }

                "cc" -> {
                    val amt = rng.randint(1, 20_000)
                    j.post(
                        "k$i",
                        randomDate(rng),
                        EXPENSE,
                        listOf(
                            line("Expenses:Transport", DEBIT, amt),
                            line("Liabilities:CC", CREDIT, amt),
                        ),
                    )
                }

                else -> {
                    val posts =
                        j
                            .history()
                            .filter { it.txnType == EXPENSE && !j.isVoided(it.guid) }
                    if (posts.isNotEmpty()) {
                        try {
                            j.void(rng.choice(posts).guid, "x", randomDate(rng))
                        } catch (_: ModelError) {
                            // defensive: double-void attempts are rejected
                        }
                    }
                }
            }
            val q =
                j.accounts
                    .filterValues { it.type == AccountType.EQUITY }
                    .keys
                    .sumOf { j.balance(it) }
            val inc =
                j.accounts
                    .filterValues { it.type == AccountType.INCOME }
                    .keys
                    .sumOf { j.balance(it) }
            val exp =
                j.accounts
                    .filterValues { it.type == AccountType.EXPENSE }
                    .keys
                    .sumOf { j.balance(it) }
            expect(j.netWorth() == q + inc - exp, "net worth != equity + income − expenses")
        }
    }

    val PROPERTY_TESTS: List<Pair<String, (PythonRandom) -> Unit>> =
        listOf(
            "P01  INV-1: every entry balances (200 random events)" to ::p01,
            "P02  transfers preserve net worth; self-transfer rejected" to ::p02,
            "P03  CC purchase −NW / repayment neutral (50 cycles)" to ::p03,
            "P04  reversal is the exact opposite; no double void" to ::p04,
            "P05  refunds capped at refundable remaining" to ::p05,
            "P06  FX average-cost reconciliation; no money lost" to ::p06,
            "P07  idempotency keys never duplicate postings" to ::p07,
            "P08  rejected writes leave the journal identical" to ::p08,
            "P09  backup export/import round-trip identity" to ::p09,
            "P10  recurring materialisation once per date" to ::p10,
            "P11  voided pairs stay in balances and net to zero" to ::p11,
            "P12  net worth == equity + income − expenses" to ::p12,
        )

    /** Runs every property test, printing the exact Python harness lines. */
    fun run(printer: (String) -> Unit): Pair<Int, Int> {
        var passed = 0
        var failed = 0
        for ((name, fn) in PROPERTY_TESTS) {
            val rng = PythonRandom(SEED) // same seed per test → reproducible
            try {
                fn(rng)
                printer("  PASS  $name")
                passed++
            } catch (e: Throwable) {
                printer("  FAIL  $name")
                printer("        ${e::class.simpleName}: ${e.message}")
                failed++
            }
        }
        return passed to failed
    }
}
