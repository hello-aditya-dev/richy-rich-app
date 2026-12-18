package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S-013 — the service-level journeys behind the entry sheet: category-use
 * validation (type/active/merged), payee + tag capture riding the atomic
 * post, recent-first picker data, and fold-aware reporting through
 * BookService. Repository rules are proven in
 * CategoryTagPayeeRepositoryTest; these prove the SERVICE decides
 * correctly on top of them.
 */
class BookServiceCategoryTagPayeeTest {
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
        repo.addAccount("Income:Salary", "income", null, "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private fun draft(
        type: TxnType,
        secondary: String,
        payee: String? = null,
        tags: List<String> = emptyList(),
    ): BookService.EntryDraft =
        BookService.EntryDraft(
            type = type,
            amountMinor = 25_000L,
            currency = "INR",
            primaryAccount = "Assets:Cash",
            secondaryAccount = secondary,
            payeeName = payee,
            tags = tags,
        )

    @Test
    fun `expense with payee and tags persists and links atomically`() {
        val result = book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food", "Chaiwala", listOf("Daily", "Chai")))
        assertTrue(result.isSuccess)
        val txnId = repo.searchPostings("Chaiwala").first().txnDbId
        assertEquals(listOf("Chai", "Daily"), repo.tagsForTxn(txnId).map { it.name }.sorted())
        assertEquals("Chaiwala", repo.payeeNameForTxn(txnId))
        // Search hits under the payee AND the tag AND the category.
        assertEquals(listOf(txnId), repo.searchPostings("Daily").map { it.txnDbId }.distinct())
        assertEquals(listOf(txnId), repo.searchPostings("Expenses:Food").map { it.txnDbId }.distinct())
    }

    @Test
    fun `archived category is refused for a new entry`() {
        val foodId = repo.accountIdOrNull("Expenses:Food")!!
        repo.archiveCategory(foodId)
        val result = book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food"))
        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is BookService.PostError.BadCategory, "got $error")
        assertEquals(0, repo.countTxns())
    }

    @Test
    fun `merged category is refused for a new entry`() {
        val rent = repo.createCategory("Expenses:Rent", "expense", null, "INR")
        repo.mergeCategory(rent, repo.accountIdOrNull("Expenses:Food")!!)
        val result = book.postEntry(draft(TxnType.EXPENSE, "Expenses:Rent"))
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is BookService.PostError.BadCategory)
        // The food category still works.
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food")).isSuccess)
    }

    @Test
    fun `wrong-type category is refused for the flow`() {
        val result = book.postEntry(draft(TxnType.EXPENSE, "Income:Salary"))
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is BookService.PostError.BadCategory)
    }

    @Test
    fun `recent category ids are recency-ordered and type-scoped`() {
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food")).isSuccess)
        val rent = repo.createCategory("Expenses:Rent", "expense", null, "INR")
        assertTrue(
            book
                .postEntry(
                    draft(TxnType.EXPENSE, "Expenses:Rent"),
                ).isSuccess,
        )
        val recent = repo.recentCategoryIds("expense", limit = 2)
        assertEquals(listOf(rent, repo.accountIdOrNull("Expenses:Food")), recent)
        assertTrue(repo.recentCategoryIds("income").isEmpty())
    }

    @Test
    fun `category totals fold after merge with conserved sums`() {
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food")).isSuccess)
        val rent = repo.createCategory("Expenses:Rent", "expense", null, "INR")
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Rent")).isSuccess)
        val before = repo.categoryTotals("expense").values.sum()
        repo.mergeCategory(rent, repo.accountIdOrNull("Expenses:Food")!!)
        val after = repo.categoryTotals("expense")
        assertNull(after[rent])
        assertEquals(before, after.values.sum())
    }

    @Test
    fun `payee normalization prevents whitespace-casing duplicates at service level`() {
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food", "Sharma Store")).isSuccess)
        assertTrue(book.postEntry(draft(TxnType.EXPENSE, "Expenses:Food", "  sharma store ")).isSuccess)
        assertEquals(1, repo.allPayees().size)
    }

    @Test
    fun `tag-free income entry keeps metadata absent`() {
        assertTrue(book.postEntry(draft(TxnType.INCOME, "Income:Salary")).isSuccess)
        val txnId = repo.searchPostings("Income:Salary").first().txnDbId
        assertNull(repo.payeeNameForTxn(txnId))
        assertTrue(repo.tagsForTxn(txnId).isEmpty())
    }
}
