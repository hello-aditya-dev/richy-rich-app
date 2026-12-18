package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * S-011 Sprint 1 — FTS5 upgrade safety and search hardening, on
 * file-backed real SQLite (the same engine class the repository ships
 * against; Android SQLCipher FTS5 availability is a separate
 * hardware-gated instrumented test).
 *
 * Covers: the pre-FTS book backfill (journal rows, empty index →
 * backfill at open), backfill idempotency, atomic post+index
 * (rollback leaves BOTH untouched), restore index parity, failed
 * restore preserving the original book AND index, and the query
 * sanitizer against hostile/Unicode/edge input.
 */
class SearchIndexLifecycleTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository
    private val accountIds = mutableMapOf<String, Long>()

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-fts", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        for (name in listOf("Assets:Bank", "Assets:Cash", "Income:Salary", "Expenses:Food")) {
            val type =
                when {
                    name.startsWith("Assets") -> "asset"
                    name.startsWith("Income") -> "income"
                    else -> "expense"
                }
            accountIds[name] = repo.addAccount(name, type, null, "INR")
        }
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    private fun expenseTxn(
        guid: String,
        note: String,
        amount: Long = 50_000,
    ): Txn =
        Txn(
            guid = guid,
            date = "2027-01-01",
            txnType = EXPENSE,
            note = note,
            postings =
                listOf(
                    Posting(guid, "Expenses:Food", DEBIT, amount, "INR", amount),
                    Posting(guid, "Assets:Cash", CREDIT, amount, "INR", amount),
                ),
        )

    private fun incomeTxn(
        guid: String,
        note: String,
    ): Txn =
        Txn(
            guid = guid,
            date = "2027-01-02",
            txnType = INCOME,
            note = note,
            postings =
                listOf(
                    Posting(guid, "Assets:Bank", DEBIT, 100_000, "INR", 100_000),
                    Posting(guid, "Income:Salary", CREDIT, 100_000, "INR", 100_000),
                ),
        )

    private fun wipeIndexOnly() {
        // Simulate a pre-FTS (S-009) book: journal rows present, index empty.
        driver.execute(0, "INSERT INTO search_index(search_index) VALUES('delete-all')", 0) { }
    }

    @Test
    fun backfillIndexesPreFtsBookAndIsIdempotent() {
        repo.post(incomeTxn("g1", "salary january"), accountIds)
        repo.post(expenseTxn("g2", "grocery run"), accountIds)
        wipeIndexOnly()
        assertEquals(0L, db.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(2L, repo.countTxns())

        // The S-011 open-time gate: divergence detected → rebuilt.
        repo.ensureSearchIndexBackfilled()
        assertEquals(2L, db.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(2, repo.searchPostings("grocery").size) // 1 entry = 2 postings
        assertEquals(2, repo.searchPostings("salary").size)
        assertEquals(1, repo.searchPostings("grocery").distinctBy { it.txnGuid }.size)

        // Idempotent: second call is a no-op (counts already agree).
        repo.ensureSearchIndexBackfilled()
        assertEquals(2L, db.search_indexQueries.countIndexRows().executeAsOne())
        // New posts after backfill stay indexed (no re-backfill needed).
        repo.post(expenseTxn("g3", "restaurant"), accountIds)
        repo.ensureSearchIndexBackfilled()
        assertEquals(3L, db.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(2, repo.searchPostings("restaurant").size)
        assertEquals(1, repo.searchPostings("restaurant").distinctBy { it.txnGuid }.size)
    }

    @Test
    fun postRollbackLeavesJournalAndIndexUntouched() {
        // A txn referencing an unknown account throws INSIDE the post
        // transaction: no journal row, no index row (atomic post+index).
        val beforeTxns = repo.countTxns()
        val beforeIndex = db.search_indexQueries.countIndexRows().executeAsOne()
        val bad =
            Txn(
                guid = "bad1",
                date = "2027-01-03",
                txnType = EXPENSE,
                note = "never lands",
                postings =
                    listOf(
                        Posting("bad1", "Expenses:Food", DEBIT, 10L, "INR", 10L),
                        Posting("bad1", "Assets:Ghost", CREDIT, 10L, "INR", 10L),
                    ),
            )
        var threw = false
        try {
            // The account map deliberately OMITS Assets:Ghost: the posting
            // insert hits the real FK constraint and aborts the transaction.
            repo.post(bad, accountIds)
        } catch (e: Exception) {
            threw = true // FK violation aborts the transaction
        }
        assertTrue(threw)
        assertEquals(beforeTxns, repo.countTxns())
        assertEquals(beforeIndex, db.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(0, repo.searchPostings("never lands").size)
    }

    @Test
    fun hostileAndUnicodeQueriesAreSafe() {
        repo.post(expenseTxn("h1", "café ₹50 @100% \"quoted\" don't"), accountIds)

        // Hostile input must never throw and never match unintended syntax.
        val hostile =
            listOf(
                "100%",
                "\"quoted\"'",
                "'; DROP TABLE txn;--",
                "a OR NOT b",
                "NEAR(a b)",
                "^foo",
                "-bar",
                "*star*",
                "\\",
                "()",
                "col:match",
                "  ",
                "",
                "₹",
                "—",
                "@@@",
                "\u0000\u0001",
                "token" + "x".repeat(400),
            )
        for (q in hostile) {
            val results = repo.searchPostings(q)
            assertTrue(results.size <= 4, "query [$q] exploded result count") // ≤2 entries×2 postings
        }

        // Unicode tokens still find their entries.
        assertEquals(2, repo.searchPostings("café").size) // entry grain: 1
        assertEquals(2, repo.searchPostings("Café").size)
        assertEquals(1, repo.searchPostings("café").distinctBy { it.txnGuid }.size)
        // Multi-token OR: both tokens match the same entry.
        val both = repo.searchPostings("café quoted")
        assertEquals(1, both.distinctBy { it.txnGuid }.size)
    }

    @Test
    fun restoreRebuildsIndexWithParity() {
        // A full domain journal: accounts AND posted entries.
        val journal =
            Journal("INR").apply {
                addAccount("Assets:Cash", AccountType.ASSET)
                addAccount("Income:Salary", AccountType.INCOME)
                addAccount("Expenses:Food", AccountType.EXPENSE)
                post(
                    idempotencyKey = "r1",
                    date = "2027-01-01",
                    txnType = INCOME,
                    lines =
                        listOf(
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Assets:Cash",
                                DEBIT,
                                100_000L,
                                "INR",
                                100_000L,
                            ),
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Income:Salary",
                                CREDIT,
                                100_000L,
                                "INR",
                                100_000L,
                            ),
                        ),
                    note = "seed income",
                )
                post(
                    idempotencyKey = "r2",
                    date = "2027-01-02",
                    txnType = EXPENSE,
                    lines =
                        listOf(
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Expenses:Food",
                                DEBIT,
                                50_000L,
                                "INR",
                                50_000L,
                            ),
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Assets:Cash",
                                CREDIT,
                                50_000L,
                                "INR",
                                50_000L,
                            ),
                        ),
                    note = "lunch",
                )
            }

        val restoreFile = File.createTempFile("rr-fts-restore", ".db")
        val restoreDriver = JdbcSqliteDriver("jdbc:sqlite:${restoreFile.absolutePath}")
        val restoreDb = RichyRichDatabase(restoreDriver)
        RichyRichDatabase.Schema.create(restoreDriver)
        val restoreRepo = JournalRepository(restoreDb, restoreDriver)
        restoreRepo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        assertTrue(restoreRepo.rebuildFromJournal(journal))

        // Two posted txns → two index rows: index parity with the book.
        assertEquals(2L, restoreRepo.countTxns())
        assertEquals(2L, restoreDb.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(1, restoreRepo.searchPostings("lunch").distinctBy { it.txnGuid }.size)
        assertEquals(1, restoreRepo.searchPostings("seed").distinctBy { it.txnGuid }.size)
        restoreDriver.close()
        restoreFile.delete()
    }

    @Test
    fun failedRestorePreservesOriginalBookAndIndex() {
        repo.post(incomeTxn("f1", "kept income"), accountIds)
        val beforeIndex = db.search_indexQueries.countIndexRows().executeAsOne()

        // Wipe happens first, then re-insert — the failure needs to come
        // from a journal that is domain-VALID but DB-restorable-neither:
        // a duplicate idempotency key INSIDE the journal itself is
        // domain-rejected... so instead: a same-key restore onto a book
        // whose UNIQUE(idempotency_key) row is being reinserted after the
        // wipe. Since wipeAllTables() clears txn first, every restore
        // replays cleanly — the honest DB-level failure is a mid-restore
        // exception. Simulate it: journal with a NULL date — insertTxn
        // NOT NULL aborts the transaction and rolls the whole restore back.
        val broken =
            Journal("INR").apply {
                addAccount("Assets:Cash", AccountType.ASSET)
                addAccount("Expenses:Food", AccountType.EXPENSE)
                post(
                    idempotencyKey = "x1",
                    date = "2027-01-05",
                    txnType = EXPENSE,
                    lines =
                        listOf(
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Expenses:Food",
                                DEBIT,
                                10L,
                                "INR",
                                10L,
                            ),
                            io.github.helloadityadev.richyrich.domain.model.Line(
                                "Assets:Cash",
                                CREDIT,
                                10L,
                                "INR",
                                10L,
                            ),
                        ),
                    note = "will be corrupted below",
                )
            }
        // Corrupt ONE domain entry so the DB insert fails mid-restore:
        // a date the DB column rejects is not expressible (date is TEXT),
        // so instead reference an account the journal does NOT contain —
        // the postings FK aborts INSIDE the restore transaction.
        broken.txns[0] =
            broken.txns[0].copy(
                postings =
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            txn = "x1",
                            account = "Assets:Missing",
                            side = DEBIT,
                            amountNative = 10L,
                            currency = "INR",
                            amountBase = 10L,
                        ),
                    ),
            )
        val ok = repo.rebuildFromJournal(broken)
        assertEquals(false, ok)
        assertEquals(1L, repo.countTxns())
        assertEquals(beforeIndex, db.search_indexQueries.countIndexRows().executeAsOne())
        assertEquals(1, repo.searchPostings("kept").distinctBy { it.txnGuid }.size)
    }

    @Test
    fun voidedEntriesRemainSearchableAsReversals() {
        repo.post(expenseTxn("v1", "voidable note"), accountIds)
        val reversal =
            Txn(
                guid = "v1-r",
                date = "2027-01-04",
                txnType = io.github.helloadityadev.richyrich.domain.model.TxnType.REVERSAL,
                reverses = "v1",
                note = "reversal of voidable note",
                postings =
                    listOf(
                        Posting("v1-r", "Assets:Cash", DEBIT, 50_000, "INR", 50_000),
                        Posting("v1-r", "Expenses:Food", CREDIT, 50_000, "INR", 50_000),
                    ),
            )
        repo.post(reversal, accountIds)
        // Both original and reversal stay discoverable — audit trail.
        // "voidable" appears in BOTH notes → 2 distinct entries.
        assertEquals(2, repo.searchPostings("voidable").distinctBy { it.txnGuid }.size)
        assertEquals(1, repo.searchPostings("reversal").distinctBy { it.txnGuid }.size)
    }
}
