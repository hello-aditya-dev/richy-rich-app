package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * The book's use-case layer for the P0 journeys (S-008 Sprint C): a thin,
 * fully testable service over [JournalRepository] that the ViewModels
 * call. Pure JVM semantics — the same class runs in unit tests on real
 * SQLite and on the device over the SQLCipher driver.
 *
 * Naming follows the product's plain language: "book", "account",
 * "entry". Posting rules (ACCOUNTING_ENGINE.md):
 * - income: debit the destination account, credit an income category;
 * - expense: debit an expense category, credit the source account;
 * - transfer: debit the destination, credit the source (neither income
 *   nor expense inflated);
 * - opening balance: debit the asset account, credit Equity:Opening
 *   (kept in the journal, so history starts correct);
 * - every entry posts in ONE atomic repository transaction with an
 *   idempotency key (double-tap safe, E14).
 */
class BookService(
    private val repo: JournalRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    // ---------------------------------------------------------------- model

    data class AccountView(
        val id: Long,
        val name: String,
        val type: String,
        val currencyCode: String,
        val balanceMinor: Long,
        val archived: Boolean = false,
        /** S-013: parent category id for subcategory display (null = root). */
        val parentId: Long? = null,
    )

    data class DashboardTotals(
        val assetsMinor: Long,
        val liabilitiesMinor: Long,
        val netWorthMinor: Long,
        val incomeThisMonthMinor: Long,
        val expensesThisMonthMinor: Long,
    )

    /** S-013: optional payee + tag lenses for one entry (ADR-0004). */
    data class EntryMetadata(
        val payeeName: String? = null,
        val tags: List<String> = emptyList(),
    ) {
        /** Normalized view: trimmed payee, distinct non-blank tags. */
        fun sanitized() =
            EntryMetadata(
                payeeName = payeeName?.trim()?.takeIf { it.isNotEmpty() },
                tags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            )
    }

    /**
     * S-016 (3.3 edit journey): the prefill for "void & repost" — the
     * source entry's shape translated into EntrySheet's field model.
     * Derivation is journal-truth: mode/amount/accounts come from the
     * postings themselves (debit/credit sides + account types), note and
     * metadata from the txn row. Amount is the TOTAL of the debit side in
     * minor units (single-leg entries: that posting's amount; balanced
     * multi-leg splits are handled by SplitEntrySheet and are out of
     * scope for the simple sheet's prefill — those still repost via
     * manual split entry).
     */
    data class RepostDraft(
        val txnType: io.github.helloadityadev.richyrich.domain.model.TxnType,
        val amountMinor: Long,
        val primaryAccount: String?,
        val secondaryAccount: String?,
        val note: String?,
        val payeeName: String?,
        val tags: List<String>,
    )

    /**
     * S-016: builds the [RepostDraft] for an existing entry (the repost
     * half of void+repost). Returns null when the guid is unknown or the
     * entry is a multi-debit split (not expressible in the simple entry
     * sheet — the UI then offers plain void, and the user re-enters via
     * the split sheet). Never mutates anything.
     */
    fun entryForRepost(guid: String): RepostDraft? {
        val txn = repo.postedTxnRows().firstOrNull { it.guid == guid } ?: return null
        val postings = repo.postingsByTxn()[txn.id].orEmpty()
        if (postings.isEmpty()) return null
        val debits = postings.filter { it.side == "debit" }
        val credits = postings.filter { it.side == "credit" }
        if (debits.isEmpty() || credits.isEmpty()) return null
        // The simple sheet handles single-debit shapes only (splits use
        // their own sheet; a split's repost prefill is out of scope).
        if (debits.size > 1) return null
        val amountMinor = debits.sumOf { it.amountMinor }
        val typesByName = repo.accountTypesById()

        fun typeOf(name: String): String? = typesByName[repo.accountIdOrNull(name)]
        val debitName = debits.first().accountName
        val creditName = credits.first().accountName
        val debitType = typeOf(debitName)
        val creditType = typeOf(creditName)
        // Map onto the sheet's primary/secondary convention (the
        // EntryDraft contract: primary = money place ("Account" /
        // transfer "From account" — the CREDITED side of a transfer),
        // secondary = category, or the transfer "To account" — the
        // DEBITED side; validateCategoryUse enforces the category side
        // for income/expense):
        //   EXPENSE: debit category, credit money place.
        //   INCOME:  debit money place, credit income category.
        //   TRANSFER: debit "To" (secondary), credit "From" (primary).
        val (primary, secondary) =
            when {
                debitType == "expense" && creditType != "expense" -> creditName to debitName
                creditType == "expense" && debitType != "expense" -> debitName to creditName
                creditType == "income" && debitType != "income" -> debitName to creditName
                debitType == "income" && creditType != "income" -> creditName to debitName
                else -> creditName to debitName // transfer (both money places)
            }
        val txnId = repo.postedTxnRows().firstOrNull { it.guid == guid }?.id ?: return null
        val payee = repo.payeeNameForTxn(txnId)
        val tags = repo.tagsForTxn(txnId).map { it.name }.sorted()
        val mode =
            when (txn.txnType) {
                "income" -> TxnType.INCOME
                "transfer" -> TxnType.TRANSFER
                "adjustment" -> TxnType.ADJUSTMENT
                else -> TxnType.EXPENSE
            }
        return RepostDraft(
            txnType = mode,
            amountMinor = amountMinor,
            primaryAccount = primary,
            secondaryAccount = secondary,
            note = txn.note,
            payeeName = payee,
            tags = tags,
        )
    }

    data class EntryDraft(
        val type: TxnType,
        val amountMinor: Long,
        val currency: String,
        /** income: destination account; expense: source account; transfer: source. */
        val primaryAccount: String,
        /** income: income category; expense: expense category; transfer: destination. */
        val secondaryAccount: String,
        val date: LocalDate = LocalDate.now(),
        val note: String? = null,
        /** S-013 minimum payee capture (local plain data; directory is P1). */
        val payeeName: String? = null,
        /** S-013 tag lenses — never affect balances (ADR-0004). */
        val tags: List<String> = emptyList(),
    )

    sealed interface PostError {
        class UnknownAccount(
            val name: String,
        ) : PostError

        class Invalid(
            val reason: String,
        ) : PostError

        /** S-013: archived/merged/wrong-type category used on a new entry. */
        class BadCategory(
            val reason: String,
        ) : IllegalStateException(reason),
            PostError
    }

    // ------------------------------------------------------------ accounts

    /** Lists accounts with live journal-derived balances (INV-6). */
    fun accounts(): List<AccountView> {
        val parents = repo.accountParentIds()
        return repo.accountTotals().map { t ->
            AccountView(
                id = t.accountId,
                name = t.name,
                type = t.type,
                currencyCode = t.currencyCode,
                balanceMinor = t.balanceMinor,
                parentId = parents[t.accountId],
            )
        }
    }

    /**
     * Creates an account with an opening balance posted to the journal
     * (Equity:Opening credited — history starts correct, the balance is
     * real from row one).
     */
    fun addAccountWithOpeningBalance(
        name: String,
        type: AccountType,
        currency: String,
        openingBalanceMinor: Long,
    ): Result<Long> {
        if (type != AccountType.ASSET && type != AccountType.LIABILITY) {
            return Result.failure(IllegalArgumentException("money places are asset or liability accounts"))
        }
        return try {
            val id = repo.addAccount(name, type.name.lowercase(), null, currency)
            if (openingBalanceMinor != 0L) {
                val equityName = "Equity:Opening Balances"
                ensureSystemAccount(equityName, "equity", currency)
                postOpeningBalance(name, type, equityName, currency, openingBalanceMinor)
            }
            Result.success(id)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun ensureSystemAccount(
        name: String,
        type: String,
        currency: String,
    ) {
        if (repo.accountIdOrNull(name) == null) {
            repo.addAccount(name, type, null, currency)
        }
    }

    private fun postOpeningBalance(
        account: String,
        type: AccountType,
        equity: String,
        currency: String,
        amountMinor: Long,
    ) {
        val date = LocalDate.ofEpochDay(0).format(dateFormatter)
        val idem = "opening:$account:${clock()}"
        // Asset: debit the asset (money you hold), credit equity.
        // Liability: credit the liability (money you owe), debit equity.
        val lines =
            if (type == AccountType.ASSET) {
                listOf(
                    Posting("", account, Side.DEBIT, amountMinor, currency, amountMinor),
                    Posting("", equity, Side.CREDIT, amountMinor, currency, amountMinor),
                )
            } else {
                listOf(
                    Posting("", equity, Side.DEBIT, amountMinor, currency, amountMinor),
                    Posting("", account, Side.CREDIT, amountMinor, currency, amountMinor),
                )
            }
        repo.post(
            txn =
                Txn(
                    guid = newGuid(),
                    date = date,
                    txnType = TxnType.ADJUSTMENT,
                    idempotencyKey = idem,
                    postings = lines,
                ),
            accountIds = repo.accountIdsByName(),
        )
    }

    // ------------------------------------------------------------- entries

    /**
     * Posts an income/expense/transfer entry with exact base conversion
     * (base == native here: multi-currency posting arrives with the FX
     * UX track; the invariant holds because both lines carry the same
     * amount in the same currency).
     */
    fun postEntry(draft: EntryDraft): Result<Txn> {
        val accounts = repo.accountIdsByName()
        if (accounts[draft.primaryAccount] == null) {
            return Result.failure(
                PostError.UnknownAccount(draft.primaryAccount).let { e ->
                    IllegalStateException(e.toString())
                },
            )
        }
        if (accounts[draft.secondaryAccount] == null) {
            return Result.failure(
                PostError.UnknownAccount(draft.secondaryAccount).let { e ->
                    IllegalStateException(e.toString())
                },
            )
        }
        try {
            validateCategoryUse(draft, accounts)
        } catch (e: PostError.BadCategory) {
            return Result.failure(e)
        }
        val lines =
            when (draft.type) {
                TxnType.INCOME -> {
                    listOf(
                        Posting(
                            "",
                            draft.primaryAccount,
                            Side.DEBIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                        Posting(
                            "",
                            draft.secondaryAccount,
                            Side.CREDIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                    )
                }

                TxnType.EXPENSE -> {
                    listOf(
                        Posting(
                            "",
                            draft.secondaryAccount,
                            Side.DEBIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                        Posting(
                            "",
                            draft.primaryAccount,
                            Side.CREDIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                    )
                }

                TxnType.TRANSFER -> {
                    listOf(
                        Posting(
                            "",
                            draft.secondaryAccount,
                            Side.DEBIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                        Posting(
                            "",
                            draft.primaryAccount,
                            Side.CREDIT,
                            draft.amountMinor,
                            draft.currency,
                            draft.amountMinor,
                        ),
                    )
                }

                else -> {
                    return Result.failure(IllegalArgumentException("unsupported entry type: ${draft.type}"))
                }
            }
        // Deterministic idempotency: the same draft replays (E14) instead of
        // double-posting on a repeated tap/retry.
        val idem =
            "entry:${draft.type}:${draft.date}:${draft.primaryAccount}:" +
                "${draft.secondaryAccount}:${draft.amountMinor}:${draft.currency}:${clock() / 60_000}"
        val txn =
            Txn(
                guid = newGuid(),
                date = draft.date.format(dateFormatter),
                txnType = draft.type,
                idempotencyKey = idem,
                note = draft.note,
                postings = lines,
            )
        return try {
            repo.post(txn, accounts, PostMetadata(draft.payeeName, draft.tags))
            Result.success(txn)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * S-013: central category-use rule — income/expense entries must use
     * an ACTIVE, non-merged category account of the matching flow type;
     * transfers carry no income/expense category semantics. The entry UI
     * only renders what this layer decides.
     */
    private fun validateCategoryUse(
        draft: EntryDraft,
        accounts: Map<String, Long>,
    ) {
        if (draft.type != TxnType.INCOME && draft.type != TxnType.EXPENSE) return
        val required = if (draft.type == TxnType.INCOME) "income" else "expense"
        val id = accounts[draft.secondaryAccount] ?: return
        val row = repo.accountById(id) ?: return
        if (row.type != required) {
            throw PostError.BadCategory("expected an $required category for this entry")
        }
        if (row.archived_at != null) {
            throw PostError.BadCategory("'${row.name}' is archived and cannot take new entries")
        }
        if (repo.categoryFoldTarget(id) != null) {
            throw PostError.BadCategory("'${row.name}' was merged and cannot take new entries")
        }
    }

    /**
     * Posts an entry with an EXPLICIT idempotency key (recurring
     * confirm-before-post): the same key replays instead of duplicating.
     */
    fun postEntryWithKey(
        draft: EntryDraft,
        idemKey: String,
    ): Result<Txn> =
        try {
            val accounts = repo.accountIdsByName()
            listOf(draft.primaryAccount, draft.secondaryAccount).forEach { a ->
                if (accounts[a] == null) {
                    return Result.failure(IllegalArgumentException("unknown account: $a"))
                }
            }
            validateCategoryUse(draft, accounts)
            val lines =
                when (draft.type) {
                    TxnType.INCOME -> {
                        listOf(
                            Posting(
                                "",
                                draft.primaryAccount,
                                Side.DEBIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                            Posting(
                                "",
                                draft.secondaryAccount,
                                Side.CREDIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                        )
                    }

                    TxnType.EXPENSE -> {
                        listOf(
                            Posting(
                                "",
                                draft.secondaryAccount,
                                Side.DEBIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                            Posting(
                                "",
                                draft.primaryAccount,
                                Side.CREDIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                        )
                    }

                    TxnType.TRANSFER -> {
                        listOf(
                            Posting(
                                "",
                                draft.secondaryAccount,
                                Side.DEBIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                            Posting(
                                "",
                                draft.primaryAccount,
                                Side.CREDIT,
                                draft.amountMinor,
                                draft.currency,
                                draft.amountMinor,
                            ),
                        )
                    }

                    else -> {
                        return Result.failure(IllegalArgumentException("unsupported: ${'$'}{draft.type}"))
                    }
                }
            val txn =
                Txn(
                    guid = newGuid(),
                    date = draft.date.format(dateFormatter),
                    txnType = draft.type,
                    idempotencyKey = idemKey,
                    note = draft.note,
                    postings = lines,
                )
            repo.post(txn, accounts, PostMetadata(draft.payeeName, draft.tags))
            Result.success(txn)
        } catch (e: Exception) {
            Result.failure(e)
        }

    /** Voids an entry with a reason: a linked reversal (E9/E10), never a mutation. */
    fun voidEntry(
        txnGuid: String,
        reason: String,
    ): Result<Unit> =
        try {
            val txn =
                repo.postedTxnRows().firstOrNull { it.guid == txnGuid }
                    ?: return Result.failure(IllegalArgumentException("unknown entry: $txnGuid"))
            val date = LocalDate.now().format(dateFormatter)
            val postings =
                repo.postingsByTxn()[txn.id].orEmpty().map { p ->
                    // Mirror posting: sides swapped.
                    Posting(
                        txnGuid,
                        p.accountName,
                        if (p.side == "debit") Side.CREDIT else Side.DEBIT,
                        p.amountMinor,
                        p.currencyCode,
                        p.amountBaseMinor,
                    )
                }
            val reversal =
                Txn(
                    guid = newGuid(),
                    date = date,
                    txnType = TxnType.REVERSAL,
                    idempotencyKey = "void:$txnGuid",
                    voidReason = reason,
                    reverses = txnGuid,
                    postings = postings,
                )
            repo.post(reversal, repo.accountIdsByName())
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }

    /**
     * Posts a validated split transaction (S-009 Slice 1): the domain
     * layer enforces the exact-sum invariant (SplitEntry.validate) BEFORE
     * anything reaches storage; unknown accounts are refused without
     * writes; the posting is atomic and idempotent.
     */
    fun postSplit(draft: SplitEntry.Draft): Result<Txn> {
        return try {
            SplitEntry.validate(draft)
            val accounts = repo.accountIdsByName()
            val allAccounts = listOf(draft.primaryAccount) + draft.lines.map { it.account }
            val unknown = allAccounts.firstOrNull { accounts[it] == null }
            if (unknown != null) {
                return Result.failure(IllegalArgumentException("unknown account: $unknown"))
            }
            val txn = SplitEntry.toTxn(draft, SplitEntry.idemKey(draft))
            repo.post(txn, accounts)
            Result.success(txn)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ----------------------------------------------------------- dashboard

    fun dashboard(baseCurrency: String): DashboardTotals {
        val totals = repo.accountTotals()
        val assets = totals.filter { it.type == "asset" }.sumOf { it.balanceMinor }
        // Liabilities are credit-normal (balance = credit − debit, positive
        // when owed); the dashboard reports the owed MAGNITUDE.
        val liabilities = totals.filter { it.type == "liability" }.sumOf { it.balanceMinor }
        val month = LocalDate.now().withDayOfMonth(1).format(dateFormatter)
        val monthEnd = LocalDate.now().withDayOfMonth(LocalDate.now().lengthOfMonth()).format(dateFormatter)
        val flows = repo.flowTotals(month, monthEnd)
        return DashboardTotals(
            assetsMinor = assets,
            liabilitiesMinor = liabilities,
            netWorthMinor = assets - liabilities,
            incomeThisMonthMinor = flows.income,
            expensesThisMonthMinor = flows.expenses,
        )
    }

    // -------------------------------------------------------------- ledger

    fun ledger(): List<LedgerRow> = repo.ledger()

    /** Per-account history (S-009 Slice 5): journal-derived, running balance included. */
    fun accountHistory(accountId: Long): List<LedgerRow> = repo.accountLedger(accountId)

    /**
     * Global search (S-009 Slice 6): note + account-name matches,
     * deduplicated to ONE row per matched transaction (posting grain
     * internally, entry grain for the user).
     */
    fun search(query: String): List<LedgerRow> =
        repo
            .searchPostings(query.trim())
            .distinctBy { it.txnGuid }

    fun countTxns(): Long = repo.countTxns()

    private fun newGuid(): String = "rr-" + UUID.randomUUID().toString()

    companion object {
        /** Default category tree seeded on book creation (D-012: categories are accounts). */
        val DEFAULT_EXPENSE_CATEGORIES =
            listOf(
                "Expenses:Food",
                "Expenses:Transport",
                "Expenses:Groceries",
                "Expenses:Rent",
                "Expenses:Utilities",
                "Expenses:Entertainment",
                "Expenses:Health",
                "Expenses:Shopping",
                "Expenses:Education",
                "Expenses:Travel",
                "Expenses:Other",
            )
        val DEFAULT_INCOME_CATEGORIES =
            listOf("Income:Salary", "Income:Freelance", "Income:Interest", "Income:Refunds", "Income:Other")
    }
}
