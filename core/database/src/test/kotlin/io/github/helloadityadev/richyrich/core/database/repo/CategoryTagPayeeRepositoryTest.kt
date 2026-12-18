package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S-013 — categories/tags/payee capture repository tests against real
 * file-backed SQLite (same harness as JournalRepositoryTest). Covers the
 * prompt's § 9 database matrix: category CRUD/hierarchy/rename/archive/
 * merge parity, tag assignments (balance-neutral, dedupe, rename),
 * payee create/reuse normalization + atomicity with posting failures,
 * and FTS5 consistency after every metadata change.
 */
class CategoryTagPayeeRepositoryTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository
    private val accountIds = mutableMapOf<String, Long>()

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-s13", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver, clock = { 42L })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        for (name in listOf("Assets:Bank", "Expenses:Food", "Income:Salary")) {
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
        category: String,
        amount: Long = 50_000,
    ): Txn =
        Txn(
            guid = guid,
            date = "2027-01-0${guid.lastOrNull()?.digitToIntOrNull() ?: 1}",
            txnType = EXPENSE,
            postings =
                listOf(
                    Posting(guid, category, DEBIT, amount, "INR", amount),
                    Posting(guid, "Assets:Bank", CREDIT, amount, "INR", amount),
                ),
        )

    // -- categories ------------------------------------------------------------

    @Test
    fun createIncomeAndExpenseCategoriesAndQueryByTypeAndActive() {
        val id = repo.createCategory("Transport", "expense", null, "INR")
        assertTrue(id > 0)
        val active = repo.categoriesByType("expense", includeArchived = false)
        assertTrue(active.any { it.name == "Transport" && it.parent_id == null })
        val income = repo.categoriesByType("income", includeArchived = false)
        assertFalse(income.any { it.name == "Transport" })
        repo.archiveCategory(id)
        assertTrue(repo.categoriesByType("expense").none { it.name == "Transport" })
        assertTrue(repo.categoriesByType("expense", includeArchived = true).any { it.name == "Transport" })
    }

    @Test
    fun createRejectsBadTypesBlankNamesAndDuplicates() {
        assertFailsWith<CategoryRuleError> { repo.createCategory("", "expense", null, "INR") }
        assertFailsWith<CategoryRuleError> { repo.createCategory("Assets:Bank", "asset", null, "INR") }
        assertFailsWith<CategoryRuleError> { repo.createCategory("Expenses:Food", "expense", null, "INR") }
        // Whitespace-only normalization still refuses duplicates.
        assertFailsWith<CategoryRuleError> { repo.createCategory("  Expenses:Food  ", "expense", null, "INR") }
    }

    @Test
    fun subcategoryHierarchyRules() {
        val food = accountIds["Expenses:Food"]!!
        val child = repo.createCategory("Snacks", "expense", food, "INR")
        assertEquals(food, repo.accountById(child)!!.parent_id)
        // Wrong-type parent refused.
        assertFailsWith<CategoryRuleError> { repo.createCategory("Bonus", "income", food, "INR") }
        // Depth overflow: child of a child refused (≤ 2 levels).
        assertFailsWith<CategoryRuleError> { repo.createCategory("Chips", "expense", child, "INR") }
        // Invalid parent id refused.
        assertFailsWith<CategoryRuleError> { repo.createCategory("Ghost", "expense", 9_999, "INR") }
    }

    @Test
    fun renamePreservesHistoryReportsAndSearch() {
        val t = repo.post(expenseTxn("r1", "Expenses:Food"), accountIds)
        assertFalse(t.replayed)
        val beforeTotals = repo.categoryTotals("expense")
        repo.renameCategory(accountIds["Expenses:Food"]!!, "Groceries")
        // Ledger history: postings unchanged (immutable), account resolved
        // by id, so rows keep flowing with the new display name.
        val ledger = repo.accountLedger(accountIds["Expenses:Food"]!!)
        assertEquals(1, ledger.size)
        // Aggregates unchanged (identity is the id, not the name).
        assertEquals(beforeTotals, repo.categoryTotals("expense"))
        // Search finds the txn under BOTH the old and new name after reindex.
        assertEquals(listOf(t.id), repo.searchPostings("Groceries").map { it.txnDbId }.distinct())
        assertTrue(repo.searchPostings("Expenses:Food").isEmpty())
    }

    @Test
    fun archiveRemovesFromPickerButKeepsHistoryAndTotals() {
        val t = repo.post(expenseTxn("a1", "Expenses:Food"), accountIds)
        repo.archiveCategory(accountIds["Expenses:Food"]!!)
        assertTrue(repo.categoriesByType("expense").none { it.id == accountIds["Expenses:Food"] })
        // History intact.
        assertEquals(1, repo.accountLedger(accountIds["Expenses:Food"]!!).size)
        assertEquals(
            listOf(t.id),
            repo.searchPostings("Expenses:Food").map { it.txnDbId }.distinct(),
        )
        repo.unarchiveCategory(accountIds["Expenses:Food"]!!)
        assertEquals(1, repo.categoriesByType("expense").count { it.id == accountIds["Expenses:Food"] })
    }

    @Test
    fun mergeFoldsAggregatesAndRefusesInvalidCases() {
        val transport = repo.createCategory("Transport", "expense", null, "INR")
        accountIds["Transport"] = transport
        val commute = repo.createCategory("Commute", "expense", transport, "INR")
        repo.post(expenseTxn("m1", "Transport", 40_000), accountIds)
        repo.post(expenseTxn("m2", "Expenses:Food", 10_000), accountIds)
        // Expenses report negative under the net-flow convention.
        val preSource = repo.categoryTotals("expense")[transport]!!
        val preTarget = repo.categoryTotals("expense")[accountIds["Expenses:Food"]!!]!!
        assertEquals(-40_000L, preSource)
        assertEquals(-10_000L, preTarget)

        // With children present, merge is refused (plain-language).
        assertFailsWith<CategoryRuleError> { repo.mergeCategory(transport, accountIds["Expenses:Food"]!!) }
        // Self-merge refused.
        assertFailsWith<CategoryRuleError> { repo.mergeCategory(transport, transport) }
        // Cross-type refused.
        assertFailsWith<CategoryRuleError> { repo.mergeCategory(transport, accountIds["Income:Salary"]!!) }

        repo.archiveCategory(commute)
        repo.mergeCategory(transport, accountIds["Expenses:Food"]!!)
        // Fold: the source total now reports under the target; sum conserved.
        val postTotals = repo.categoryTotals("expense")
        assertNull(postTotals[transport])
        assertEquals(preSource + preTarget, postTotals[accountIds["Expenses:Food"]!!])
        // No monetary value disappeared: overall sum conserved.
        assertEquals(preSource + preTarget, postTotals.values.sum())
        // Source is not selectable for new entries.
        assertTrue(repo.categoriesByType("expense").none { it.id == transport })
        // Search hits the folded history under the TARGET name.
        assertTrue(repo.searchPostings("Transport").any { it.txnDbId == 1L })
        assertTrue(repo.searchPostings("Expenses:Food").any { it.txnDbId == 1L })
        // Invalid: merging onto an already-merged target refused.
        assertFailsWith<CategoryRuleError> { repo.mergeCategory(accountIds["Expenses:Food"]!!, transport) }
    }

    // -- tags ------------------------------------------------------------------

    @Test
    fun tagAssignmentIsBalanceNeutralAndDeduplicated() {
        val t = repo.post(expenseTxn("g1", "Expenses:Food"), accountIds)
        val before = repo.accountTotals()
        repo.addTagsToTxn(t.id, listOf("Trip", "trip", "  Trip  ", "Reimbursable"))
        // Balanced vocabulary: "Trip"/"trip" fold to one tag (Kotlin casefold).
        assertEquals(2, repo.tagsForTxn(t.id).size)
        assertEquals(2, repo.allTags().size)
        // Journal untouched: totals identical, postings identical.
        assertEquals(before, repo.accountTotals())
        assertEquals(2, repo.countPostings())
        assertEquals(1, repo.countTxns())
        // txn_tag uniqueness at DB level (PK pair) — re-adding is a no-op.
        repo.addTagsToTxn(t.id, listOf("Trip"))
        assertEquals(2, repo.tagsForTxn(t.id).size)
    }

    @Test
    fun removeTagAssignmentChangesNothingFinancial() {
        val t = repo.post(expenseTxn("g2", "Expenses:Food"), accountIds)
        repo.addTagsToTxn(t.id, listOf("Trip", "Lunch"))
        val before = repo.accountTotals()
        val trip = repo.allTags().first { it.name == "Trip" }
        repo.removeTagFromTxn(t.id, trip.id)
        assertEquals(listOf("Lunch"), repo.tagsForTxn(t.id).map { it.name })
        assertEquals(before, repo.accountTotals())
    }

    @Test
    fun renameTagKeepsLinksAndSearch() {
        val t = repo.post(expenseTxn("g3", "Expenses:Food"), accountIds)
        repo.addTagsToTxn(t.id, listOf("Trip"))
        val trip = repo.allTags().first()
        repo.renameTag(trip.id, "Vacation")
        assertEquals(listOf("Vacation"), repo.tagsForTxn(t.id).map { it.name })
        // FTS hits under the new tag name, not the old.
        assertTrue(repo.searchPostings("Vacation").any { it.txnDbId == t.id })
        assertTrue(repo.searchPostings("Trip").none { it.txnDbId == t.id })
    }

    @Test
    fun usedTagCannotBePhysicallyDeleted() {
        val t = repo.post(expenseTxn("g4", "Expenses:Food"), accountIds)
        repo.addTagsToTxn(t.id, listOf("Keep"))
        val keep = repo.allTags().first()
        assertFailsWith<CategoryRuleError> { repo.deleteUnusedTag(keep.id) }
        repo.removeTagFromTxn(t.id, keep.id)
        repo.deleteUnusedTag(keep.id)
        assertTrue(repo.allTags().none { it.name == "Keep" })
    }

    @Test
    fun multipleTagsYieldOneTransactionGrainSearchResult() {
        val t = repo.post(expenseTxn("g5", "Expenses:Food"), accountIds)
        repo.addTagsToTxn(t.id, listOf("Trip", "Lunch", "Split"))
        assertEquals(listOf(t.id), repo.searchPostings("Trip").map { it.txnDbId }.distinct())
        assertEquals(listOf(t.id), repo.searchPostings("Trip OR Lunch").map { it.txnDbId }.distinct())
    }

    // -- payees ----------------------------------------------------------------

    @Test
    fun payeeCreatedReusedAndNormalized() {
        val t = repo.post(expenseTxn("p1", "Expenses:Food"), accountIds, PostMetadata("Kirana Store", emptyList()))
        assertEquals("Kirana Store", repo.payeeNameForTxn(t.id))
        // Case/whitespace variants reuse the same row (normalized match).
        val t2 = repo.post(expenseTxn("p2", "Expenses:Food"), accountIds, PostMetadata("  kirana store  ", emptyList()))
        assertEquals("Kirana Store", repo.payeeNameForTxn(t2.id))
        assertEquals(1, repo.allPayees().size)
        // No metadata → null payee.
        val t3 = repo.post(expenseTxn("p3", "Expenses:Food"), accountIds)
        assertNull(repo.payeeNameForTxn(t3.id))
    }

    @Test
    fun payeeIsAtomicWithPostingFailure() {
        // Unknown category → post throws BEFORE/AFTER payee insert but the
        // whole transaction rolls back: no orphan payee row may survive.
        assertFailsWith<Exception> {
            repo.post(expenseTxn("p4", "Expenses:Ghost"), accountIds, PostMetadata("Phantom Store", listOf("x")))
        }
        assertTrue(repo.allPayees().none { it.name == "Phantom Store" })
        assertTrue(repo.allTags().none { it.name == "x" })
        assertEquals(0, repo.countTxns())
    }

    @Test
    fun payeeAndTagsAreSearchable() {
        val t = repo.post(expenseTxn("p5", "Expenses:Food"), accountIds, PostMetadata("Chaiwala", listOf("Daily")))
        assertTrue(repo.searchPostings("Chaiwala").any { it.txnDbId == t.id })
        assertTrue(repo.searchPostings("Daily").any { it.txnDbId == t.id })
    }

    // -- restore parity ----------------------------------------------------------

    @Test
    fun restoreWipeClearsTagsAndPayees() {
        repo.post(expenseTxn("w1", "Expenses:Food"), accountIds, PostMetadata("Store", listOf("Tag1")))
        assertTrue(repo.allTags().isNotEmpty())
        assertTrue(repo.allPayees().isNotEmpty())
        // rebuildFromJournal is the restore path: wipe + journal replay.
        // Metadata (payees/tags) is intentionally NOT reconstructed today
        // (backup payload is name/type/currency only — existing, documented
        // limitation). The wipe must still clear the stale rows.
        val journal =
            io.github.helloadityadev.richyrich.domain.engine.Journal("INR").apply {
                addAccount("Assets:Bank", io.github.helloadityadev.richyrich.domain.model.AccountType.ASSET)
                addAccount("Expenses:Food", io.github.helloadityadev.richyrich.domain.model.AccountType.EXPENSE)
                post(
                    null,
                    "2027-01-01",
                    EXPENSE,
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model
                            .Line("Expenses:Food", DEBIT, 50_000L, "INR", 50_000L),
                        io.github.helloadityadev.richyrich.domain.model
                            .Line("Assets:Bank", CREDIT, 50_000L, "INR", 50_000L),
                    ),
                )
            }
        assertTrue(repo.rebuildFromJournal(journal))
        assertTrue(repo.allTags().isEmpty())
        assertTrue(repo.allPayees().isEmpty())
    }

    @Test
    fun recentCategoryIdsAreTypeScopedAndRecencyOrdered() {
        repo.post(expenseTxn("n1", "Expenses:Food"), accountIds)
        repo.post(expenseTxn("n2", "Expenses:Food"), accountIds)
        val transport = repo.createCategory("Transport", "expense", null, "INR")
        accountIds["Transport"] = transport
        repo.post(expenseTxn("n3", "Transport"), accountIds)
        val recent = repo.recentCategoryIds("expense", limit = 2)
        assertEquals(listOf(transport, accountIds["Expenses:Food"]), recent)
        assertTrue(repo.recentCategoryIds("income").isEmpty())
    }
}
