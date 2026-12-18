package io.github.helloadityadev.richyrich.app.settings

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Track 2.5 § D acceptance: the app-facing backup/restore path over the
 * REAL database — export → RICHY-BACKUP container → verify → restore
 * must reproduce the identical book (balances included), and a failed
 * restore must leave the current book intact.
 *
 * [BackupService] itself is Android-only (SAF/Context), so these tests
 * drive the SAME three collaborators it composes: JournalRepository export
 * rows → Journal rebuild → container — plus the repository's atomic
 * rebuild path, on real SQLite.
 */
class BackupRestoreRoundTripTest {
    private lateinit var driver: SqlDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository

    @AfterTest
    fun tearDown() {
        if (this::driver.isInitialized) driver.close()
    }

    private fun seeded(): JournalRepository {
        val (d, database, repository) = seededJournalRepository()
        driver = d
        db = database
        repo = repository
        return repository
    }

    @Test
    fun `export rows carry the whole book`() {
        val repo = seeded()
        assertEquals(3L, repo.accountCount())
        assertEquals(2L, repo.countTxns())
        assertEquals(4L, repo.countPostings())
        val rows = repo.postedTxnRows()
        assertEquals(listOf("g1", "g2"), rows.map { it.guid })
        val byTxn = repo.postingsByTxn()
        assertEquals(2, byTxn[rows[0].id]?.size)
        val range = repo.dateRange()
        assertEquals("2026-01-01" to "2026-01-02", range)
    }

    @Test
    fun `full rebuild reproduces identical balances (round-trip identity)`() {
        val repo = seeded()
        val before = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        val netWorthBefore = repo.netWorthAtBookValue()

        // Export → snapshot JSON → import as a domain journal.
        val json = exportSnapshotJson(repo)
        val snapshot =
            io.github.helloadityadev.richyrich.core.backup.BackupPayloadCodec
                .decode(json)
        val journal =
            io.github.helloadityadev.richyrich.domain.engine.Journal
                .import(snapshot)

        // Wipe the book (a different book lives here now).
        repo.addAccount("Assets:Other", "asset", null, "INR")
        assertTrue(repo.accountCount() == 4L)

        // Atomic rebuild from the backup's journal.
        assertTrue(repo.rebuildFromJournal(journal))
        assertEquals(3L, repo.accountCount())
        assertEquals(2L, repo.countTxns())
        assertEquals(4L, repo.countPostings())
        val after = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        assertEquals(before, after)
        assertEquals(netWorthBefore, repo.netWorthAtBookValue())
        // The book's base-currency setting travelled with the restore.
        assertEquals("INR", repo.setting(SettingsRepository.KEY_BASE_CURRENCY))
    }

    @Test
    fun `container round-trip through the real journal`() {
        val repo = seeded()
        val json = exportSnapshotJson(repo)
        val file =
            io.github.helloadityadev.richyrich.core.backup.RichyBackup.create(
                passphrase = "correct horse battery staple".toCharArray(),
                snapshotJson = json,
                appVersion = "0.1.0",
                schemaVersion = 1,
                baseCurrency = "INR",
                counts =
                    io.github.helloadityadev.richyrich.core.backup.BackupHeader.BackupCounts(
                        accounts = 3,
                        txns = 2,
                        postings = 4,
                    ),
                kdf =
                    io.github.helloadityadev.richyrich.core.backup.RichyBackup
                        .KdfSpec(mKib = 8 * 1024, t = 1, p = 1),
            )
        // Header preview WITHOUT the passphrase (restore step 1).
        val header =
            io.github.helloadityadev.richyrich.core.backup.RichyBackup
                .readHeader(file)
                .getOrThrow()
        assertEquals(3, header.counts.accounts)
        assertEquals("INR", header.base_currency)
        // Verify + decrypt (restore step 2).
        val restored =
            io.github.helloadityadev.richyrich.core.backup.RichyBackup
                .restore("correct horse battery staple".toCharArray(), file)
                .getOrThrow()
        assertEquals(json, restored.snapshotJson)
        // And the decrypted snapshot rebuilds the same balances.
        val journal =
            io.github.helloadityadev.richyrich.domain.engine.Journal.import(
                io.github.helloadityadev.richyrich.core.backup.BackupPayloadCodec
                    .decode(restored.snapshotJson),
            )
        assertTrue(repo.rebuildFromJournal(journal))
        assertEquals(3L, repo.accountCount())
        assertEquals(2L, repo.countTxns())
    }

    @Test
    fun `restore failure leaves the current book untouched`() {
        val repo = seeded()
        val before = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()

        // A restore that fails mid-way (posting references an account the
        // snapshot never declared) rolls back completely: SQLite transaction
        // semantics leave the live book untouched.
        val badJournal =
            io.github.helloadityadev.richyrich.domain.engine.Journal("INR").apply {
                addAccount("Assets:Ghost", io.github.helloadityadev.richyrich.domain.model.AccountType.ASSET)
                txns.add(
                    io.github.helloadityadev.richyrich.domain.model.Txn(
                        guid = "ghost-1",
                        date = "2026-01-01",
                        txnType = io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE,
                        postings =
                            listOf(
                                io.github.helloadityadev.richyrich.domain.model.Posting(
                                    "ghost-1",
                                    "Missing:Account",
                                    io.github.helloadityadev.richyrich.domain.model.Side.DEBIT,
                                    100L,
                                    "INR",
                                    100L,
                                ),
                            ),
                    ),
                )
            }
        assertFalse(repo.rebuildFromJournal(badJournal))
        // The book is untouched by the failed attempt.
        val after = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        assertEquals(before, after)
        assertEquals(3L, repo.accountCount())
    }
}

/** The same export the app's BackupService.snapshotJson() composes. */
internal fun exportSnapshotJson(repo: JournalRepository): String {
    val journal =
        io.github.helloadityadev.richyrich.domain.engine.Journal(
            repo.setting(SettingsRepository.KEY_BASE_CURRENCY) ?: "INR",
        )
    repo.accountRows().forEach { row ->
        journal.addAccount(
            row.name,
            io.github.helloadityadev.richyrich.domain.model.AccountType
                .valueOf(row.type.uppercase()),
            row.currencyCode,
        )
    }
    val byTxn = repo.postingsByTxn()
    repo.postedTxnRows().forEach { t ->
        val txn =
            io.github.helloadityadev.richyrich.domain.model.Txn(
                guid = t.guid,
                date = t.dateLocal,
                txnType =
                    io.github.helloadityadev.richyrich.domain.model.TxnType
                        .valueOf(t.txnType.uppercase()),
                idempotencyKey = t.idempotencyKey,
                status = t.status,
                seq = t.seq,
                note = t.note,
                voidReason = t.voidReason,
                reverses = t.reversesGuid,
                refunds = t.refundsGuid,
                supersedes = t.supersedesGuid,
                postings =
                    byTxn[t.id].orEmpty().map { p ->
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            t.guid,
                            p.accountName,
                            if (p.side == "debit") {
                                io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
                            } else {
                                io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
                            },
                            p.amountMinor,
                            p.currencyCode,
                            p.amountBaseMinor,
                        )
                    },
            )
        journal.txns.add(txn)
        journal.byGuid[t.guid] = txn
        val key = t.idempotencyKey
        if (key != null) journal.byKey[key] = txn
    }
    return io.github.helloadityadev.richyrich.core.backup.BackupPayloadCodec
        .encode(journal.export())
}
