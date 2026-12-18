package io.github.helloadityadev.richyrich.core.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Track 2.4 — the integrity self-check (SET-03; the 8 checks of
 * DATA_MODEL_VERIFICATION.md § 3) against a REAL file-backed database:
 * healthy journal → all eight pass; targeted tampering (unbalanced
 * entry, missing event) → exactly the right checks fail with named
 * detail. Read-only by construction (no write path in the class under
 * test — the tampering below bypasses the repository on purpose, which
 * is precisely the threat it exists to detect).
 */
class IntegritySelfCheckTest {
    private lateinit var dbFile: File
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-integrity", ".db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        listOf(
            "Assets:Cash" to "asset",
            "Income:Salary" to "income",
            "Expenses:Food" to "expense",
        ).forEach { (name, type) -> repo.addAccount(name, type, null, "INR") }
        repo.post(
            io.github.helloadityadev.richyrich.domain.model.Txn(
                guid = "t1",
                date = "2026-01-01",
                txnType = INCOME,
                idempotencyKey = "k1",
                seq = 0,
                postings =
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "t1",
                            "Assets:Cash",
                            DEBIT,
                            100_000,
                            "INR",
                            100_000,
                        ),
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "t1",
                            "Income:Salary",
                            CREDIT,
                            100_000,
                            "INR",
                            100_000,
                        ),
                    ),
            ),
            mapOf("Assets:Cash" to 1L, "Income:Salary" to 2L, "Expenses:Food" to 3L),
        )
        repo.post(
            io.github.helloadityadev.richyrich.domain.model.Txn(
                guid = "t2",
                date = "2026-01-02",
                txnType = EXPENSE,
                idempotencyKey = "k2",
                seq = 1,
                postings =
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "t2",
                            "Expenses:Food",
                            DEBIT,
                            350,
                            "INR",
                            350,
                        ),
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "t2",
                            "Assets:Cash",
                            CREDIT,
                            350,
                            "INR",
                            350,
                        ),
                    ),
            ),
            mapOf("Assets:Cash" to 1L, "Income:Salary" to 2L, "Expenses:Food" to 3L),
        )
    }

    @AfterTest
    fun tearDown() {
        dbFile.delete()
    }

    private fun check() = IntegritySelfCheck(db)

    @Test
    fun `healthy journal passes all eight checks`() {
        val results = check().runAll()
        assertEquals(8, results.size)
        results.forEach { r ->
            assertTrue(r.passed, "expected pass: ${r.check} — ${r.detail}")
        }
    }

    @Test
    fun `unbalanced entry is caught by check 1`() {
        // Tamper: inject an extra posting on txn 1 via raw INSERT — the
        // posting table's UPDATE/DELETE triggers (INV-7) rightly block
        // edits, so the realistic attack is a rogue INSERT outside the
        // repository (FKs are off by default in SQLite).
        val raw = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        raw.execute(
            null,
            "INSERT INTO posting(txn_id, account_id, side, amount_minor, " +
                "currency_code, amount_base_minor, sort_order) " +
                "VALUES (1, 1, 'debit', 7, 'INR', 7, 99)",
            0,
        )
        raw.close()

        val results = check().runAll()
        val failing = results.filterNot { it.passed }
        assertEquals(1, failing.size)
        assertTrue(failing[0].check.startsWith("1."))
        assertTrue(failing[0].detail.contains("≠"), "must name the imbalance: ${failing[0].detail}")
    }

    @Test
    fun `missing lifecycle event is caught by check 6`() {
        val raw = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        raw.execute(null, "DELETE FROM txn_events WHERE txn_id = 1", 0)
        raw.close()

        val results = check().runAll()
        val failing = results.filterNot { it.passed }
        assertEquals(1, failing.size)
        assertTrue(failing[0].check.startsWith("6."))
    }

    @Test
    fun `results carry the specification wording`() {
        val results = check().runAll()
        assertTrue(results[0].check.contains("INV-1"))
        assertTrue(results[3].check.contains("E11/P11"))
        assertTrue(results[4].check.contains("E17/P05"))
        assertTrue(results[6].check.contains("E14"))
        assertTrue(results[7].check.contains("D-006"))
    }
}
