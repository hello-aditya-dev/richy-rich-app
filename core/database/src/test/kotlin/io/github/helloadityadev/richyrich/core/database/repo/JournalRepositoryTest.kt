package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Backlog task 1.7 — the atomic repository, tested against real file-backed
 * SQLite: one transaction per entry, rollback on every failure path,
 * idempotent replays, typed errors, crash-mid-write recovery (connection
 * dropped inside an open transaction) and restart continuation.
 */
class JournalRepositoryTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository
    private val accountIds = mutableMapOf<String, Long>()

    @BeforeTest fun setUp() {
        dbFile = File.createTempFile("rr-repo", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver, clock = { 42L })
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

    @AfterTest fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    private fun incomeTxn(
        guid: String,
        key: String?,
        amount: Long = 100_000,
    ): Txn =
        Txn(
            guid = guid,
            date = "2027-01-01",
            txnType = INCOME,
            idempotencyKey = key,
            postings =
                listOf(
                    Posting(guid, "Assets:Bank", DEBIT, amount, "INR", amount),
                    Posting(guid, "Income:Salary", CREDIT, amount, "INR", amount),
                ),
        )

    @Test fun atomicWritePersistsHeaderPostingsAndEvent() {
        val persisted = repo.post(incomeTxn("t1", "k1"), accountIds)
        assertFalse(persisted.replayed)
        assertEquals(1L, repo.countTxns())
        assertEquals(2L, repo.countPostings())
        assertEquals(
            1,
            db.txn_eventsQueries
                .selectEventsForTxn(persisted.id)
                .executeAsList()
                .size,
        )
        val row = db.txnQueries.selectTxnByGuid("t1").executeAsOne()
        assertEquals("posted", row.status)
        assertEquals("income", row.txn_type)
        assertEquals(42L, row.created_at)
    }

    @Test fun failureInsideTheTransactionRollsBackEverything() {
        // the second posting references an account missing from the map —
        // the failure happens AFTER the header row was inserted
        val brokenMap = mapOf("Assets:Bank" to accountIds.getValue("Assets:Bank"))
        assertFailsWith<UnknownAccountError> { repo.post(incomeTxn("t1", null), brokenMap) }
        assertEquals(0L, repo.countTxns())
        assertEquals(0L, repo.countPostings())
        assertEquals(
            0L,
            db.txn_eventsQueries
                .selectEventsForTxn(1)
                .executeAsList()
                .size
                .toLong(),
        )
    }

    @Test fun constraintFailureRollsBackEverything() {
        // a CHECK-violating posting (zero amount) fails at the database level
        val bad =
            Txn(
                guid = "t1",
                date = "2027-01-01",
                txnType = EXPENSE,
                idempotencyKey = null,
                postings =
                    listOf(
                        Posting("t1", "Expenses:Food", DEBIT, 0, "INR", 0),
                        Posting("t1", "Assets:Cash", CREDIT, 0, "INR", 0),
                    ),
            )
        assertFailsWith<ConstraintViolation> { repo.post(bad, accountIds) }
        assertEquals(0L, repo.countTxns())
    }

    @Test fun idempotentReplayReturnsTheExistingRow() {
        val first = repo.post(incomeTxn("t1", "same-key"), accountIds)
        val replay = repo.post(incomeTxn("t1", "same-key"), accountIds)
        assertEquals(first.id, replay.id)
        assertTrue(replay.replayed)
        assertEquals(1L, repo.countTxns())
        assertEquals(2L, repo.countPostings())
    }

    @Test fun sameKeyWithDifferentPayloadIsATypedError() {
        repo.post(incomeTxn("t1", "same-key"), accountIds)
        assertFailsWith<DuplicateKeyError> {
            repo.post(incomeTxn("t2", "same-key", amount = 999), accountIds)
        }
        assertEquals(1L, repo.countTxns())
    }

    @Test fun duplicateGuidSurfacesAsTypedConstraintViolation() {
        repo.post(incomeTxn("t1", "k1"), accountIds)
        assertFailsWith<ConstraintViolation> { repo.post(incomeTxn("t1", "k2"), accountIds) }
        assertEquals(1L, repo.countTxns())
    }

    @Test fun unknownLinkTargetIsATypedError() {
        val reversal =
            Txn(
                guid = "t1",
                date = "2027-01-02",
                txnType = EXPENSE,
                idempotencyKey = null,
                reverses = "ghost-entry",
                voidReason = "duplicate",
                postings =
                    listOf(
                        Posting("t1", "Expenses:Food", DEBIT, 100, "INR", 100),
                        Posting("t1", "Assets:Cash", CREDIT, 100, "INR", 100),
                    ),
            )
        assertFailsWith<UnknownTxnError> { repo.post(reversal, accountIds) }
        assertEquals(0L, repo.countTxns())
    }

    @Test fun duplicateAccountNameIsATypedError() {
        assertFailsWith<DuplicateAccountError> { repo.addAccount("Assets:Bank", "asset", null, "INR") }
    }

    @Test fun crashMidWriteLeavesNoPartialState() {
        // simulate process death INSIDE an open write transaction: a plain
        // JDBC connection begins a transaction, writes the header, then the
        // process dies (connection closed, never committed) — SQLite's
        // journal rollback must discard the write on recovery
        val url = "jdbc:sqlite:${dbFile.absolutePath}"
        java.sql.DriverManager.getConnection(url).use { connection ->
            connection.autoCommit = false
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "INSERT INTO txn(guid, date_local, status, txn_type, created_at, updated_at) " +
                        "VALUES ('t1', '2027-01-01', 'posted', 'income', 1, 1)",
                )
            }
            // no commit — the "process" dies here (use{} closes the connection)
        }

        val reopenedDriver = JdbcSqliteDriver(url)
        try {
            val reopened = RichyRichDatabase(reopenedDriver)
            assertEquals(0L, reopened.txnQueries.countTxns().executeAsOne(), "the crashed write must be rolled back")
            assertEquals(0L, reopened.postingQueries.countPostings().executeAsOne())
        } finally {
            reopenedDriver.close()
        }
    }

    @Test fun restartRecoversAllStateAndContinuesPosting() {
        repo.post(incomeTxn("t1", "k1"), accountIds)
        repo.post(incomeTxn("t2", "k2"), accountIds)
        driver.close()

        val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        try {
            val reopenedDb = RichyRichDatabase(reopenedDriver)
            val reopenedRepo = JournalRepository(reopenedDb, driver, clock = { 42L })
            assertEquals(2L, reopenedRepo.countTxns())
            assertEquals(4L, reopenedRepo.countPostings())
            assertEquals(200_000L, reopenedRepo.accountTotals().first { it.name == "Assets:Bank" }.balanceMinor)
            // and posting continues after the restart, idempotency intact
            val replay = reopenedRepo.post(incomeTxn("t1", "k1"), accountIds)
            assertTrue(replay.replayed)
            reopenedRepo.post(incomeTxn("t3", "k3"), accountIds)
            assertEquals(3L, reopenedRepo.countTxns())
        } finally {
            reopenedDriver.close()
        }
    }

    @Test fun crossConnectionDuplicateSubmissionCreatesExactlyOneRow() {
        // two independent connections race the same idempotency key
        val otherDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        try {
            val otherRepo = JournalRepository(RichyRichDatabase(otherDriver), otherDriver, clock = { 42L })
            val first = repo.post(incomeTxn("t1", "race-key"), accountIds)
            val second = otherRepo.post(incomeTxn("t1", "race-key"), accountIds)
            // whichever lost the race replays the winner — exactly one row exists
            assertEquals(first.id, second.id)
            assertTrue(second.replayed)
            assertEquals(1L, repo.countTxns())
            assertEquals(2L, repo.countPostings())
        } finally {
            otherDriver.close()
        }
    }

    @Test fun crossConnectionConflictingPayloadIsRejected() {
        val otherDriver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        try {
            val otherRepo = JournalRepository(RichyRichDatabase(otherDriver), otherDriver, clock = { 42L })
            repo.post(incomeTxn("t1", "race-key"), accountIds)
            assertFailsWith<DuplicateKeyError> {
                otherRepo.post(incomeTxn("t2", "race-key", amount = 555), accountIds)
            }
            assertEquals(1L, repo.countTxns())
        } finally {
            otherDriver.close()
        }
    }
}
