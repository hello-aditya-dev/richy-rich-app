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
 * Track 3 P0 (S-008 Sprint C): the book service's accounting semantics
 * on REAL SQLite — the same invariants the domain engine proves, at the
 * use-case layer the UI drives.
 */
class BookServiceTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var book: BookService

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(driver.let { RichyRichDatabase(it) })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        book = BookService(repo)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `account with opening balance shows the real balance immediately`() {
        val result = book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 50_000L)
        assertTrue(result.isSuccess)
        val money = book.accounts().filter { it.type == "asset" || it.type == "liability" }
        assertEquals(1, money.size)
        assertEquals("Assets:Cash", money[0].name)
        assertEquals(50_000L, money[0].balanceMinor)
    }

    @Test
    fun `income posts debit-destination credit-category and updates the balance`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        val posted =
            book.postEntry(
                BookService.EntryDraft(
                    type = TxnType.INCOME,
                    amountMinor = 100_000L,
                    currency = "INR",
                    primaryAccount = "Assets:Cash",
                    secondaryAccount = "Income:Salary",
                ),
            )
        assertTrue(posted.isSuccess)
        assertEquals(100_000L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
        assertEquals(1L, book.countTxns())
    }

    @Test
    fun `expense reduces the asset and lands on the category`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 100_000L)
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                type = TxnType.EXPENSE,
                amountMinor = 350L,
                currency = "INR",
                primaryAccount = "Assets:Cash",
                secondaryAccount = "Expenses:Food",
            ),
        )
        assertEquals(99_650L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
    }

    @Test
    fun `transfer moves value without touching income or expenses`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 100_000L)
        book.addAccountWithOpeningBalance("Assets:Bank", AccountType.ASSET, "INR", 0L)
        book.postEntry(
            BookService.EntryDraft(
                type = TxnType.TRANSFER,
                amountMinor = 40_000L,
                currency = "INR",
                primaryAccount = "Assets:Cash",
                secondaryAccount = "Assets:Bank",
            ),
        )
        val byName = book.accounts().associate { it.name to it.balanceMinor }
        assertEquals(60_000L, byName["Assets:Cash"])
        assertEquals(40_000L, byName["Assets:Bank"])
        val dash = book.dashboard("INR")
        assertEquals(100_000L, dash.assetsMinor)
        assertEquals(0L, dash.incomeThisMonthMinor)
        assertEquals(0L, dash.expensesThisMonthMinor)
    }

    @Test
    fun `void creates a linked reversal and restores the balance`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        val posted =
            book
                .postEntry(
                    BookService.EntryDraft(
                        type = TxnType.INCOME,
                        amountMinor = 100_000L,
                        currency = "INR",
                        primaryAccount = "Assets:Cash",
                        secondaryAccount = "Income:Salary",
                    ),
                ).getOrThrow()
        assertEquals(100_000L, book.accounts().first().balanceMinor)
        val voided = book.voidEntry(posted.guid, "wrong amount")
        assertTrue(voided.isSuccess)
        assertEquals(0L, book.accounts().first().balanceMinor)
        assertEquals(2L, book.countTxns()) // original + reversal, history intact
    }

    @Test
    fun `dashboard totals are journal-derived across mixed activity`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 50_000L)
        book.addAccountWithOpeningBalance("Assets:Bank", AccountType.ASSET, "INR", 200_000L)
        book.addAccountWithOpeningBalance("Liabilities:CreditCard", AccountType.LIABILITY, "INR", 30_000L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                100_000L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.now(),
            ),
        )
        book.postEntry(
            BookService.EntryDraft(
                TxnType.EXPENSE,
                350L,
                "INR",
                "Assets:Cash",
                "Expenses:Food",
                date = LocalDate.now(),
            ),
        )
        val dash = book.dashboard("INR")
        // 50k + 200k opening + 100k income − 350 expense on Cash.
        assertEquals(349_650L, dash.assetsMinor)
        assertEquals(30_000L, dash.liabilitiesMinor)
        assertEquals(319_650L, dash.netWorthMinor)
        assertEquals(100_000L, dash.incomeThisMonthMinor)
        assertEquals(350L, dash.expensesThisMonthMinor)
    }

    @Test
    fun `posting the same entry twice is idempotent - no double posting`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        val draft =
            BookService.EntryDraft(
                TxnType.INCOME,
                100_000L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.now(),
            )
        book.postEntry(draft).getOrThrow()
        book.postEntry(draft).getOrThrow() // same idempotency key
        assertEquals(1L, book.countTxns())
        assertEquals(100_000L, book.accounts().first().balanceMinor)
    }

    @Test
    fun `unknown account is rejected without any write`() {
        val posted =
            book.postEntry(
                BookService.EntryDraft(
                    TxnType.INCOME,
                    100L,
                    "INR",
                    "Assets:Ghost",
                    "Income:Salary",
                ),
            )
        assertTrue(posted.isFailure)
        assertEquals(0L, book.countTxns())
    }

    @Test
    fun `ledger rows carry running balance in date order`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                100_000L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 1, 1),
            ),
        )
        book.postEntry(
            BookService.EntryDraft(
                TxnType.INCOME,
                50_000L,
                "INR",
                "Assets:Cash",
                "Income:Salary",
                date = LocalDate.of(2026, 1, 2),
            ),
        )
        val rows = book.ledger().filter { it.accountId == book.accounts().first().id }
        assertEquals(2, rows.size)
        assertEquals(100_000L, rows[0].runningSigned)
        assertEquals(150_000L, rows[1].runningSigned)
    }

    @Test
    fun `liability opening balance posts correct sides`() {
        book.addAccountWithOpeningBalance("Liabilities:Card", AccountType.LIABILITY, "INR", 5_000L)
        // Repo convention: liabilities are credit-normal (credit − debit),
        // displayed negative; the dashboard inverts them into the
        // liabilities total (see dashboard test).
        val acc = book.accounts().first()
        assertEquals(-5_000L, acc.balanceMinor)
    }
}
