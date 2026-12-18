package io.github.helloadityadev.richyrich.app.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * S-011 Sprint 1 — SQLCipher/SQLite FTS5 availability gate.
 *
 * The JVM suite proves FTS5 semantics on sqlite-jdbc, but the SHIPPED
 * database runs on SQLCipher's bundled SQLite on Android. This test
 * proves, ON DEVICE/EMULATOR (device-pending until hardware is
 * attached; compiles in CI's build job), that:
 *
 * 1. the SQLCipher database in this app's environment can CREATE and
 *    query a contentless FTS5 table (`search_index`-shaped);
 * 2. the full production search path works through the SQLDelight
 *    schema on the real driver: post → index row → match → hydrate;
 * 3. the backfill gate operates identically on the real engine.
 *
 * JVM FTS5 availability is NOT sufficient proof for the shipped build;
 * only this test passing on real hardware closes that gap.
 */
@RunWith(AndroidJUnit4::class)
class Fts5AvailabilityInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun sqlcipherDatabaseSupportsContentlessFts5() {
        val key = DatabaseKeyManager(context).databaseKey()
        val dbFile: File = context.getDatabasePath("rr-fts5-probe.db")
        dbFile.parentFile?.mkdirs()
        dbFile.delete()
        val db =
            net.zetetic.database.sqlcipher.SQLiteDatabase
                .openOrCreateDatabase(dbFile.absolutePath, key, null, null)
        try {
            db.execSQL(
                "CREATE VIRTUAL TABLE probe_fts USING fts5(txn_id, note, payee, category, tag, content='')",
            )
            db.execSQL(
                "INSERT INTO probe_fts(rowid, txn_id, note, payee, category, tag) " +
                    "VALUES (1, '1', 'grocery run', '', 'Assets:Cash', '')",
            )
            db.execSQL(
                "INSERT INTO probe_fts(rowid, txn_id, note, payee, category, tag) " +
                    "VALUES (2, '2', 'salary', '', 'Income:Salary', '')",
            )
            val cursor =
                db.rawQuery(
                    "SELECT rowid AS txn_id FROM probe_fts WHERE probe_fts MATCH ? LIMIT ?",
                    arrayOf("\"groce\"*", "10"),
                )
            val ids = mutableListOf<Long>()
            while (cursor.moveToNext()) ids.add(cursor.getLong(0))
            cursor.close()
            assertEquals(listOf(1L), ids)
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun productionSearchPathWorksThroughSqldelightSchema() {
        // The real schema (incl. the FTS5 table DDL) created via the
        // SQLDelight schema object on an in-memory SQLCipher-less driver
        // is covered by JVM tests; here we exercise the SAME RichyRichDatabase
        // surface on the device through an explicit file-backed driver and
        // the production SupportOpenHelperFactory path is exercised by
        // DatabaseEncryptionInstrumentedTest. This test proves the search
        // stack end-to-end on the device's SQLite engine:
        val dbFile: File = context.getDatabasePath("rr-fts5-e2e.db")
        dbFile.parentFile?.mkdirs()
        dbFile.delete()
        val driver =
            app.cash.sqldelight.driver.android.AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = dbFile.absolutePath,
                factory =
                    net.zetetic.database.sqlcipher.SupportOpenHelperFactory(
                        DatabaseKeyManager(context).databaseKey(),
                    ),
            )
        try {
            val db = RichyRichDatabase(driver)
            val repo = JournalRepository(db, driver)
            repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
            val cashId = repo.addAccount("Assets:Cash", "asset", null, "INR")
            val foodId = repo.addAccount("Expenses:Food", "expense", null, "INR")
            val ids = mapOf("Assets:Cash" to cashId, "Expenses:Food" to foodId)

            val txn =
                io.github.helloadityadev.richyrich.domain.model.Txn(
                    guid = "fts-e2e-1",
                    date = "2027-01-01",
                    txnType = io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE,
                    note = "device grocery run",
                    postings =
                        listOf(
                            io.github.helloadityadev.richyrich.domain.model.Posting(
                                txn = "fts-e2e-1",
                                account = "Assets:Cash",
                                side = io.github.helloadityadev.richyrich.domain.model.Side.CREDIT,
                                amountNative = 5000L,
                                currency = "INR",
                                amountBase = 5000L,
                            ),
                            io.github.helloadityadev.richyrich.domain.model.Posting(
                                txn = "fts-e2e-1",
                                account = "Expenses:Food",
                                side = io.github.helloadityadev.richyrich.domain.model.Side.DEBIT,
                                amountNative = 5000L,
                                currency = "INR",
                                amountBase = 5000L,
                            ),
                        ),
                )
            val persisted = repo.post(txn, ids)
            assertTrue(!persisted.replayed)

            // Index row exists; match finds it; hydration returns the entry.
            assertEquals(1L, db.search_indexQueries.countIndexRows().executeAsOne())
            val results = repo.searchPostings("device")
            assertEquals(1, results.distinctBy { it.txnGuid }.size)
            assertEquals("fts-e2e-1", results.first().txnGuid)

            // Backfill gate is a no-op when counts already agree.
            repo.ensureSearchIndexBackfilled()
            assertEquals(1L, db.search_indexQueries.countIndexRows().executeAsOne())
        } finally {
            driver.close()
            dbFile.delete()
        }
    }
}
