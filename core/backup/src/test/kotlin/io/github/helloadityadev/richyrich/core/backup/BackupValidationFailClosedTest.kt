package io.github.helloadityadev.richyrich.core.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * S-015 P1-E — the malformed-metadata restore matrix. Every case feeds a
 * CRAFTED payload (the decode path a hostile/corrupt backup would take)
 * through the PRODUCTION restore and proves it FAILS CLOSED: the restore
 * returns false AND the existing populated book — journal, metadata and
 * FTS index — is completely unchanged. Nothing may be silently rooted,
 * dropped, flattened or overwritten.
 */
class BackupValidationFailClosedTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-s015", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        RichyRichDatabase.Schema.create(driver)
        db = RichyRichDatabase(driver)
        repo = JournalRepository(db, driver, clock = { 42L })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        repo.post(
            Txn(
                guid = "live-1",
                date = "2026-01-01",
                txnType = TxnType.EXPENSE,
                status = "posted",
                seq = 1,
                note = "live note",
                postings =
                    listOf(
                        Posting("live-1", "Expenses:Food", Side.DEBIT, 1_000, "INR", 1_000),
                        Posting("live-1", "Assets:Bank", Side.CREDIT, 1_000, "INR", 1_000),
                    ),
            ),
            repo.accountIdsByName(),
        )
        repo.addTagsToTxn(
            db.txnQueries
                .selectTxnByGuid("live-1")
                .executeAsOne()
                .id,
            listOf("live-tag"),
        )
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    /** A minimal VALID payload journal (one account pair, no txns). */
    private fun validJournal(): Journal =
        Journal("INR").apply {
            addAccount("Assets:New", AccountType.ASSET)
            addAccount("Expenses:New", AccountType.EXPENSE)
        }

    /** Snapshot of the live book's full observable state. */
    private fun snapshotBook(): Triple<Map<String, Long>, Map<String, List<String>>, Long> =
        Triple(
            repo.accountTotals().map { it.name to it.balanceMinor }.toMap(),
            repo.tagsByTxnGuid(),
            db.search_indexQueries.countIndexRows().executeAsOne(),
        )

    private fun assertBookUnchanged(before: Triple<Map<String, Long>, Map<String, List<String>>, Long>) {
        assertEquals(before, snapshotBook(), "the live book must be untouched by a rejected restore")
        assertEquals("INR", repo.setting("book.base_currency"))
    }

    private fun restore(
        journal: Journal,
        metadata: JournalRepository.BackupMetadata,
    ): Boolean = repo.rebuildFromSnapshot(journal, metadata)

    @Test
    fun `missing parent account is rejected`() {
        val before = snapshotBook()
        val metadata =
            JournalRepository.BackupMetadata(
                accountMetadata =
                    mapOf(
                        "Expenses:New" to JournalRepository.AccountBackupMetadata(parentName = "Does:NotExist"),
                    ),
            )
        assertFalse(restore(validJournal(), metadata))
        assertBookUnchanged(before)
    }

    @Test
    fun `self-parent is rejected`() {
        val before = snapshotBook()
        val metadata =
            JournalRepository.BackupMetadata(
                accountMetadata =
                    mapOf(
                        "Expenses:New" to JournalRepository.AccountBackupMetadata(parentName = "Expenses:New"),
                    ),
            )
        assertFalse(restore(validJournal(), metadata))
        assertBookUnchanged(before)
    }

    @Test
    fun `parent cycle is rejected`() {
        val before = snapshotBook()
        val metadata =
            JournalRepository.BackupMetadata(
                accountMetadata =
                    mapOf(
                        "Assets:New" to JournalRepository.AccountBackupMetadata(parentName = "Expenses:New"),
                        "Expenses:New" to JournalRepository.AccountBackupMetadata(parentName = "Assets:New"),
                    ),
            )
        assertFalse(restore(validJournal(), metadata))
        assertBookUnchanged(before)
    }

    @Test
    fun `merge marker with missing target is rejected`() {
        val before = snapshotBook()
        val metadata =
            JournalRepository.BackupMetadata(
                accountMetadata =
                    mapOf(
                        "Expenses:New" to JournalRepository.AccountBackupMetadata(subtype = "merged_into:Ghost"),
                    ),
            )
        assertFalse(restore(validJournal(), metadata))
        assertBookUnchanged(before)
    }

    @Test
    fun `merge marker onto a non-category account is rejected`() {
        val before = snapshotBook()
        val metadata =
            JournalRepository.BackupMetadata(
                accountMetadata =
                    mapOf(
                        "Expenses:New" to JournalRepository.AccountBackupMetadata(subtype = "merged_into:Assets:New"),
                    ),
            )
        assertFalse(restore(validJournal(), metadata))
        assertBookUnchanged(before)
    }

    @Test
    fun `txn payee reference outside the directory is rejected`() {
        val before = snapshotBook()
        // A journal with one txn whose metadata payee is NOT in the directory.
        val journal =
            Journal("INR").apply {
                addAccount("Assets:New", AccountType.ASSET)
                addAccount("Expenses:New", AccountType.EXPENSE)
                val t =
                    Txn(
                        guid = "p1",
                        date = "2026-01-01",
                        txnType = TxnType.EXPENSE,
                        status = "posted",
                        seq = 1,
                        postings =
                            listOf(
                                Posting("p1", "Expenses:New", Side.DEBIT, 5, "INR", 5),
                                Posting("p1", "Assets:New", Side.CREDIT, 5, "INR", 5),
                            ),
                    )
                txns.add(t)
                byGuid[t.guid] = t
            }
        assertFalse(
            restore(
                journal,
                JournalRepository.BackupMetadata(
                    payees = listOf("Known Payee"),
                    txnPayees = mapOf("p1" to "Unknown Payee"),
                ),
            ),
        )
        // And the local `metadata` var stays unused — the call above is the case.
        assertBookUnchanged(before)
    }

    @Test
    fun `txn tag reference outside the vocabulary is rejected`() {
        val before = snapshotBook()
        val journal =
            Journal("INR").apply {
                addAccount("Assets:New", AccountType.ASSET)
                addAccount("Expenses:New", AccountType.EXPENSE)
            }
        assertFalse(
            restore(
                journal,
                JournalRepository.BackupMetadata(
                    tags = listOf("known"),
                    txnTags = mapOf("live-1" to listOf("ghost-tag")),
                ),
            ),
        )
        assertBookUnchanged(before)
    }

    @Test
    fun `tag or payee metadata with an unknown txn guid is rejected`() {
        val before = snapshotBook()
        val journal = validJournal()
        assertFalse(
            restore(
                journal,
                JournalRepository.BackupMetadata(
                    payees = listOf("P"),
                    txnPayees = mapOf("no-such-guid" to "P"),
                ),
            ),
        )
        assertBookUnchanged(before)
        assertFalse(
            restore(
                journal,
                JournalRepository.BackupMetadata(
                    tags = listOf("T"),
                    txnTags = mapOf("no-such-guid" to listOf("T")),
                ),
            ),
        )
        assertBookUnchanged(before)
    }

    @Test
    fun `duplicate account payee or tag names in the payload are rejected`() {
        val before = snapshotBook()
        // Duplicate accounts: the DOMAIN engine rejects the duplicate at
        // journal construction (fail-closed even before the repository).
        val dupAccounts =
            runCatching {
                Journal("INR").apply {
                    addAccount("Assets:New", AccountType.ASSET)
                    addAccount("Assets:New", AccountType.ASSET)
                }
            }
        assertTrue(dupAccounts.isFailure, "duplicate account names must not build a journal")
        // Duplicate payee directory entries.
        assertFalse(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(payees = listOf("Dup", "Dup")),
            ),
        )
        // Duplicate tag directory entries.
        assertFalse(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(tags = listOf("dup", "dup")),
            ),
        )
        assertBookUnchanged(before)
    }

    @Test
    fun `settings outside the book-scoped allowlist are rejected - device state cannot be overwritten`() {
        repo.setSetting("app.theme", "DARK") // device-scoped, must survive untouched
        val before = snapshotBook()
        assertFalse(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(
                    settings =
                        mapOf(
                            "app.theme" to "LIGHT", // hostile overwrite attempt
                            "onboarding.step" to "5",
                        ),
                ),
            ),
        )
        assertBookUnchanged(before)
        assertEquals("DARK", repo.setting("app.theme"), "device-scoped setting must not change")
        // The approved prefixes still restore fine (this restore REPLACES the
        // book by design; it simply cannot carry app.* keys).
        assertTrue(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(
                    settings =
                        mapOf(
                            "book.locale_tag" to "en-IN",
                            "recurring.v1.index" to "Rent",
                        ),
                ),
            ),
        )
        assertEquals("en-IN", repo.setting("book.locale_tag"))
        assertEquals("Rent", repo.setting("recurring.v1.index"))
        // A successful restore still does NOT write device-scoped keys.
        assertEquals(null, repo.setting("app.theme"), "valid restores never carry device-scoped settings")
    }

    @Test
    fun `journal link guid that does not resolve is rejected`() {
        val before = snapshotBook()
        val journal =
            Journal("INR").apply {
                addAccount("Assets:New", AccountType.ASSET)
                addAccount("Expenses:New", AccountType.EXPENSE)
                val t =
                    Txn(
                        guid = "r1",
                        date = "2026-01-01",
                        txnType = TxnType.REVERSAL,
                        reverses = "no-such-original",
                        status = "posted",
                        seq = 1,
                        postings =
                            listOf(
                                Posting("r1", "Assets:New", Side.DEBIT, 5, "INR", 5),
                                Posting("r1", "Expenses:New", Side.CREDIT, 5, "INR", 5),
                            ),
                    )
                txns.add(t)
                byGuid[t.guid] = t
            }
        assertFalse(restore(journal, JournalRepository.BackupMetadata()))
        assertBookUnchanged(before)
    }

    @Test
    fun `control characters in payload names are rejected`() {
        val before = snapshotBook()
        // A control character (U+001F) smuggled into a tag name through a
        // crafted payload — rejected by name safety regardless of the CSV
        // encoding choice (S-016: tags are JSON in CSV now).
        assertFalse(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(tags = listOf("bad\u001Ftag")),
            ),
        )
        assertFalse(
            restore(
                validJournal(),
                JournalRepository.BackupMetadata(payees = listOf("bad payee")),
            ),
        )
        assertBookUnchanged(before)
    }
}
