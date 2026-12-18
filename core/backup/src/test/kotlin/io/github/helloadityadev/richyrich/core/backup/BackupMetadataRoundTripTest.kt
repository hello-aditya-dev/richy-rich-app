package io.github.helloadityadev.richyrich.core.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S-014 workstream A — the metadata round-trip gate over the PRODUCTION
 * payload codec + PRODUCTION atomic restore path (real file-backed
 * SQLite). Proves everything S-013 shipped survives backup/restore
 * exactly: category hierarchy, merge-fold markers, archived state,
 * sort order, the tag vocabulary + many-to-many assignments, the payee
 * directory + per-txn links, reverses links, and book-scoped settings —
 * plus FTS5/search parity after restore, idempotent repeated restore,
 * failure atomicity for the new tables, and v1.0-payload compatibility.
 *
 * Lives in core:backup (which depends on core:database): the codec, the
 * repository restore path and the schema all meet here. The container
 * seal/open layer is RichyBackupTest; this suite targets the payload
 * and repository layers the container carries.
 */
class BackupMetadataRoundTripTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-s14", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        RichyRichDatabase.Schema.create(driver)
        db = RichyRichDatabase(driver)
        repo = JournalRepository(db, driver, clock = { 42L })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    private fun txnId(guid: String): Long =
        db.txnQueries
            .selectTxnByGuid(guid)
            .executeAsOne()
            .id

    // -- the synthetic book ------------------------------------------------------

    /** A book exercising every S-013 metadata shape: hierarchy, merge, tags, payees, links. */
    private fun buildBook() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Assets:Cash", "asset", null, "INR")
        repo.addAccount("Income:Salary", "income", null, "INR")
        val food = repo.createCategory("Food", "expense", null, "INR")
        repo.createCategory("Groceries", "expense", food, "INR") // child
        val dining = repo.createCategory("Dining", "expense", food, "INR") // child, merged away later
        val transport = repo.createCategory("Transport", "expense", null, "INR") // archived later
        val coffee = repo.createCategory("Coffee", "expense", null, "INR") // merge target
        val cafe = repo.createCategory("Café Trips", "expense", null, "INR") // renamed later
        repo.setCategorySortOrder(food, 10)
        repo.setCategorySortOrder(transport, 20)

        // Entry 1: plain expense w/ payee + TWO tags on Food.
        post(
            "e1",
            "2026-01-01",
            TxnType.EXPENSE,
            "Food",
            "Assets:Bank",
            25_000,
            note = "weekly groceries run",
            payee = "Sharma Store",
            tags = listOf("daily", "essentials"),
        )
        // Entry 2: expense on the CHILD category Dining, same payee re-used
        // (normalised casing/whitespace) + one shared tag.
        post(
            "e2",
            "2026-01-02",
            TxnType.EXPENSE,
            "Dining",
            "Assets:Cash",
            8_500,
            note = "dinner out",
            payee = "  sharma store ",
            tags = listOf("daily"),
        )
        // Entry 3: income, NO metadata at all.
        post("e3", "2026-01-03", TxnType.INCOME, "Income:Salary", "Assets:Bank", 500_000, note = "January salary")
        // Entry 4: split (3 postings) with tags + payee.
        post(
            "e4",
            "2026-01-04",
            TxnType.EXPENSE,
            "Groceries",
            "Assets:Bank",
            41_100,
            note = "split run",
            payee = "Big Bazaar",
            tags = listOf("essentials", "bulk"),
            extraDebits = listOf("Coffee" to 10_000, "Transport" to 5_000),
        )
        // Entry 5: transfer — NO category, NO payee, NO tags.
        post("e5", "2026-01-05", TxnType.TRANSFER, "Assets:Bank", "Assets:Cash", 50_000, note = "ATM withdrawal")

        // Void entry 5: a REVERSAL linked by guid (E9/E10).
        repo.post(
            Txn(
                guid = "e5-void",
                date = "2026-01-06",
                txnType = TxnType.REVERSAL,
                reverses = "e5",
                voidReason = "wrong amount",
                status = "posted",
                seq = 6,
                postings =
                    listOf(
                        Posting("e5-void", "Assets:Bank", Side.DEBIT, 50_000, "INR", 50_000),
                        Posting("e5-void", "Assets:Cash", Side.CREDIT, 50_000, "INR", 50_000),
                    ),
            ),
            repo.accountIdsByName(),
        )

        // Merge Dining → Coffee AFTER history exists on Dining (ADR-0004 fold).
        repo.mergeCategory(dining, coffee)
        // Archive Transport (history keeps it; pickers hide it).
        repo.archiveCategory(transport)
        // Rename Café Trips → Café Visits (display-only; FTS reindex).
        repo.renameCategory(cafe, "Café Visits")

        // A tag created then unassigned: an unused tag in the vocabulary.
        repo.addTagsToTxn(txnId("e1"), listOf("temporary-unused"))
        repo.removeTagFromTxn(txnId("e1"), repo.allTags().first { it.name == "temporary-unused" }.id)

        // Book-scoped settings that must travel.
        repo.setSetting("book.locale_tag", "en-IN")
        repo.setSetting("recurring.v1.index", "Rent|Mobile")
        // Device-scoped setting that must NOT travel.
        repo.setSetting("app.theme", "DARK")
    }

    private fun post(
        guid: String,
        date: String,
        type: TxnType,
        debitAccount: String,
        creditAccount: String,
        amount: Long,
        note: String? = null,
        payee: String? = null,
        tags: List<String> = emptyList(),
        extraDebits: List<Pair<String, Long>> = emptyList(),
    ) {
        repo.post(
            Txn(
                guid = guid,
                date = date,
                txnType = type,
                note = note,
                status = "posted",
                seq = guid.substring(1).toInt(),
                postings =
                    buildList {
                        add(Posting(guid, debitAccount, Side.DEBIT, amount, "INR", amount))
                        extraDebits.forEach { (account, amt) ->
                            add(Posting(guid, account, Side.DEBIT, amt, "INR", amt))
                        }
                        val total = amount + extraDebits.sumOf { it.second }
                        add(Posting(guid, creditAccount, Side.CREDIT, total, "INR", total))
                    },
            ),
            repo.accountIdsByName(),
            PostMetadata(payee, tags),
        )
    }

    /** The production export path, composed exactly like BackupService.snapshotJson(). */
    private fun exportJson(): String {
        val journal = Journal(repo.setting("book.base_currency") ?: "INR")
        repo.accountRows().forEach {
            journal.addAccount(
                it.name,
                AccountType.valueOf(it.type.uppercase()),
                it.currencyCode,
            )
        }
        val byTxn = repo.postingsByTxn()
        repo.postedTxnRows().forEach { t ->
            val domain =
                Txn(
                    guid = t.guid,
                    date = t.dateLocal,
                    txnType = TxnType.valueOf(t.txnType.uppercase()),
                    idempotencyKey = t.idempotencyKey,
                    status = t.status,
                    seq = t.seq,
                    note = t.note,
                    voidReason = t.voidReason,
                    reverses = t.reversesGuid,
                    refunds = t.refundsGuid,
                    supersedes = t.supersedesGuid,
                    postings =
                        byTxn[t.id].orEmpty().map {
                            Posting(
                                t.guid,
                                it.accountName,
                                if (it.side == "debit") Side.DEBIT else Side.CREDIT,
                                it.amountMinor,
                                it.currencyCode,
                                it.amountBaseMinor,
                            )
                        },
                )
            journal.txns.add(domain)
            journal.byGuid[t.guid] = domain
        }
        val metadata =
            BackupPayloadCodec.Metadata(
                payees = repo.payeeNames(),
                tags = repo.tagNames(),
                txnTags = repo.tagsByTxnGuid(),
                settings = repo.bookSettings(),
                txnPayees = repo.payeesByTxnGuid(),
            )
        val accountMetadata =
            repo.accountMetadataRows().mapValues { (_, m) ->
                JournalRepository.AccountBackupMetadata(
                    m.subtype,
                    m.parentName,
                    m.archivedAt,
                    m.sortOrder,
                    m.icon,
                    m.color,
                )
            }
        return BackupPayloadCodec.encode(journal.export(), metadata, accountMetadata)
    }

    /** The production restore path, composed exactly like BackupService.applyRestore(). */
    private fun applyRestore(json: String): Boolean {
        val decoded = BackupPayloadCodec.decodeFull(json)
        return repo.rebuildFromSnapshot(
            Journal.import(decoded.snapshot),
            JournalRepository.BackupMetadata(
                accountMetadata = decoded.accountMetadata,
                payees = decoded.payees,
                tags = decoded.tags,
                txnTags = decoded.txnTags,
                txnPayees = decoded.txnPayees,
                settings = decoded.settings,
            ),
        )
    }

    // -- the round-trip gates ---------------------------------------------------

    @Test
    fun `full metadata round trip preserves every S-013 shape`() {
        buildBook()
        val beforeAccounts = repo.accountMetadataRows()
        val beforePayees = repo.payeeNames()
        val beforeTags = repo.tagNames()
        val beforeTxnTags = repo.tagsByTxnGuid()
        val beforeTxnPayees = repo.payeesByTxnGuid()
        val beforeTotals = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        val beforeNetWorth = repo.netWorthAtBookValue()
        // Category totals keyed by NAME (storage ids legitimately change
        // across a restore — fresh rows).
        val beforeCategoryTotals =
            repo
                .categoryTotals("expense")
                .entries
                .associate { (id, total) -> repo.accountById(id)!!.name to total }
        val json = exportJson()

        assertTrue(applyRestore(json))

        // Accounts + metadata (hierarchy, merge marker, archive, sort).
        val afterAccounts = repo.accountMetadataRows()
        assertEquals(beforeAccounts.keys, afterAccounts.keys)
        beforeAccounts.forEach { (name, m) ->
            val after = afterAccounts[name]
            assertNotNull(after, "account $name missing after restore")
            assertEquals(m.subtype, after.subtype, "subtype (merge marker) of $name")
            assertEquals(m.parentName, after.parentName, "parent of $name")
            assertEquals(m.archivedAt != null, after.archivedAt != null, "archived state of $name")
            assertEquals(m.sortOrder, after.sortOrder, "sort order of $name")
        }
        // Payee directory + per-txn links (normalised re-use kept as one row).
        assertEquals(beforePayees, repo.payeeNames())
        assertEquals(beforeTxnPayees, repo.payeesByTxnGuid())
        assertEquals(1, repo.payeeNames().count { it.equals("sharma store", ignoreCase = true) })
        // Tag vocabulary + assignments.
        assertEquals(beforeTags, repo.tagNames())
        assertEquals(beforeTxnTags, repo.tagsByTxnGuid())
        // Journal-derived money is untouched by metadata restore.
        assertEquals(beforeTotals, repo.accountTotals().map { it.name to it.balanceMinor }.toMap())
        assertEquals(beforeNetWorth, repo.netWorthAtBookValue())
        val afterCategoryTotals =
            repo
                .categoryTotals("expense")
                .entries
                .associate { (id, total) -> repo.accountById(id)!!.name to total }
        assertEquals(beforeCategoryTotals, afterCategoryTotals)
        // The merged source folds onto the same target.
        val coffee = repo.accountIdOrNull("Coffee")!!
        val diningId = repo.accountIdOrNull("Dining")!!
        assertEquals(coffee, repo.categoryFoldTarget(diningId))
        // The reversal link survived.
        assertEquals(
            txnId("e5"),
            db.txnQueries
                .selectTxnByGuid("e5-void")
                .executeAsOne()
                .reverses_txn_id,
            "reverses link",
        )
        assertEquals(
            "wrong amount",
            db.txnQueries
                .selectTxnByGuid("e5-void")
                .executeAsOne()
                .void_reason,
        )
        // Book-scoped settings travelled; device-scoped did not.
        assertEquals("en-IN", repo.setting("book.locale_tag"))
        assertEquals("Rent|Mobile", repo.setting("recurring.v1.index"))
        assertNull(repo.setting("app.theme"))
        assertEquals("INR", repo.setting("book.base_currency"))
    }

    @Test
    fun `fts search parity after restore for note payee tag category and merged names`() {
        buildBook()
        val queries =
            listOf(
                "weekly", // note
                "Sharma", // payee
                "daily", // tag
                "Dining", // merged source category
                "Coffee", // merge target
                "Groceries", // child category
                "Café", // renamed category (Unicode)
                "salary", // income note
            )
        val before = queries.associateWith { repo.searchPostings(it).map { r -> r.txnGuid }.toSet() }
        assertTrue(applyRestore(exportJson()))
        before.forEach { (query, expected) ->
            assertEquals(
                expected,
                repo.searchPostings(query).map { it.txnGuid }.toSet(),
                "search '$query' after restore",
            )
        }
        // The merged-away source's history is findable under BOTH names.
        assertTrue(
            "e2" in
                repo.searchPostings("Dining").map {
                    it.txnGuid
                },
            "merged source history searchable under source name",
        )
        assertTrue(
            "e2" in
                repo.searchPostings("Coffee").map {
                    it.txnGuid
                },
            "merged source history searchable under target name",
        )
        // FTS row count == txn count (the S-011 invariant).
        assertEquals(repo.countTxns(), db.search_indexQueries.countIndexRows().executeAsOne())
    }

    @Test
    fun `repeated restore is idempotent - no duplicate tags payees or orphan joins`() {
        buildBook()
        val json = exportJson()
        assertTrue(applyRestore(json))
        val tagsAfter1 = repo.tagNames()
        val payeesAfter1 = repo.payeeNames()
        val joinsAfter1 = repo.tagsByTxnGuid()
        val txnsAfter1 = repo.countTxns()
        assertTrue(applyRestore(json))
        assertEquals(tagsAfter1, repo.tagNames(), "second restore duplicated tags")
        assertEquals(payeesAfter1, repo.payeeNames(), "second restore duplicated payees")
        assertEquals(joinsAfter1, repo.tagsByTxnGuid(), "second restore changed tag joins")
        assertEquals(txnsAfter1, repo.countTxns(), "second restore duplicated txns")
        assertEquals(repo.countTxns(), db.search_indexQueries.countIndexRows().executeAsOne())
    }

    @Test
    fun `failed restore leaves every metadata table untouched`() {
        buildBook()
        val beforeAccounts = repo.accountMetadataRows()
        val beforeTags = repo.tagNames()
        val beforePayees = repo.payeeNames()
        val beforeJoins = repo.tagsByTxnGuid()
        val beforeTotals = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        val beforeIndex = db.search_indexQueries.countIndexRows().executeAsOne()

        // A snapshot whose posting references an account the payload never
        // declared — the restore transaction must roll back COMPLETELY,
        // including the new metadata tables.
        val badJournal =
            Journal("INR").apply {
                addAccount("Assets:Ghost", AccountType.ASSET)
                txns.add(
                    Txn(
                        guid = "ghost-1",
                        date = "2026-01-01",
                        txnType = TxnType.EXPENSE,
                        status = "posted",
                        seq = 1,
                        postings = listOf(Posting("ghost-1", "Missing:Account", Side.DEBIT, 100L, "INR", 100L)),
                    ),
                )
            }
        assertFalse(
            repo.rebuildFromSnapshot(
                badJournal,
                JournalRepository.BackupMetadata(
                    payees = listOf("Ghost Payee"),
                    tags = listOf("ghost-tag"),
                    txnTags = mapOf("ghost-1" to listOf("ghost-tag")),
                    txnPayees = mapOf("ghost-1" to "Ghost Payee"),
                ),
            ),
        )
        assertEquals(beforeAccounts, repo.accountMetadataRows())
        assertEquals(beforeTags, repo.tagNames(), "failed restore leaked a tag row")
        assertEquals(beforePayees, repo.payeeNames(), "failed restore leaked a payee row")
        assertEquals(beforeJoins, repo.tagsByTxnGuid())
        assertEquals(beforeTotals, repo.accountTotals().map { it.name to it.balanceMinor }.toMap())
        assertEquals(beforeIndex, db.search_indexQueries.countIndexRows().executeAsOne())
    }

    @Test
    fun `v1 payload without new fields restores with v1 behaviour`() {
        buildBook()
        val beforeTotals = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        val accountNames = repo.accountRows().map { it.name }.toSet()
        // A strict v1.0-shaped payload: encode with NO metadata arguments.
        val journal = Journal("INR")
        repo.accountRows().forEach {
            journal.addAccount(
                it.name,
                AccountType.valueOf(it.type.uppercase()),
                it.currencyCode,
            )
        }
        val byTxn = repo.postingsByTxn()
        repo.postedTxnRows().forEach { t ->
            val domain =
                Txn(
                    guid = t.guid,
                    date = t.dateLocal,
                    txnType = TxnType.valueOf(t.txnType.uppercase()),
                    idempotencyKey = t.idempotencyKey,
                    status = t.status,
                    seq = t.seq,
                    note = t.note,
                    voidReason = t.voidReason,
                    reverses = t.reversesGuid,
                    refunds = t.refundsGuid,
                    supersedes = t.supersedesGuid,
                    postings =
                        byTxn[t.id].orEmpty().map {
                            Posting(
                                t.guid,
                                it.accountName,
                                if (it.side == "debit") Side.DEBIT else Side.CREDIT,
                                it.amountMinor,
                                it.currencyCode,
                                it.amountBaseMinor,
                            )
                        },
                )
            journal.txns.add(domain)
            journal.byGuid[t.guid] = domain
        }
        val v1Json = BackupPayloadCodec.encode(journal.export())
        // Absent fields default away — decode still succeeds.
        val decoded = BackupPayloadCodec.decodeFull(v1Json)
        assertTrue(decoded.payees.isEmpty())
        assertTrue(decoded.tags.isEmpty())
        assertTrue(
            decoded.accountMetadata.values.all {
                it.subtype == null && it.parentName == null &&
                    it.archivedAt == null
            },
        )
        // And the restore produces the v1 book: journal intact, no metadata.
        assertTrue(applyRestore(v1Json))
        assertEquals(accountNames, repo.accountRows().map { it.name }.toSet())
        assertTrue(repo.payeeNames().isEmpty(), "v1 payload must not invent payees")
        assertTrue(repo.tagNames().isEmpty(), "v1 payload must not invent tags")
        assertEquals(beforeTotals, repo.accountTotals().map { it.name to it.balanceMinor }.toMap())
        assertEquals(repo.countTxns(), db.search_indexQueries.countIndexRows().executeAsOne())
    }

    @Test
    fun `container-level failure paths leave the populated book intact`() {
        buildBook()
        val beforeTotals = repo.accountTotals().map { it.name to it.balanceMinor }.toMap()
        val beforeTags = repo.tagNames()
        val beforePayees = repo.payeeNames()
        val beforeIndex = db.search_indexQueries.countIndexRows().executeAsOne()

        // The production container path over the metadata-rich payload.
        val file =
            RichyBackup.create(
                passphrase = "correct horse battery staple".toCharArray(),
                snapshotJson = exportJson(),
                appVersion = "0.1.0",
                schemaVersion = 1,
                baseCurrency = "INR",
                counts =
                    BackupHeader.BackupCounts(
                        accounts = repo.accountCount().toInt(),
                        txns = repo.countTxns().toInt(),
                        postings = repo.countPostings().toInt(),
                    ),
                kdf = RichyBackup.KdfSpec(mKib = 8 * 1024, t = 1, p = 1),
            )

        // 1. Wrong passphrase: no payload ever reaches the restore path.
        val wrong = RichyBackup.restore("wrong passphrase entirely".toCharArray(), file)
        assertTrue(wrong.isFailure)

        // 2. Tampered byte in the sealed payload: GCM rejects before apply.
        val tampered = file.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x41).toByte() }
        assertTrue(RichyBackup.restore("correct horse battery staple".toCharArray(), tampered).isFailure)

        // 3. Truncated file.
        assertTrue(
            RichyBackup
                .restore(
                    "correct horse battery staple".toCharArray(),
                    file.copyOfRange(0, file.size / 3),
                ).isFailure,
        )

        // 4. The book is byte-for-byte/logically unchanged by all failures.
        assertEquals(beforeTotals, repo.accountTotals().map { it.name to it.balanceMinor }.toMap())
        assertEquals(beforeTags, repo.tagNames())
        assertEquals(beforePayees, repo.payeeNames())
        assertEquals(beforeIndex, db.search_indexQueries.countIndexRows().executeAsOne())

        // 5. The happy path: verify → decrypt → apply reproduces the book
        //    INCLUDING the metadata (the production three-step restore).
        val payload = RichyBackup.restore("correct horse battery staple".toCharArray(), file).getOrThrow()
        assertTrue(applyRestore(payload.snapshotJson))
        assertEquals(beforeTags, repo.tagNames())
        assertEquals(beforePayees, repo.payeeNames())
        assertEquals(beforeTotals, repo.accountTotals().map { it.name to it.balanceMinor }.toMap())
    }
}
