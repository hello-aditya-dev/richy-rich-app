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

        /** Expense/income categories for the entry pickers. */
        fun categoryAccounts(): List<BookService.AccountView> =
            _state.value.accounts.filter {
                it.type == "expense" ||
                    it.type == "income"
            }

        /** Seeds the default category tree on first account creation (D-012). */
        fun ensureDefaultCategories() {
            if (_state.value.accounts.none { it.type == "expense" }) {
                val base = _state.value.baseCurrency
                BookService.DEFAULT_EXPENSE_CATEGORIES.forEach { name ->
                    runCatching { repo.addAccount(name, "expense", null, base) }
                }
                BookService.DEFAULT_INCOME_CATEGORIES.forEach { name ->
                    runCatching { repo.addAccount(name, "income", null, base) }
                }
                refresh()
            }
        }
    }
