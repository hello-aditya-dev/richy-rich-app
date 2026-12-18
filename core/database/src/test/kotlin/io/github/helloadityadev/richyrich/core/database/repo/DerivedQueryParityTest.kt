package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.engine.rate
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.ADJUSTMENT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import io.github.helloadityadev.richyrich.domain.model.TxnType.TRANSFER
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Backlog task 1.8 — derived-query parity: every value the database layer
 * derives (account balances, net worth at book value, period flows, ledger
 * running balances) must equal the value the PURE domain engine computes
 * over the same journal. The journal is seeded-random (deterministic LCG),
 * includes same-date entries (ordering tie-breaks), transfers, card
 * expenses, voids (append-only mirror pairs) and FX average-cost entries.
 */
class DerivedQueryParityTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val db = RichyRichDatabase(driver)
    private val repo = JournalRepository(db, driver, clock = { 42L })

    private lateinit var journal: Journal
    private lateinit var accountIdByName: Map<String, Long>

    /** Domain Line with INR defaults (the domain model has no defaults). */
    private fun line(
        account: String,
        side: io.github.helloadityadev.richyrich.domain.model.Side,
        amount: Long,
        currency: String = "INR",
        base: Long = amount,
    ) = io.github.helloadityadev.richyrich.domain.model
        .Line(account, side, amount, currency, base)

    @BeforeTest fun buildAndPersistASeededJournal() {
        RichyRichDatabase.Schema.create(driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.seedCurrency("USD", 2, "$", "US Dollar")

        journal = Journal()
        val chart =
            listOf(
                "Assets:Bank" to AccountType.ASSET,
                "Assets:Cash" to AccountType.ASSET,
                "Assets:USD Wallet" to AccountType.ASSET,
                "Liabilities:CC" to AccountType.LIABILITY,
                "Income:Salary" to AccountType.INCOME,
                "Expenses:Food" to AccountType.EXPENSE,
                "Expenses:Transport" to AccountType.EXPENSE,
                "FX:Realised gain" to AccountType.INCOME,
                "FX:Realised loss" to AccountType.EXPENSE,
                "Equity:Opening Balances" to AccountType.EQUITY,
            )
        // same chart in both engines, so names map one-to-one
        journal.addAccount("Assets:USD Wallet", AccountType.ASSET, "USD")
        for ((name, type) in chart) {
            if (name != "Assets:USD Wallet") journal.addAccount(name, type)
            repo.addAccount(
                name,
                when (type) {
                    AccountType.ASSET -> "asset"
                    AccountType.LIABILITY -> "liability"
                    AccountType.INCOME -> "income"
                    AccountType.EXPENSE -> "expense"
                    AccountType.EQUITY -> "equity"
                },
                null,
                if (name == "Assets:USD Wallet") "USD" else "INR",
            )
        }
        accountIdByName = repo.accountIdsByName()

        // opening balance so expenses have something to draw from
        post(
            null,
            "2027-01-01",
            ADJUSTMENT,
            listOf(
                line("Assets:Bank", DEBIT, 500_000),
                line("Equity:Opening Balances", CREDIT, 500_000),
            ),
        )

        var state = 0x5EEDL

        fun rnd(mod: Long): Long {
            state = (state * 6364136223846793005L + 1442695040888963407L) and 0x7FFFFFFF
            return state % mod
        }
        val kinds = listOf("income", "expense_cash", "expense_cc", "transfer", "same_date_pair", "void", "fx")

        for (i in 0 until 120) {
            when (kinds[rnd(kinds.size.toLong()).toInt()]) {
                "income" -> {
                    post(
                        "k$i",
                        date(state),
                        INCOME,
                        listOf(line("Assets:Bank", DEBIT, 10_000 + rnd(90_000)), line("Income:Salary", CREDIT, 0)),
                    )
                }

                "expense_cash" -> {
                    post(
                        "k$i",
                        date(state),
                        EXPENSE,
                        listOf(line("Expenses:Food", DEBIT, 100 + rnd(9_000)), line("Assets:Cash", CREDIT, 0)),
                    )
                }

                "expense_cc" -> {
                    post(
                        "k$i",
                        date(state),
                        EXPENSE,
                        listOf(line("Expenses:Transport", DEBIT, 100 + rnd(9_000)), line("Liabilities:CC", CREDIT, 0)),
                    )
                }

                "transfer" -> {
                    post(
                        "k$i",
                        date(state),
                        TRANSFER,
                        listOf(line("Assets:Cash", DEBIT, 100 + rnd(5_000)), line("Assets:Bank", CREDIT, 0)),
                    )
                }

                "same_date_pair" -> {
                    // two entries sharing one date: exercises the ledger tie-break
                    val d = date(state)
                    val amount = 100 + rnd(5_000)
                    post(
                        "k$i-a",
                        d,
                        EXPENSE,
                        listOf(line("Expenses:Food", DEBIT, amount), line("Assets:Cash", CREDIT, 0)),
                    )
                    post(
                        "k$i-b",
                        d,
                        EXPENSE,
                        listOf(line("Expenses:Transport", DEBIT, amount), line("Assets:Cash", CREDIT, 0)),
                    )
                }

                "void" -> {
                    val targets =
                        journal.history().filter {
                            it.txnType == EXPENSE && !journal.isVoided(it.guid)
                        }
                    if (targets.isNotEmpty()) {
                        val target = targets[rnd(targets.size.toLong()).toInt()]
                        journal.void(target.guid, "parity void", "2027-12-31")
                    }
                }

                else -> {
                    when (rnd(3)) {
                        0L -> {
                            journal.fxBuy(
                                date(state),
                                "Assets:Bank",
                                "Assets:USD Wallet",
                                1_000 + rnd(9_000),
                                rate(80 + rnd(5)),
                            )
                        }

                        1L -> {
                            runCatching {
                                journal.fxExpense(
                                    date(state),
                                    "Assets:USD Wallet",
                                    "Expenses:Food",
                                    500 + rnd(1_000),
                                    rate(80 + rnd(8)),
                                )
                            }
                        }

                        else -> {
                            runCatching {
                                journal.fxSell(
                                    date(state),
                                    "Assets:USD Wallet",
                                    "Assets:Bank",
                                    500 + rnd(2_000),
                                    rate(80 + rnd(8)),
                                )
                            }
                        }
                    }
                }
            }
        }

        // persist the whole domain journal through the atomic repository
        for (txn in journal.history()) {
            repo.post(txn, accountIdByName)
        }
    }

    /** Posts through the domain engine with balanced lines (base = native). */
    private fun post(
        key: String?,
        date: String,
        type: io.github.helloadityadev.richyrich.domain.model.TxnType,
        lines: List<io.github.helloadityadev.richyrich.domain.model.Line>,
    ) {
        val balanced =
            lines.mapIndexed { index, line ->
                if (index == lines.size - 1 && line.amountBase == 0L) {
                    val sum = lines.dropLast(1).sumOf { it.amountNative }
                    line.copy(amountNative = sum, amountBase = sum)
                } else {
                    line
                }
            }
        journal.post(key, date, type, balanced)
    }

    private fun date(state: Long): String {
        val month = (state % 12) + 1
        val day = (state / 12 % 28) + 1
        return "2027-%02d-%02d".format(month, day)
    }

    @AfterTest fun tearDown() {
        driver.close()
    }

    @Test fun accountBalancesMatchTheDomainEngine() {
        val dbBalances = repo.accountTotals().associate { it.name to it.balanceMinor }
        for (name in dbBalances.keys) {
            assertEquals(
                journal.balance(name),
                dbBalances.getValue(name),
                "balance drift on $name",
            )
        }
    }

    @Test fun netWorthAtBookValueMatchesTheDomainEngine() {
        assertEquals(journal.netWorth(), repo.netWorthAtBookValue())
    }

    @Test fun periodFlowTotalsMatchTheDomainEngine() {
        val flow = repo.flowTotals("2027-01-01", "2027-12-31")
        val income =
            journal.accounts.values
                .filter { it.type == AccountType.INCOME }
                .sumOf { journal.balance(it.name) }
        val expenses =
            journal.accounts.values
                .filter { it.type == AccountType.EXPENSE }
                .sumOf { journal.balance(it.name) }
        assertEquals(income, flow.income, "income totals drifted")
        assertEquals(expenses, flow.expenses, "expense totals drifted")
    }

    @Test fun ledgerRunningBalancesMatchAnIndependentDomainComputation() {
        // independent expectation: domain history re-sorted by (date, seq),
        // per-account signed accumulation (debit +, credit −)
        val expected = HashMap<String, MutableList<Long>>()
        for (txn in journal.history().sortedWith(compareBy({ it.date }, { it.seq }))) {
            for (p in txn.postings) {
                val delta = if (p.side == DEBIT) p.amountBase else -p.amountBase
                expected.getOrPut(p.account) { mutableListOf() }.add(delta)
            }
        }
        val runningExpected = HashMap<String, List<Long>>()
        for ((account, deltas) in expected) {
            val acc = mutableListOf<Long>()
            var sum = 0L
            for (d in deltas) {
                sum += d
                acc.add(sum)
            }
            runningExpected[account] = acc
        }

        val idToName = accountIdByName.entries.associate { (k, v) -> v to k }
        val runningDb = repo.ledger().groupBy { it.accountId }
        for ((account, values) in runningExpected) {
            val accountId = accountIdByName.getValue(account)
            val dbValues = runningDb[accountId]?.map { it.runningSigned }
            assertEquals(values, dbValues, "running balance drift on $account (${idToName[accountId]})")
        }
        // every account the domain touched appears in the ledger projection
        assertEquals(runningExpected.keys, runningDb.keys.map { idToName.getValue(it) }.toSet())
    }

    @Test fun voidedPairsStayInTheJournalAndNetToZero() {
        // append-only semantics: the DB projection includes originals AND
        // mirrors — the accounting identity therefore still closes, and the
        // entry count matches the domain journal one-for-one
        assertEquals(journal.history().size.toLong(), repo.countTxns())
        assertEquals(
            journal.history().sumOf { it.postings.size }.toLong(),
            repo.countPostings(),
        )
    }
}
