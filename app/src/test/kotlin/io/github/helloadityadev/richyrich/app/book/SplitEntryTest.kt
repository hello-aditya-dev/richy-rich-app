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
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Split transactions (S-009 Slice 1): exact-sum enforcement in the
 * DOMAIN layer (never UI-only), balanced journal postings, idempotent
 * double-tap behaviour, zero/over/under allocation rejection, and
 * exponent boundaries.
 */
class SplitEntryTest {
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
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 500_000L)
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        repo.addAccount("Expenses:Transport", "expense", null, "INR")
        repo.addAccount("Income:Salary", "income", null, "INR")
        repo.addAccount("Income:Other", "income", null, "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `valid split posts balanced and lands per line`() {
        val draft =
            SplitEntry.Draft(
                type = TxnType.EXPENSE,
                totalMinor = 1_000L,
                currency = "INR",
                primaryAccount = "Assets:Cash",
                lines =
                    listOf(
                        SplitEntry.Line("Expenses:Food", 600L),
                        SplitEntry.Line("Expenses:Transport", 400L),
                    ),
            )
        assertEquals(0L, SplitEntry.unallocatedMinor(draft))
        val posted = book.postSplit(draft).getOrThrow()

        // setUp's opening balance is itself 1 txn; the split adds exactly ONE more.
        assertEquals(2L, book.countTxns()) // opening + split
        assertEquals(3, posted.postings.size)
        val food = book.accounts().first { it.name == "Expenses:Food" }
        val transport = book.accounts().first { it.name == "Expenses:Transport" }
        // Expense accounts are DEBIT-normal: debited 600 shows +600 spent.
        assertEquals(600L, food.balanceMinor)
        assertEquals(400L, transport.balanceMinor)
        // Source account: 5000 opening − 1000 split = 4000.
        assertEquals(499_000L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
    }

    @Test
    fun `under allocation rejected by domain`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                1_000L,
                "INR",
                "Assets:Cash",
                listOf(SplitEntry.Line("Expenses:Food", 999L)),
            )
        assertEquals(1L, SplitEntry.unallocatedMinor(draft))
        assertFailsWith<SplitEntry.Error.SumMismatch> { SplitEntry.validate(draft) }
        assertTrue(book.postSplit(draft).isFailure)
        assertEquals(1L, book.countTxns(), "nothing posted on rejection (only the opening balance)")
    }

    @Test
    fun `over allocation rejected by domain`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                1_000L,
                "INR",
                "Assets:Cash",
                listOf(
                    SplitEntry.Line("Expenses:Food", 600L),
                    SplitEntry.Line("Expenses:Transport", 401L),
                ),
            )
        assertFailsWith<SplitEntry.Error.SumMismatch> { SplitEntry.validate(draft) }
    }

    @Test
    fun `zero line rejected`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                0L,
                "INR",
                "Assets:Cash",
                listOf(SplitEntry.Line("Expenses:Food", 0L)),
            )
        assertFailsWith<SplitEntry.Error.ZeroLine> { SplitEntry.validate(draft) }
    }

    @Test
    fun `empty split rejected`() {
        val draft = SplitEntry.Draft(TxnType.EXPENSE, 1_000L, "INR", "Assets:Cash", emptyList())
        assertFailsWith<SplitEntry.Error.EmptySplit> { SplitEntry.validate(draft) }
    }

    @Test
    fun `double submission replays without double posting`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                1_000L,
                "INR",
                "Assets:Cash",
                listOf(SplitEntry.Line("Expenses:Food", 1_000L)),
                date = LocalDate.now(),
            )
        book.postSplit(draft).getOrThrow()
        book.postSplit(draft).getOrThrow() // double tap: same deterministic key
        // opening (1) + split (1) = 2; the replay added nothing.
        assertEquals(2L, book.countTxns())
        assertEquals(499_000L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
    }

    @Test
    fun `exponent boundary - paise exact split`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                100_50L,
                "INR",
                "Assets:Cash",
                listOf(
                    SplitEntry.Line("Expenses:Food", 50_25L),
                    SplitEntry.Line("Expenses:Transport", 50_25L),
                ),
            )
        book.postSplit(draft).getOrThrow()
        assertEquals(2L, book.countTxns()) // opening + split
        // 500,000 − 10,050 paise spent: exact paise arithmetic, no drift.
        assertEquals(489_950L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
    }

    @Test
    fun `unknown split account refused without writes`() {
        val draft =
            SplitEntry.Draft(
                TxnType.EXPENSE,
                1_000L,
                "INR",
                "Assets:Cash",
                listOf(SplitEntry.Line("Expenses:Ghost", 1_000L)),
            )
        val res = book.postSplit(draft)
        assertTrue(res.isFailure)
        assertEquals(1L, book.countTxns())
    }

    @Test
    fun `income split credits each source line`() {
        val draft =
            SplitEntry.Draft(
                TxnType.INCOME,
                200_000L,
                "INR",
                "Assets:Cash",
                listOf(
                    SplitEntry.Line("Income:Salary", 150_000L),
                    SplitEntry.Line("Income:Other", 50_000L),
                ),
            )
        book.postSplit(draft).getOrThrow()
        assertEquals(700_000L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
    }

    @Test
    fun `transfer split is refused - transfers have a dedicated flow`() {
        val draft =
            SplitEntry.Draft(
                TxnType.TRANSFER,
                1_000L,
                "INR",
                "Assets:Cash",
                listOf(SplitEntry.Line("Assets:Bank", 1_000L)),
            )
        assertTrue(book.postSplit(draft).isFailure)
    }
}
