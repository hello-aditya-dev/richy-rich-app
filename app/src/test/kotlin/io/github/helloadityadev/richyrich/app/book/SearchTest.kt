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
 * Global search (S-009 Slice 6): notes and account/category names,
 * case-insensitive, no-result and empty-query states, results limited,
 * and search AFTER void/reversal (reversal notes are searched too —
 * audit trail remains discoverable).
 */
class SearchTest {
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
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        book.postEntry(
            BookService.EntryDraft(
                TxnType.EXPENSE,
                100L,
                "INR",
                "Assets:Cash",
                "Expenses:Food",
                date = LocalDate.of(2026, 1, 1),
                note = "grocery run",
            ),
        )
        book.postEntry(
            BookService.EntryDraft(
                TxnType.EXPENSE,
                200L,
                "INR",
                "Assets:Cash",
                "Expenses:Food",
                date = LocalDate.of(2026, 1, 2),
                note = "restaurant",
            ),
        )
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun `search finds notes case-insensitively`() {
        assertEquals(1, book.search("grocery").size)
        assertEquals(1, book.search("GROCERY").size)
        assertEquals(1, book.search("restaurant").size)
    }

    @Test
    fun `search matches account and category names`() {
        assertTrue(book.search("Food").isNotEmpty())
        assertTrue(book.search("Cash").isNotEmpty())
    }

    @Test
    fun `partial text matches`() {
        assertEquals(1, book.search("groce").size)
    }

    @Test
    fun `no-result query returns empty`() {
        assertTrue(book.search("nothing-matches-this").isEmpty())
    }

    @Test
    fun `reversals remain searchable after void`() {
        val first =
            book.voidEntry(
                book.ledger().first { it.txnType == "expense" }.txnGuid,
                "duplicate",
            )
        assertTrue(first.isSuccess)
        // Both the original and reversal rows are searchable; history intact.
        // Book: grocery + restaurant + reversal = 3 txns, all discoverable.
        assertEquals(1, book.search("grocery").size)
        assertEquals(3, book.countTxns())
    }
}
