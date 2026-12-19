package io.github.helloadityadev.richyrich.app.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
            metadata: BookService.EntryMetadata = BookService.EntryMetadata(),
            date: LocalDate = LocalDate.now(),
        ) {
            val clean = metadata.sanitized()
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
                        payeeName = clean.payeeName,
                        tags = clean.tags,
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

        /**
         * S-016 (3.3 edit journey): the prefill for "void & repost".
         * Pure read — nothing mutates until the user confirms the void
         * AND saves the reposted entry.
         */
        fun draftForRepost(guid: String): BookService.RepostDraft? = book.entryForRepost(guid)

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

        // -- S-013: ledger category filter (fold-aware display) -----------
        // Category/tag/payee management moved to CategoryLibraryViewModel;
        // this VM keeps only the journal-derived display filter.

        /** Applies the active category filter to ledger rows for display. */
        fun filteredLedger(categoryName: String?): List<LedgerRow> {
            val rows = _state.value.ledger
            if (categoryName == null) return rows
            return rows.filter { it.accountName == categoryName }
        }

        // -- S-015 P0-C: filtered-ledger CSV export -------------------------

        /** The filtered-export flow's UI state (mirrors Settings' DataState). */
        data class CsvExportState(
            val busy: Boolean = false,
            /** Exact data-record count + byte size of the finished export. */
            val rows: Int = 0,
            val bytes: Int = 0,
            val done: Boolean = false,
            val error: String? = null,
        )

        private val _csvExport = MutableStateFlow(CsvExportState())
        val csvExport: StateFlow<CsvExportState> = _csvExport.asStateFlow()

        /**
         * Builds the schema-v3 CSV for EXACTLY the supplied visible rows and
         * hands it to [writeBytes] — the caller owns the actual storage
         * (the composable supplies the SAF content-resolver write with its
         * Context; the VM stays Context-free and testable on the JVM).
         * The row set is the caller's current filtered view — this does NOT
         * re-query or re-filter, so the export equals the view by
         * construction. The summary reports the exporter's LOGICAL record
         * count (S-015 P0-B), never a physical-newline count.
         *
         * @return false when [writeBytes] reports failure (nothing reported
         *         as exported on a failed write).
         */
        fun exportVisibleCsv(
            visibleRows: List<LedgerRow>,
            writeBytes: (ByteArray) -> Boolean,
        ) {
            viewModelScope.launch {
                _csvExport.value = CsvExportState(busy = true)
                // Freeze the row set against UI mutation during the export.
                val snapshot = visibleRows.toList()
                val outcome =
                    withContext(Dispatchers.Default) {
                        runCatching {
                            val export = CsvExport.exportRows(repo, snapshot)
                            val bytes = export.csv.toByteArray(Charsets.UTF_8)
                            if (writeBytes(bytes)) export.dataRowCount to bytes.size else null
                        }.getOrNull()
                    }
                _csvExport.value =
                    if (outcome == null) {
                        CsvExportState(error = "CSV export failed — nothing was written.")
                    } else {
                        CsvExportState(rows = outcome.first, bytes = outcome.second, done = true)
                    }
            }
        }

        /** Dismisses the completion/error chip. */
        fun dismissCsvSummary() {
            _csvExport.value = CsvExportState()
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
