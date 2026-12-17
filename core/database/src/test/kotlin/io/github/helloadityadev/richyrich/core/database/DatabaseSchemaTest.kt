package io.github.helloadityadev.richyrich.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Backlog task 1.6 verification: the schema matches DATABASE_SCHEMA.md
 * (v0.2) — tables, constraints, the append-only posting discipline and the
 * exactly-once recurring run-book, exercised against a real in-memory
 * SQLite database.
 */
class DatabaseSchemaTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private val db = RichyRichDatabase(driver).also { RichyRichDatabase.Schema.create(driver) }

    @AfterTest fun tearDown() {
        driver.close()
    }

    private fun seedCurrencyAndAccount(): Long {
        db.currencyQueries.insertCurrency("INR", 2, "₹", "Indian Rupee")
        db.accountQueries.insertAccount(
            name = "Assets:Bank",
            type = "asset",
            subtype = null,
            currency_code = "INR",
            parent_id = null,
            icon = null,
            color = null,
            sort_order = 0,
            created_at = 1000L,
            updated_at = 1000L,
        )
        return db.accountQueries.lastInsertRowId().executeAsOne()
    }

    private fun insertPostedTxn(
        guid: String,
        idempotency_key: String?,
        txn_type: String,
    ): Long {
        db.txnQueries.insertTxn(
            guid = guid,
            idempotency_key = idempotency_key,
            date_local = "2027-01-01",
            status = "posted",
            txn_type = txn_type,
            payee_id = null,
            note = null,
            payload_json = null,
            void_reason = null,
            reverses_txn_id = null,
            refund_of_txn_id = null,
            supersedes_txn_id = null,
            created_at = 1000L,
            posted_at = 1000L,
            updated_at = 1000L,
        )
        return db.accountQueries.lastInsertRowId().executeAsOne()
    }

    @Test fun schemaCreatesAndSeeds() {
        val accountId = seedCurrencyAndAccount()
        assertTrue(accountId > 0)
        assertEquals(1L, db.accountQueries.countAccounts().executeAsOne())
        assertEquals(
            1,
            db.currencyQueries
                .selectAllCurrencies()
                .executeAsList()
                .size,
        )
        val inr = db.currencyQueries.selectCurrency("INR").executeAsOne()
        assertEquals(2, inr.exponent)
    }

    @Test fun settingsUpsertRoundTrips() {
        db.settingsQueries.upsertSetting("base_currency", "INR", 1L)
        db.settingsQueries.upsertSetting("base_currency", "INR", 2L)
        assertEquals("INR", db.settingsQueries.selectSetting("base_currency").executeAsOne())
    }

    @Test fun idempotencyKeyIsUnique() {
        seedCurrencyAndAccount()
        insertPostedTxn("t1", "key-1", "income")
        // a retry with the same key collides — the database implements E14
        assertFailsWith<Exception> { insertPostedTxn("t2", "key-1", "expense") }
        // a different key is fine (deliberate duplicates remain representable)
        insertPostedTxn("t3", "key-2", "expense")
        assertEquals(2L, db.txnQueries.countTxns().executeAsOne())
    }

    @Test fun guidIsUnique() {
        seedCurrencyAndAccount()
        insertPostedTxn("t1", null, "income")
        assertFailsWith<Exception> { insertPostedTxn("t1", null, "expense") }
    }

    @Test fun anEntryIsReversedAtMostOnceAtTheDatabaseLevel() {
        seedCurrencyAndAccount()
        val original = insertPostedTxn("t1", null, "expense")
        db.txnQueries.insertTxn(
            guid = "t2",
            idempotency_key = null,
            date_local = "2027-01-02",
            status = "posted",
            txn_type = "reversal",
            payee_id = null,
            note = null,
            payload_json = null,
            void_reason = "duplicate",
            reverses_txn_id = original,
            refund_of_txn_id = null,
            supersedes_txn_id = null,
            created_at = 1000L,
            posted_at = 1000L,
            updated_at = 1000L,
        )
        // the second reversal of the same original violates UNIQUE(reverses_txn_id) — INV-9
        assertFailsWith<Exception> {
            db.txnQueries.insertTxn(
                guid = "t4",
                idempotency_key = null,
                date_local = "2027-01-04",
                status = "posted",
                txn_type = "reversal",
                payee_id = null,
                note = null,
                payload_json = null,
                void_reason = "again",
                reverses_txn_id = original,
                refund_of_txn_id = null,
                supersedes_txn_id = null,
                created_at = 1000L,
                posted_at = 1000L,
                updated_at = 1000L,
            )
        }
    }

    @Test fun postingRowsAreImmutable() {
        val accountId = seedCurrencyAndAccount()
        val txnId = insertPostedTxn("t1", null, "income")
        db.postingQueries.insertPosting(
            txn_id = txnId,
            account_id = accountId,
            side = "debit",
            amount_minor = 1_000_000,
            currency_code = "INR",
            amount_base_minor = 1_000_000,
            fx_rate = null,
            rate_as_of = null,
            sort_order = 0,
        )
        // INV-7, database side: no UPDATE, no DELETE — ever
        assertFailsWith<Exception> {
            driver.execute(null, "UPDATE posting SET amount_minor = 5", 0) {}
        }
        assertFailsWith<Exception> {
            driver.execute(null, "DELETE FROM posting", 0) {}
        }
        assertEquals(1L, db.postingQueries.countPostings().executeAsOne())
    }

    @Test fun postingAmountsMustBePositive() {
        val accountId = seedCurrencyAndAccount()
        val txnId = insertPostedTxn("t1", null, "expense")
        assertFailsWith<Exception> {
            db.postingQueries.insertPosting(
                txn_id = txnId,
                account_id = accountId,
                side = "debit",
                amount_minor = 0,
                currency_code = "INR",
                amount_base_minor = 0,
                fx_rate = null,
                rate_as_of = null,
                sort_order = 0,
            )
        }
        assertFailsWith<Exception> {
            db.postingQueries.insertPosting(
                txn_id = txnId,
                account_id = accountId,
                side = "debit",
                amount_minor = -5,
                currency_code = "INR",
                amount_base_minor = -5,
                fx_rate = null,
                rate_as_of = null,
                sort_order = 0,
            )
        }
    }

    @Test fun balancesSumOverAllPostingsViaTheView() {
        val accountId = seedCurrencyAndAccount()
        val t1 = insertPostedTxn("t1", null, "income")
        val t2 = insertPostedTxn("t2", null, "expense")
        db.postingQueries.insertPosting(t1, accountId, "debit", 1_000_000, "INR", 1_000_000, null, null, 0)
        db.postingQueries.insertPosting(t2, accountId, "credit", 250_000, "INR", 250_000, null, null, 0)
        val sums = db.postingQueries.debitCreditSumsForAccount(accountId).executeAsOne()
        assertEquals(1_000_000L, sums.debit_sum)
        assertEquals(250_000L, sums.credit_sum)
    }

    @Test fun recurringInstancesAreExactlyOncePerDate() {
        seedCurrencyAndAccount()
        db.recurringQueries.insertRule(
            frequency = "monthly",
            day_of_month = 5,
            weekday = null,
            next_run_at = 0,
            auto_post = 0,
            template_json = "{}",
            active = 1,
            created_at = 1000L,
            updated_at = 1000L,
        )
        val ruleId = db.accountQueries.lastInsertRowId().executeAsOne()
        db.recurringQueries.insertInstance(ruleId, "2027-01-05", "pending", null, null, 1000L, 1000L)
        // the crash-retry: the same (rule, date) cannot materialise twice — P10
        assertFailsWith<Exception> {
            db.recurringQueries.insertInstance(ruleId, "2027-01-05", "pending", null, null, 1000L, 1000L)
        }
        db.recurringQueries.insertInstance(ruleId, "2027-02-05", "pending", null, null, 1000L, 1000L)
        assertEquals(2L, db.recurringQueries.countInstancesForRule(ruleId).executeAsOne())
    }

    @Test fun auditTrailIsAppendOnlyAndTyped() {
        seedCurrencyAndAccount()
        val txnId = insertPostedTxn("t1", null, "income")
        db.txn_eventsQueries.insertEvent(txnId, "posted", "user", 1000L, "{}")
        assertEquals(
            1,
            db.txn_eventsQueries
                .selectEventsForTxn(txnId)
                .executeAsList()
                .size,
        )
        assertFailsWith<Exception> {
            db.txn_eventsQueries.insertEvent(txnId, "exploded", "user", 1000L, "{}")
        }
    }

    @Test fun ftsSearchIndexTableExists() {
        seedCurrencyAndAccount()
        insertPostedTxn("t1", null, "income")
        // contentless FTS5: a successful row insert proves the virtual table
        // exists and accepts population (MATCH queries arrive with Track 3.7)
        driver.execute(
            null,
            "INSERT INTO search_index(txn_id, note, payee, category, tag) VALUES " +
                "('t1', 'coffee', 'Blue Tokai', 'Food', 'drinks')",
            0,
        ) {}
    }
}
