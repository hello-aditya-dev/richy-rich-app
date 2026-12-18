package io.github.helloadityadev.richyrich.app.book

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import javax.inject.Inject

/**
 * The book's ViewModel (S-008 Sprint C): exposes real journal-derived
 * state to every P0 surface. Synchronous snapshot refresh — the book is
 * local and small; recomposition after each action keeps totals honest
 * without reactive plumbing debt. (A Flow-based repository refresh
 * arrives with the ledger track when needed for 10k-row scales.)
 */
@HiltViewModel
class BookViewModel
    @Inject
    constructor(
        private val repo: JournalRepository,
    ) : ViewModel() {
        private val book: BookService = BookService(repo)

        data class BookState(
            val accounts: List<BookService.AccountView> = emptyList(),
            val ledger: List<LedgerRow> = emptyList(),
            val dashboard: BookService.DashboardTotals? = null,
            val baseCurrency: String = "INR",
            val lastAction: String? = null,
            val lastError: String? = null,
        )

        private val _state = MutableStateFlow(BookState())
        val state: StateFlow<BookState> = _state.asStateFlow()

        init {
            refresh()
        }

        fun refresh() {
            val base = repo.setting("book.base_currency") ?: "INR"
            _state.value =
                BookState(
                    accounts = book.accounts(),
                    ledger = book.ledger(),
                    dashboard = if (book.countTxns() >= 0) book.dashboard(base) else null,
                    baseCurrency = base,
                )
        }

        fun addAccount(
            name: String,
            type: AccountType,
            openingBalanceMinor: Long,
        ) {
            val base = _state.value.baseCurrency
            book
                .addAccountWithOpeningBalance(name, type, base, openingBalanceMinor)
                .fold(
                    onSuccess = {
                        _state.value = _state.value.copy(lastAction = "Account created")
                        refresh()
                    },
                    onFailure = { e -> _state.value = _state.value.copy(lastError = e.message) },
                )
        }

        fun postEntry(
            type: TxnType,
            amountMinor: Long,
            primary: String,
            secondary: String,
            note: String?,
            date: LocalDate = LocalDate.now(),
            payeeName: String? = null,
            tags: List<String> = emptyList(),
        ) {
            book
                .postEntry(
                    BookService.EntryDraft(
                        type = type,
                        amountMinor = amountMinor,
                        currency = _state.value.baseCurrency,
                        primaryAccount = primary,
                        secondaryAccount = secondary,
                        date = date,
                        note = note,
                        payeeName = payeeName?.trim()?.takeIf { it.isNotEmpty() },
                        tags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                    ),
                ).fold(
                    onSuccess = {
                        _state.value = _state.value.copy(lastAction = "Saved")
                        refresh()
                    },
                    onFailure = { e ->
                        _state.value = _state.value.copy(lastError = e.message ?: "Could not save the entry")
                    },
                )
        }

        /** Posts a split transaction (S-009 Slice 1); domain enforces the exact sum. */
        fun postSplit(
            type: TxnType,
            totalMinor: Long,
            primaryAccount: String,
            lines: List<SplitEntry.Line>,
            note: String?,
            date: LocalDate,
        ) {
            book
                .postSplit(
                    SplitEntry.Draft(
                        type = type,
                        totalMinor = totalMinor,
                        currency = _state.value.baseCurrency,
                        primaryAccount = primaryAccount,
                        lines = lines,
                        date = date,
                        note = note,
                    ),
                ).fold(
                    onSuccess = {
                        _state.value = _state.value.copy(lastAction = "Split saved")
                        refresh()
                    },
                    onFailure = { e ->
                        _state.value =
                            _state.value.copy(lastError = e.message ?: "Could not save the split")
                    },
                )
        }

        fun voidEntry(
            guid: String,
            reason: String,
        ) {
            book.voidEntry(guid, reason).fold(
                onSuccess = {
                    _state.value = _state.value.copy(lastAction = "Entry voided")
                    refresh()
                },
                onFailure = { e -> _state.value = _state.value.copy(lastError = e.message) },
            )
        }

        /** Full detail projection for one transaction (S-009 Slice 2). */
        fun txnDetail(guid: String): TxnDetail? = TxnDetailBuilder.forGuid(repo, guid)

        /** Global search (S-009 Slice 6). */
        fun search(query: String): List<LedgerRow> = book.search(query)

        /** Per-account history (S-009 Slice 5). */
        fun accountHistory(accountId: Long): List<LedgerRow> = book.accountHistory(accountId)

        // -- Recurring rules (S-009 Slice 4) ------------------------------------

        private val recurringBook: RecurringRuleBook =
            RecurringRuleBook(repo::setting, repo::setSetting, repo::removeSetting)

        /** Stored rules (paused included — the UI shows their state). */
        fun recurringRules(): List<RecurringRuleBook.StoredRule> = recurringBook.rules()

        /** Occurrences due today or earlier for ACTIVE rules, in order. */
        fun dueOccurrences(today: LocalDate = LocalDate.now()): List<Pair<RecurringRuleBook.StoredRule, LocalDate>> {
            val postedKeys =
                state.value.ledger
                    .map { it.txnGuid }
                    .toSet()
            return recurringBook
                .rules()
                .filter { !it.paused }
                .flatMap { r ->
                    val rule = RecurringSchedule.Rule(r.frequency, r.interval, r.anchor, r.endDate)
                    RecurringSchedule
                        .occurrencesFrom(rule, LocalDate.of(1900, 1, 1))
                        .takeWhile { it <= today }
                        .map { r to it }
                }
        }

        fun upsertRecurring(rule: RecurringRuleBook.StoredRule) {
            recurringBook.upsert(rule)
            refresh()
        }

        fun pauseRecurring(
            name: String,
            paused: Boolean,
        ) {
            recurringBook.setPaused(name, paused)
            refresh()
        }

        /** Confirm-before-post: materialises the occurrence and posts it. */
        fun confirmOccurrence(
            rule: RecurringRuleBook.StoredRule,
            occurrence: LocalDate,
        ) {
            val template =
                RecurringRules.Template(
                    rule.frequency,
                    rule.interval,
                    rule.anchor,
                    rule.endDate,
                    rule.txnType,
                    rule.amountMinor,
                    rule.currency,
                    rule.primaryAccount,
                    rule.secondaryAccount,
                    rule.note,
                )
            val draft = RecurringRules.proposedEntry(template, occurrence)
            // The deterministic key makes re-confirmations replay, not duplicate.
            book.postEntryWithKey(draft, RecurringRules.idemKey(template, occurrence)).fold(
                onSuccess = {
                    _state.value = _state.value.copy(lastAction = "Occurrence posted")
                    refresh()
                },
                onFailure = { e -> _state.value = _state.value.copy(lastError = e.message ?: "Could not post") },
            )
        }

        fun clearMessages() {
            _state.value = _state.value.copy(lastAction = null, lastError = null)
        }

        /** The money-place accounts (assets + liabilities) for pickers. */
        fun moneyAccounts(): List<BookService.AccountView> =
            _state.value.accounts.filter {
                it.type == "asset" ||
                    it.type == "liability"
            }

        /** Expense/income categories for the entry pickers (active only,
         *  type-scoped, merge-folded sources excluded — S-013). */
        fun categoryAccounts(type: TxnType? = null): List<BookService.AccountView> =
            _state.value.accounts.filter {
                (it.type == "expense" || it.type == "income") &&
                    (type == null || it.type == type.name.lowercase()) &&
                    repo.categoryFoldTarget(it.id) == null
            }

        /** Active categories of one flow type for pickers/management. */
        fun activeCategories(type: String): List<BookService.AccountView> =
            _state.value.accounts.filter {
                it.type == type &&
                    repo.categoryFoldTarget(it.id) == null
            }

        /** All income/expense categories incl. archived (management list). */
        fun allCategoriesManaged(): List<BookService.AccountView> =
            _state.value.accounts.filter { it.type == "expense" || it.type == "income" }

        /** Children of a category (subcategories, ≤ 2 levels total). */
        fun categoryChildren(parentId: Long): List<BookService.AccountView> =
            _state.value.accounts.filter { it.parentId == parentId }

        /** Recent-first category ids for the entry picker (per flow type). */
        fun recentCategoryNames(type: String): List<String> =
            repo.recentCategoryIds(type).mapNotNull { id -> repo.accountById(id)?.name }

        /** Category totals (fold-aware) for management/reporting surfaces. */
        fun categoryTotals(type: String): Map<Long, Long> = repo.categoryTotals(type)

        // -- S-013: category management actions (repository-validated) -----

        fun createCategory(
            name: String,
            type: String,
            parentId: Long?,
        ) {
            try {
                repo.createCategory(name, type, parentId, _state.value.baseCurrency)
                _state.value = _state.value.copy(lastAction = "Category created")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not create the category")
            }
        }

        fun renameCategory(
            id: Long,
            newName: String,
        ) {
            try {
                repo.renameCategory(id, newName)
                _state.value = _state.value.copy(lastAction = "Category renamed")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not rename the category")
            }
        }

        fun archiveCategory(id: Long) {
            try {
                repo.archiveCategory(id)
                _state.value = _state.value.copy(lastAction = "Category archived")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not archive the category")
            }
        }

        fun unarchiveCategory(id: Long) {
            try {
                repo.unarchiveCategory(id)
                _state.value = _state.value.copy(lastAction = "Category restored")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not restore the category")
            }
        }

        fun setCategoryOrder(
            id: Long,
            sortOrder: Long,
        ) {
            try {
                repo.setCategorySortOrder(id, sortOrder)
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not reorder")
            }
        }

        fun mergeCategory(
            sourceId: Long,
            targetId: Long,
        ) {
            try {
                repo.mergeCategory(sourceId, targetId)
                _state.value = _state.value.copy(lastAction = "Categories merged")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not merge the categories")
            }
        }

        // -- S-013: tag management ----------------------------------------

        fun allTags(): List<String> = repo.allTags().map { it.name }

        fun tagsForTxn(txnId: Long): List<String> = repo.tagsForTxn(txnId).map { it.name }

        fun addTagsToTxn(
            txnId: Long,
            names: List<String>,
        ) {
            try {
                repo.addTagsToTxn(txnId, names)
                _state.value = _state.value.copy(lastAction = "Tags updated")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not update tags")
            }
        }

        fun removeTagFromTxn(
            txnId: Long,
            tagName: String,
        ) {
            try {
                val tag = repo.allTags().firstOrNull { it.name == tagName } ?: return
                repo.removeTagFromTxn(txnId, tag.id)
                _state.value = _state.value.copy(lastAction = "Tag removed")
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(lastError = e.message ?: "Could not remove the tag")
            }
        }

        fun payeeForTxn(txnId: Long): String? = repo.payeeNameForTxn(txnId)

        fun allPayees(): List<String> = repo.allPayees().map { it.name }

        // -- S-013: ledger category filter (fold-aware display) -----------

        /** Applies the active category filter to ledger rows for display. */
        fun filteredLedger(categoryName: String?): List<LedgerRow> {
            val rows = _state.value.ledger
            if (categoryName == null) return rows
            return rows.filter { it.accountName == categoryName }
        }

        /**
         * Seeds the default category tree (D-012) — S-013: idempotent PER
         * NAME, so a user's renamed/archived/deleted choices are never
         * re-created on restart or upgrade (the old gate re-seeded all
         * defaults whenever no expense account existed).
         */
        fun ensureDefaultCategories() {
            var changed = false
            val base = _state.value.baseCurrency
            BookService.DEFAULT_EXPENSE_CATEGORIES.forEach { name ->
                if (repo.accountIdOrNull(name) == null) {
                    runCatching { repo.addAccount(name, "expense", null, base) }
                    changed = true
                }
            }
            BookService.DEFAULT_INCOME_CATEGORIES.forEach { name ->
                if (repo.accountIdOrNull(name) == null) {
                    runCatching { repo.addAccount(name, "income", null, base) }
                    changed = true
                }
            }
            if (changed) refresh()
        }
    }
