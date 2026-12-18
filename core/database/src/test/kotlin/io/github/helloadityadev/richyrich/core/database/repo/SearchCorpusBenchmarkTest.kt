package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import java.io.File
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * S-011 Sprint 1 — JVM search-path benchmark on a 10k-transaction corpus
 * (NFR-03's ≤100 ms first-results budget is a REFERENCE-DEVICE number;
 * these JVM timings are reported separately and claim nothing about
 * hardware performance). This test asserts only functional correctness
 * on the large corpus; the timings are PRINTED for the record.
 *
 * Not part of the accounting correctness suite — kept here so it runs
 * with the same real file-backed SQLite engine class.
 */
class SearchCorpusBenchmarkTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository
    private val accountIds = mutableMapOf<String, Long>()
    private val notes = listOf("grocery run", "salary credit", "restaurant dinner", "fuel refill", "rent payment")

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-bench", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        accountIds["Assets:Cash"] = repo.addAccount("Assets:Cash", "asset", null, "INR")
        accountIds["Expenses:Food"] = repo.addAccount("Expenses:Food", "expense", null, "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    private fun expenseTxn(
        guid: String,
        note: String,
    ): Txn =
        Txn(
            guid = guid,
            date = "2027-%02d-%02d".format((guid.hashCode().rem(12)) + 1, (guid.hashCode().rem(28)) + 1),
            txnType = EXPENSE,
            note = note,
            postings =
                listOf(
                    Posting(guid, "Expenses:Food", DEBIT, 100L, "INR", 100L),
                    Posting(guid, "Assets:Cash", CREDIT, 100L, "INR", 100L),
                ),
        )

    @Test
    fun tenThousandTransactionsSearchAndBackfillTimings() {
        // Post 10k entries (each a two-line expense). The corpus generation
        // itself is the bulk of the wall time; posting throughput reported.
        val postStart = System.nanoTime()
        repeat(10_000) { i ->
            val note = notes[i.rem(notes.size)] + " #$i"
            repo.post(expenseTxn("bench-$i", note), accountIds)
        }
        val postMs = (System.nanoTime() - postStart) / 1_000_000
        assertEquals(10_000L, repo.countTxns())
        assertEquals(10_000L, db.search_indexQueries.countIndexRows().executeAsOne())

        // Full rebuild (the upgrade backfill path) over the 10k corpus.
        val rebuildStart = System.nanoTime()
        db.transaction {
            driver.execute(0, "INSERT INTO search_index(search_index) VALUES('delete-all')", 0) { }
            repeat(10_000) { i ->
                val note = notes[i.rem(notes.size)] + " #$i"
                db.search_indexQueries.insertIndexRow(
                    rowid = (i + 1).toLong(),
                    txn_id = (i + 1).toString(),
                    note = note,
                    payee = "",
                    category = "Assets:Cash Expenses:Food",
                    tag = "",
                )
            }
        }
        val rebuildMs = (System.nanoTime() - rebuildStart) / 1_000_000
        assertEquals(10_000L, db.search_indexQueries.countIndexRows().executeAsOne())

        // Search: common word, rare word, miss. First-results timing each.
        // Default UI path (limit=100) then the uncapped corpus counts.
        val defaultStart = System.nanoTime()
        val defaultResults = repo.searchPostings("grocery")
        val defaultMs = (System.nanoTime() - defaultStart) / 1_000_000
        assertEquals(200, defaultResults.size) // default limit=100 ENTRIES × 2 postings each
        println("BENCH[search 'grocery' first-100]: $defaultMs ms (JVM, not a device number)")
        for (query in listOf("grocery", "bench-9999", "zzz-nothing")) {
            val start = System.nanoTime()
            val results = repo.searchPostings(query, limit = 10_000)
            val ms = (System.nanoTime() - start) / 1_000_000
            println("BENCH[search '$query' uncapped]: ${results.size} rows in $ms ms (JVM, not a device number)")
            assertTrue(results.size <= 10_000)
        }
        // Entry-grain check: 'grocery' is 1/5 of the corpus.
        assertEquals(2_000, repo.searchPostings("grocery", limit = 10_000).distinctBy { it.txnGuid }.size)
        // Exact single entry: prefix scan then filter by the exact guid —
        // proves one (and only one) corpus entry carries that guid.
        assertEquals(
            1,
            repo.searchPostings("bench-9999", limit = 10_000).map { it.txnGuid }.toSet().count {
                it ==
                    "bench-9999"
            },
        )
        assertEquals(0, repo.searchPostings("zzz-nothing", limit = 10_000).size)
        println("BENCH[post 10k txns]: $postMs ms; BENCH[full rebuild]: $rebuildMs ms (JVM, not device numbers)")
    }

    private fun Int.rem(other: Int): Int = ((this % other) + other) % other
}
