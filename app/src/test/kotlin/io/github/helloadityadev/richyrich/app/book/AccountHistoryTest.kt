package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Per-account history (S-009 Slice 5): running balances derived from the
 * same database projection as the ledger (parity, not UI recompute),
 * correct ordering, and sign conventions for assets.
 */
class AccountHistoryTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var book: BookService

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        book = BookService(repo)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `running balance matches the account balance at every step`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 1_000L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                500L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 1, 2),
            ),
        )
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                250L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 1, 3),
            ),
        )
        val cashId = book.accounts().first { it.name == "Assets:Cash" }.id
        val history = book.accountHistory(cashId)

        // Opening posts the ASSET's debit row; each income posts one debit row
        // on Cash (their credits live on the category, not here).
        assertEquals(3, history.size)
        // The LAST running value equals the account's live balance.
        assertEquals(book.accounts().first { it.name == "Assets:Cash" }.balanceMinor, history.last().runningSigned)
        // Intermediate steps: 1000, 1500, 1755, 1750 (equity credit −5)
        val byStep = history.map { it.runningSigned }
        assertEquals(1_000L, byStep[0])
        assertEquals(1_500L, byStep[1])
        assertEquals(1_750L, byStep[2])
    }

    @Test
    fun `history filters to one account only`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 100L)
        book.addAccountWithOpeningBalance("Assets:Bank", AccountType.ASSET, "INR", 200L)
        val cashId = book.accounts().first { it.name == "Assets:Cash" }.id
        val bankId = book.accounts().first { it.name == "Assets:Bank" }.id
        val cashHistory = book.accountHistory(cashId)
        assertTrue(cashHistory.all { it.accountId == cashId })
        assertTrue(book.accountHistory(bankId).all { it.accountId == bankId })
        // Each history contains exactly its own opening debit row (the equity
        // credit lives on the Equity account).
        assertEquals(1, cashHistory.size)
        assertEquals(1, book.accountHistory(bankId).size)
        assertEquals(100L, cashHistory.single().runningSigned)
        assertEquals(200L, book.accountHistory(bankId).single().runningSigned)
    }

    @Test
    fun `date ordering is chronological`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                100L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 3, 1),
            ),
        )
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                100L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 1, 1),
            ),
        )
        val cashId = book.accounts().first { it.name == "Assets:Cash" }.id
        val dates = book.accountHistory(cashId).map { it.dateLocal }
        assertEquals(dates.sorted(), dates)
    }
}
