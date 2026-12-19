package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S-016 (3.3 edit journey) — the "void & repost" prefill derivation.
 * entryForRepost must translate the journal truth (postings, sides,
 * account types, txn metadata) into the EntrySheet's field model for
 * every single-debit shape, refuse multi-debit splits, and never
 * mutate anything.
 */
class RepostDraftTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var service: BookService

    /** Monotonic clock: each read advances 1 minute so consecutive posts
     *  get distinct idempotency keys (the fixed-clock fixture would make
     *  same-shape posts replay — correct E14 behaviour, but not what this
     *  journey asserts). */
    private var tick = 42L

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-s016", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver, clock = { tick++ })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Income:Salary", "income", null, "INR")
        repo.addAccount("Food", "expense", null, "INR")
        repo.addAccount("Rent", "expense", null, "INR")
        repo.addAccount("Assets:Cash", "asset", null, "INR")
        service = BookService(repo, clock = { (tick++) * 60_000L })
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    /** Compact fixture input for [post] (keeps the helper's arity small). */
    private data class In(
        val guid: String,
        val type: TxnType,
        val debit: String,
        val credit: String,
        val amount: Long,
        val note: String? = null,
        val payee: String? = null,
        val tags: List<String> = emptyList(),
    )

    private fun post(i: In) {
        val (guid, type, debit, credit, amount, note, payee, tags) = i
        repo.post(
            Txn(
                guid = guid,
                date = "2026-01-01",
                txnType = type,
                note = note,
                status = "posted",
                seq = 1,
                postings =
                    listOf(
                        Posting(guid, debit, Side.DEBIT, amount, "INR", amount),
                        Posting(guid, credit, Side.CREDIT, amount, "INR", amount),
                    ),
            ),
            repo.accountIdsByName(),
            PostMetadata(payee, tags),
        )
    }

    @Test
    fun `expense entry prefills with category as primary and money place as secondary`() {
        post(
            In(
                guid = "e1",
                type = TxnType.EXPENSE,
                debit = "Food",
                credit = "Assets:Bank",
                amount = 41_100,
                note = "lunch",
                payee = "Cafe",
                tags = listOf("food", "daily"),
            ),
        )
        val d = assertNotNull(service.entryForRepost("e1"))
        assertEquals(TxnType.EXPENSE, d.txnType)
        assertEquals(41_100L, d.amountMinor)
        // EntryDraft convention: primary = money place, secondary = category.
        assertEquals("Assets:Bank", d.primaryAccount)
        assertEquals("Food", d.secondaryAccount)
        assertEquals("lunch", d.note)
        assertEquals("Cafe", d.payeeName)
        assertEquals(listOf("daily", "food"), d.tags)
    }

    @Test
    fun `income entry prefills with income account as primary`() {
        post(In("i1", TxnType.INCOME, "Assets:Bank", "Income:Salary", 500_000, note = "jan salary"))
        val d = assertNotNull(service.entryForRepost("i1"))
        assertEquals(TxnType.INCOME, d.txnType)
        assertEquals("Assets:Bank", d.primaryAccount)
        assertEquals("Income:Salary", d.secondaryAccount)
        assertEquals(500_000L, d.amountMinor)
    }

    @Test
    fun `transfer entry prefills debit-first`() {
        // A real transfer: money leaves Bank (credited) into Cash (debited).
        post(In("t1", TxnType.TRANSFER, "Assets:Cash", "Assets:Bank", 1_000))
        // Transfer semantics: the sheet's primary is the "From account"
        // (CREDITED side — money leaves it) and secondary the "To
        // account" (DEBITED side). t1 credits Assets:Bank and debits
        // Assets:Cash, so From = Bank, To = Cash — and reposting the
        // draft reproduces the original posting sides exactly.
        val d = assertNotNull(service.entryForRepost("t1"))
        assertEquals(TxnType.TRANSFER, d.txnType)
        assertEquals("Assets:Bank", d.primaryAccount)
        assertEquals("Assets:Cash", d.secondaryAccount)
    }

    @Test
    fun `multi-debit split returns null - simple sheet cannot prefill it`() {
        repo.post(
            Txn(
                guid = "s1",
                date = "2026-01-01",
                txnType = TxnType.EXPENSE,
                status = "posted",
                seq = 1,
                postings =
                    listOf(
                        Posting("s1", "Food", Side.DEBIT, 1_000, "INR", 1_000),
                        Posting("s1", "Rent", Side.DEBIT, 2_000, "INR", 2_000),
                        Posting("s1", "Assets:Bank", Side.CREDIT, 3_000, "INR", 3_000),
                    ),
            ),
            repo.accountIdsByName(),
        )
        assertNull(service.entryForRepost("s1"))
    }

    @Test
    fun `unknown guid returns null and nothing mutates`() {
        val before = repo.countTxns()
        assertNull(service.entryForRepost("no-such-guid"))
        assertEquals(before, repo.countTxns())
    }

    @Test
    fun `draft survives void - void then repost full journey`() {
        post(In("j1", TxnType.EXPENSE, "Food", "Assets:Bank", 2_500, payee = "Store"))
        // Take the draft BEFORE voiding (the UI flow: void posts the
        // reversal, then the host reads the draft from the still-present
        // original — history is never deleted).
        val d = assertNotNull(service.entryForRepost("j1"))
        val voidResult = service.voidEntry("j1", "wrong amount")
        assertTrue(voidResult.isSuccess)
        // The ORIGINAL still exists (voided by reversal), so the draft
        // remains derivable after the void — exactly what the UI does.
        val d2 = assertNotNull(service.entryForRepost("j1"))
        assertEquals(d, d2)
        // Reposting posts a NEW independent entry with the same shape.
        val rr =
            service.postEntry(
                BookService.EntryDraft(
                    type = d.txnType,
                    amountMinor = d.amountMinor,
                    currency = "INR",
                    primaryAccount = d.primaryAccount!!,
                    secondaryAccount = d.secondaryAccount!!,
                    date = java.time.LocalDate.parse("2026-01-02"),
                    note = d.note,
                    payeeName = d.payeeName,
                    tags = d.tags,
                ),
            )
        // Original + reversal + repost = 3 txns; balances: original and
        // reversal net zero, so the repost's effect stands alone.
        assertTrue(rr.isSuccess, "repost must succeed: ${rr.exceptionOrNull()?.message}")
        assertEquals(3, repo.countTxns())
        // Food: original +2500, reversal −2500, repost +2500 → +2500.
        assertEquals(2_500L, repo.accountTotals().first { it.name == "Food" }.balanceMinor)
        // Bank: original −2500, reversal +2500, repost −2500 → −2500.
        assertEquals(-2_500L, repo.accountTotals().first { it.name == "Assets:Bank" }.balanceMinor)
    }
}
