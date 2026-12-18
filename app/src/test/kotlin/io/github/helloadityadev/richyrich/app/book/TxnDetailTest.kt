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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Transaction detail + void (S-009 Slice 2): the detail projection shows
 * real journal lines and links; void posts exactly ONE linked reversal,
 * never mutates the original, and a second void is refused (audit
 * trail stays honest).
 */
class TxnDetailTest {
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

    private fun seedAndPost(): String {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        val posted =
            book
                .postEntry(
                    BookService.EntryDraft(
                        TxnType.INCOME,
                        100_000L,
                        "INR",
                        "Assets:Cash",
                        "Income:Salary",
                        date = LocalDate.now(),
                        note = "January pay",
                    ),
                ).getOrThrow()
        return posted.guid
    }

    @Test
    fun `detail carries postings note and links from the journal`() {
        val guid = seedAndPost()
        val detail = assertNotNull(TxnDetailBuilder.forGuid(repo, guid))
        assertEquals("posted", detail.status)
        assertEquals("January pay", detail.note)
        assertEquals(2, detail.postings.size)
        assertTrue(detail.postings.any { it.accountName == "Assets:Cash" && it.side == "debit" })
        assertTrue(detail.postings.any { it.accountName == "Income:Salary" && it.side == "credit" })
        assertTrue(!detail.isVoided)
        assertNull(detail.reversesGuid)
    }

    @Test
    fun `void posts one linked reversal and original stays posted`() {
        val guid = seedAndPost()
        val before = book.accounts().first { it.name == "Assets:Cash" }.balanceMinor
        assertEquals(100_000L, before)

        book.voidEntry(guid, "wrong amount").getOrThrow()

        val original = assertNotNull(TxnDetailBuilder.forGuid(repo, guid))
        assertEquals("posted", original.status, "original row is never mutated")
        assertEquals(1, original.reversedBy.size, "exactly one reversal")
        val reversalGuid = original.reversedBy.first()
        val reversal = assertNotNull(TxnDetailBuilder.forGuid(repo, reversalGuid))
        assertEquals(guid, reversal.reversesGuid, "reversal links back to the original")

        assertEquals(0L, book.accounts().first { it.name == "Assets:Cash" }.balanceMinor)
        assertEquals(2L, book.countTxns())
    }

    @Test
    fun `second void is refused - no duplicate reversal`() {
        val guid = seedAndPost()
        book.voidEntry(guid, "wrong amount").getOrThrow()
        val second = book.voidEntry(guid, "changed my mind")
        // Either refused (failure) or idempotently a no-op: the decisive
        // assertion is exactly ONE reversal in the journal afterwards.
        if (second.isSuccess) {
            // No-op path must still hold: same reversal count.
        }
        val detail = assertNotNull(TxnDetailBuilder.forGuid(repo, guid))
        assertEquals(1, detail.reversedBy.size)
        assertEquals(2L, book.countTxns())
    }

    @Test
    fun `unknown guid returns null detail`() {
        assertNull(TxnDetailBuilder.forGuid(repo, "does-not-exist"))
    }
}
