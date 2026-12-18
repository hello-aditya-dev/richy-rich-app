package io.github.helloadityadev.richyrich.core.database.repo

import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.sql.SQLException

/** A persisted (or replayed) journal entry row. */
data class PersistedTxn(
    val id: Long,
    val guid: String,
    val replayed: Boolean,
)

/** One account's journal-derived totals; balance has the debit-normal sign applied. */
data class AccountTotals(
    val accountId: Long,
    val name: String,
    val type: String,
    val currencyCode: String,
    val debitSum: Long,
    val creditSum: Long,
) {
    /** Debit-normal accounts (asset, expense) display debits − credits; the rest the mirror. */
    val balanceMinor: Long
        get() = if (type == "asset" || type == "expense") debitSum - creditSum else creditSum - debitSum
}

/** Period income/expense totals (journal-derived). */
data class FlowTotals(
    val income: Long,
    val expenses: Long,
)

/** One ledger row with its running account position (signed: debit +, credit −). */
data class LedgerRow(
    val dateLocal: String,
    val txnGuid: String,
    val txnType: String,
    val txnDbId: Long,
    val accountId: Long,
    val accountName: String,
    val side: String,
    val amountMinor: Long,
    val currencyCode: String,
    val amountBaseMinor: Long,
    val runningSigned: Long,
)

/**
 * The atomic persistence boundary between the pure domain engine and
 * SQLite (backlog task 1.7).
 *
 * Contract:
 * - [post] persists a DOMAIN-VALIDATED entry — header, postings and the
 *   `posted` audit event — inside ONE transaction: any failure rolls the
 *   write back completely and surfaces as a typed [RepositoryError]; a
 *   partially persisted transaction is impossible by construction
 *   (INV-4/E15 at the storage layer).
 * - Idempotency (E14): the same key + same payload replays the existing
 *   row; the same key + a different payload raises [DuplicateKeyError];
 *   the UNIQUE constraint is the race backstop, not the only guard.
 * - Posted history is immutable — there is no update/delete path in this
 *   API at all, and the schema's triggers abort any direct attempt
 *   (INV-7).
 * - Balances are never stored: every derived value is computed from the
 *   postings (INV-6) via the derived-query surface used by 1.8 parity.
 *
 * S-010: 33 functions — the single persistence boundary by design
 * (APPLICATION_STRUCTURE.md); splitting it would scatter transaction
 * ownership. TooManyFunctions is suppressed here for that reason.
 */
@Suppress("TooManyFunctions")
class JournalRepository(
    db: RichyRichDatabase,
    private val driver: app.cash.sqldelight.db.SqlDriver,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val db: RichyRichDatabase = db

    // -- setup -----------------------------------------------------------------

    fun seedCurrency(
        code: String,
        exponent: Int,
        symbol: String,
        name: String,
    ) {
        db.currencyQueries.insertCurrency(code, exponent.toLong(), symbol, name)
    }

    fun setSetting(
        key: String,
        value: String,
    ) {
        db.settingsQueries.upsertSetting(key, value, clock())
    }

    /** Removes a setting entirely (archive semantics for optional keys). */
    fun removeSetting(key: String) {
        db.settingsQueries.deleteSetting(key)
    }

    fun setting(key: String): String? = db.settingsQueries.selectSetting(key).executeAsOneOrNull()

    fun addAccount(
        name: String,
        type: String,
        subtype: String?,
        currencyCode: String,
    ): Long {
        db.accountQueries.selectAccountByName(name).executeAsOneOrNull()?.let {
            throw DuplicateAccountError(name)
        }
        val now = clock()
        // insert + last_insert_rowid in ONE transaction: SQLDelight's
        // transaction pins a single connection, so the rowid is read from
        // the connection that performed the insert (file-backed drivers
        // serve non-transactional statements from a connection pool).
        return db.transactionWithResult {
            db.accountQueries.insertAccount(
                name = name,
                type = type,
                subtype = subtype,
                currency_code = currencyCode,
                parent_id = null,
                icon = null,
                color = null,
                sort_order = 0,
                created_at = now,
                updated_at = now,
            )
            db.accountQueries.lastInsertRowId().executeAsOne()
        }
    }

    /** The book's account count (base-currency gate: 0 = currency still choosable). */
    fun accountCount(): Long = db.accountQueries.countAccounts().executeAsOne()

    fun accountIdsByName(): Map<String, Long> =
        db.accountQueries
            .selectAllAccounts()
            .executeAsList()
            .associate { it.name to it.id }

    /** Null-returning variant for existence checks. */
    fun accountIdOrNull(name: String): Long? =
        db.accountQueries
            .selectAccountByName(name)
            .executeAsOneOrNull()
            ?.id

    fun accountId(name: String): Long =
        db.accountQueries
            .selectAccountByName(name)
            .executeAsOneOrNull()
            ?.id
            ?: throw UnknownAccountError(name)

    // -- the atomic write ---------------------------------------------------------

    /**
     * Persists one domain-validated journal entry atomically: txn header +
     * postings + `posted` event. Resolves link guids (reverses/refunds/
     * supersedes) to database ids. Idempotent on the entry's key.
     */
    fun post(
        txn: Txn,
        accountIds: Map<String, Long>,
    ): PersistedTxn {
        val key = txn.idempotencyKey
        if (key != null) {
            val existing = db.txnQueries.selectTxnByIdempotencyKey(key).executeAsOneOrNull()
            if (existing != null) {
                if (existing.payload_json == payloadOf(txn, accountIds)) {
                    return PersistedTxn(existing.id, existing.guid, replayed = true)
                }
                throw DuplicateKeyError(key)
            }
        }
        val links =
            PostLinks(
                reversesId = txn.reverses?.let { resolveTxnId(it) },
                refundsId = txn.refunds?.let { resolveTxnId(it) },
                supersedesId = txn.supersedes?.let { resolveTxnId(it) },
            )
        return try {
            db.transactionWithResult {
                val now = clock()
                db.txnQueries.insertTxn(
                    guid = txn.guid,
                    idempotency_key = key,
                    date_local = txn.date,
                    status = "posted",
                    txn_type = txn.txnType.toDbName(),
                    payee_id = null,
                    note = txn.note,
                    payload_json = payloadOf(txn, accountIds),
                    void_reason = txn.voidReason,
                    reverses_txn_id = links.reversesId,
                    refund_of_txn_id = links.refundsId,
                    supersedes_txn_id = links.supersedesId,
                    created_at = now,
                    posted_at = now,
                    updated_at = now,
                )
                val txnId = db.accountQueries.lastInsertRowId().executeAsOne()
                txn.postings.forEachIndexed { index, p ->
                    val accountId =
                        accountIds[p.account]
                            ?: throw UnknownAccountError(p.account)
                    db.postingQueries.insertPosting(
                        txn_id = txnId,
                        account_id = accountId,
                        side = if (p.side == Side.DEBIT) "debit" else "credit",
                        amount_minor = p.amountNative,
                        currency_code = p.currency,
                        amount_base_minor = p.amountBase,
                        fx_rate = null,
                        rate_as_of = null,
                        sort_order = index.toLong(),
                    )
                }
                db.txn_eventsQueries.insertEvent(
                    txn_id = txnId,
                    event_type = "posted",
                    actor = "user",
                    occurred_at = now,
                    payload_json = "{}",
                )
                insertSearchIndexRow(txnId, txn)
                PersistedTxn(txnId, txn.guid, replayed = false)
            }
        } catch (e: SQLException) {
            throw ConstraintViolation(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * S-010 Sprint 1 — one index row per POSTED txn, inserted inside the
     * post transaction so the index can never lag the journal. Indexed
     * text: the note plus every distinct account name the entry touches
     * (categories ARE accounts, D-012). Reversals and voids are ordinary
     * posted txns, so audit history stays searchable by construction.
     */
    private fun insertSearchIndexRow(
        txnId: Long,
        txn: Txn,
    ) {
        val accountNames = txn.postings.map { it.account }.distinct()
        db.search_indexQueries.insertIndexRow(
            rowid = txnId,
            txn_id = txnId.toString(),
            note = txn.note.orEmpty(),
            payee = "",
            category = accountNames.joinToString(" "),
            tag = "",
        )
    }

    private fun resolveTxnId(guid: String): Long =
        db.txnQueries
            .selectTxnByGuid(guid)
            .executeAsOneOrNull()
            ?.id
            ?: throw UnknownTxnError(guid)

    // -- derived queries (INV-6: balances are computed, never stored) --------

    /** Account totals with the debit-normal display sign applied (all accounts, zeros included). */
    fun accountTotals(): List<AccountTotals> {
        val sums =
            db.postingQueries
                .accountTotals()
                .executeAsList()
                .associateBy { it.account_id }
        return db.accountQueries.selectAllAccounts().executeAsList().map { account ->
            val row = sums[account.id]
            AccountTotals(
                accountId = account.id,
                name = account.name,
                type = account.type,
                currencyCode = account.currency_code,
                debitSum = row?.debit_sum ?: 0L,
                creditSum = row?.credit_sum ?: 0L,
            )
        }
    }

    /** Net worth at book value: Σ asset balances − Σ liability balances. */
    fun netWorthAtBookValue(): Long =
        accountTotals()
            .filter { it.type == "asset" || it.type == "liability" }
            .sumOf { if (it.type == "asset") it.balanceMinor else -it.balanceMinor }

    /** Income vs expense totals over a local-date period (inclusive). */
    fun flowTotals(
        fromLocal: String,
        toLocal: String,
    ): FlowTotals {
        val rows = db.postingQueries.postingFlowBetween(fromLocal, toLocal).executeAsList()
        val income =
            rows
                .filter { it.type == "income" }
                .sumOf { it.credit_sum - it.debit_sum }
        val expenses =
            rows
                .filter { it.type == "expense" }
                .sumOf { it.debit_sum - it.credit_sum }
        return FlowTotals(income, expenses)
    }

    /**
     * The ledger projection in the documented order (local date, then
     * insertion id, then line order), each row carrying the account's
     * running signed position (debit +, credit −).
     */
    fun ledger(): List<LedgerRow> {
        val running = HashMap<Long, Long>()
        return db.postingQueries.postingsLedger().executeAsList().map { row ->
            val delta = if (row.side == "debit") row.amount_base_minor else -row.amount_base_minor
            val next = (running[row.account_id] ?: 0L) + delta
            running[row.account_id] = next
            LedgerRow(
                dateLocal = row.date_local,
                txnGuid = row.txn_guid,
                txnType = row.txn_type,
                txnDbId = row.txn_db_id,
                accountId = row.account_id,
                accountName = row.account_name,
                side = row.side,
                amountMinor = row.amount_minor,
                currencyCode = row.currency_code,
                amountBaseMinor = row.amount_base_minor,
                runningSigned = next,
            )
        }
    }

    /**
     * Per-account history (S-009 Slice 5): chronological postings of one
     * account with a running signed balance (same discipline as [ledger]).
     */
    fun accountLedger(accountId: Long): List<LedgerRow> {
        val running = 0L
        var acc = running
        return db.postingQueries.postingsLedgerForAccount(accountId).executeAsList().map { row ->
            val delta = if (row.side == "debit") row.amount_base_minor else -row.amount_base_minor
            acc += delta
            LedgerRow(
                dateLocal = row.date_local,
                txnGuid = row.txn_guid,
                txnType = row.txn_type,
                txnDbId = row.txn_db_id,
                accountId = row.account_id,
                accountName = row.account_name,
                side = row.side,
                amountMinor = row.amount_minor,
                currencyCode = row.currency_code,
                amountBaseMinor = row.amount_base_minor,
                runningSigned = acc,
            )
        }
    }

    /**
     * Global search (S-010 Sprint 1): FTS5 over `search_index` (note +
     * account/category names). The query is sanitized to FTS5-safe
     * tokens — raw user input NEVER reaches the MATCH expression, so
     * `100%`, quotes and SQL-injection-like text are inert. Results are
     * txn-grain (one row per matching transaction) and hydrated from the
     * journal like every other derived view.
     */
    fun searchPostings(
        query: String,
        limit: Long = 100,
    ): List<LedgerRow> {
        val ftsQuery = sanitizeFtsQuery(query) ?: return emptyList()
        val txnIds =
            db.search_indexQueries
                .matchTxnIds(ftsQuery, limit)
                .executeAsList()
                .distinct()
        if (txnIds.isEmpty()) return emptyList()
        return postingsForTxnIds(txnIds)
    }

    /**
     * Hydrate matched txn ids to ledger rows. Ids are integers produced
     * by the FTS index itself (never user input), each bound as a
     * parameter into a temporary `IN (?,?,...)` statement — no string
     * interpolation of values.
     */
    private fun postingsForTxnIds(txnIds: List<Long>): List<LedgerRow> {
        require(txnIds.isNotEmpty())
        val placeholders = txnIds.joinToString(",") { "?" }
        val sql =
            "SELECT t.date_local AS date_local, t.guid AS txn_guid, t.txn_type AS txn_type, t.id AS txn_db_id, " +
                "p.account_id AS account_id, a.name AS account_name, p.side AS side, p.amount_minor AS amount_minor, " +
                "p.currency_code AS currency_code, p.amount_base_minor AS amount_base_minor " +
                "FROM posting p JOIN txn t ON t.id = p.txn_id JOIN account a ON a.id = p.account_id " +
                "WHERE t.status = 'posted' AND t.id IN ($placeholders) " +
                "ORDER BY t.date_local DESC, t.id DESC, p.sort_order, p.id"
        val mapper: (app.cash.sqldelight.db.SqlCursor) -> app.cash.sqldelight.db.QueryResult<List<LedgerRow>> =
            { cursor ->
                val rows = mutableListOf<LedgerRow>()
                while (cursor.next().value) {
                    rows +=
                        LedgerRow(
                            dateLocal = cursor.getString(0) ?: "",
                            txnGuid = cursor.getString(1) ?: "",
                            txnType = cursor.getString(2) ?: "",
                            txnDbId = cursor.getLong(3) ?: 0L,
                            accountId = cursor.getLong(4) ?: 0L,
                            accountName = cursor.getString(5) ?: "",
                            side = cursor.getString(6) ?: "",
                            amountMinor = cursor.getLong(7) ?: 0L,
                            currencyCode = cursor.getString(8) ?: "",
                            amountBaseMinor = cursor.getLong(9) ?: 0L,
                            runningSigned = 0L,
                        )
                }
                app.cash.sqldelight.db.QueryResult
                    .Value(rows)
            }
        val binder: (app.cash.sqldelight.db.SqlPreparedStatement) -> Unit = { stmt ->
            txnIds.forEachIndexed { i, id -> stmt.bindLong(i, id) }
        }
        return driver.executeQuery(2, sql, mapper, txnIds.size, binder).value
    }

    /**
     * S-010 Sprint 1: FTS5 tokenizer equivalence with the sanitizer.
     * Raw input is NOT safe as a MATCH expression (quotes, `%`, `-`,
     * operators are expression syntax); only simple alphanumeric tokens
     * are passed through, quoted, with our own trailing prefix `*`, and
     * OR-joined. Any input that yields no safe token (empty,
     * punctuation-only, huge, injection attempts) degrades to an empty
     * result — never an error surface.
     */
    private fun sanitizeFtsQuery(raw: String): String? {
        if (raw.isBlank() || raw.length > MAX_QUERY_LENGTH) return null
        val tokens =
            raw
                .split(FTS_TOKEN_BOUNDARY)
                .filter { it.isNotBlank() }
                .map { token ->
                    val cleaned = token.filter { it.isLetterOrDigit() || it == '_' }
                    if (cleaned.isBlank()) null else cleaned
                }.filterNotNull()
                .distinct()
                .take(MAX_TOKENS)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(" OR ") { "\"$it\"*" }
    }

    fun countTxns(): Long = db.txnQueries.countTxns().executeAsOne()

    fun countPostings(): Long = db.postingQueries.countPostings().executeAsOne()

    // -- Track 2.5: full-book export + atomic restore ------------------------------

    /** Account rows (name/type/currency) for the backup payload. */
    fun accountRows(): List<AccountRow> =
        db.accountQueries
            .selectAccountRows()
            .executeAsList()
            .map { AccountRow(it.name, it.type, it.currency_code) }

    /** A lightweight account row (the backup carries names, not ids). */
    data class AccountRow(
        val name: String,
        val type: String,
        val currencyCode: String,
    )

    /** Posted-txn rows in ledger order, link guids resolved. */
    fun postedTxnRows(): List<TxnRow> =
        db.txnQueries
            .selectAllTxnsOrdered()
            .executeAsList()
            .map { row ->
                TxnRow(
                    id = row.id,
                    guid = row.guid,
                    dateLocal = row.date_local,
                    status = row.status,
                    txnType = row.txn_type,
                    idempotencyKey = row.idempotency_key,
                    note = row.note,
                    voidReason = row.void_reason,
                    seq = row.id.toInt(),
                    reversesGuid = row.reverses_txn_id?.let { guidFor(it) },
                    refundsGuid = row.refund_of_txn_id?.let { guidFor(it) },
                    supersedesGuid = row.supersedes_txn_id?.let { guidFor(it) },
                )
            }

    /** A txn row with links resolved to GUIDs (the payload's reference form). */
    data class TxnRow(
        val id: Long,
        val guid: String,
        val dateLocal: String,
        val status: String,
        val txnType: String,
        val idempotencyKey: String?,
        val note: String?,
        val voidReason: String?,
        val seq: Int,
        val reversesGuid: String?,
        val refundsGuid: String?,
        val supersedesGuid: String?,
    )

    private fun guidFor(id: Long): String =
        db.txnQueries
            .selectTxnById(id)
            .executeAsOneOrNull()
            ?.guid
            ?: "unknown:$id"

    /** Every posting grouped by txn id, with the account NAME. */
    fun postingsByTxn(): Map<Long, List<PostingRow>> =
        db.postingQueries
            .allPostingsWithAccountNames()
            .executeAsList()
            .groupBy { it.txn_id }
            .mapValues { (_, rows) ->
                rows.map {
                    PostingRow(
                        accountName = it.account_name,
                        side = it.side,
                        amountMinor = it.amount_minor,
                        currencyCode = it.currency_code,
                        amountBaseMinor = it.amount_base_minor,
                    )
                }
            }

    /** One posting line (account name + amount fields). */
    data class PostingRow(
        val accountName: String,
        val side: String,
        val amountMinor: Long,
        val currencyCode: String,
        val amountBaseMinor: Long,
    )

    /** Date range (first/last local date) of the book — the restore preview. */
    fun dateRange(): Pair<String, String>? {
        val row = db.txnQueries.selectTxnDateRange().executeAsOneOrNull() ?: return null
        return if (row.first_date != null && row.last_date != null) row.first_date to row.last_date else null
    }

    /**
     * ATOMIC restore (Track 2.5 § D): rebuild the whole book from a
     * domain journal in ONE database transaction — either every table is
     * wiped and repopulated, or nothing changes at all. Any failure
     * rolls back and leaves the current book byte-identical
     * (BACKUP_AND_RESTORATION.md § 2 step 4, INV-4 applied at restore).
     */
    fun rebuildFromJournal(journal: io.github.helloadityadev.richyrich.domain.engine.Journal): Boolean =
        try {
            db.transactionWithResult {
                wipeAllTables()
                // currencies first (accounts reference them), settings last.
                journal.accounts.values.forEach { a ->
                    val currency = Currencies.forCode(a.currency)
                    db.currencyQueries.insertCurrency(
                        code = a.currency,
                        exponent = currency.exponent.toLong(),
                        symbol = currency.symbol,
                        name = currency.name,
                    )
                }
                journal.txns.forEach { t ->
                    db.txnQueries.insertTxn(
                        guid = t.guid,
                        idempotency_key = t.idempotencyKey,
                        date_local = t.date,
                        status = t.status,
                        txn_type = t.txnType.name.lowercase(),
                        payee_id = null,
                        note = t.note,
                        payload_json = null,
                        void_reason = t.voidReason,
                        reverses_txn_id = null,
                        refund_of_txn_id = null,
                        supersedes_txn_id = null,
                        created_at = clock(),
                        posted_at = clock(),
                        updated_at = clock(),
                    )
                }
                // accounts + postings now that txn ids exist.
                journal.accounts.values.forEach { a ->
                    db.accountQueries.insertAccount(
                        name = a.name,
                        type = a.type.name.lowercase(),
                        subtype = null,
                        currency_code = a.currency,
                        parent_id = null,
                        icon = null,
                        color = null,
                        sort_order = 0,
                        created_at = clock(),
                        updated_at = clock(),
                    )
                }
                val accountIds =
                    db.accountQueries
                        .selectAllAccounts()
                        .executeAsList()
                        .associate { it.name to it.id }
                val txnIdByGuid =
                    db.txnQueries
                        .selectAllTxnsOrdered()
                        .executeAsList()
                        .associate { it.guid to it.id }
                journal.txns.forEach { t ->
                    val txnId =
                        txnIdByGuid[t.guid]
                            ?: throw IllegalArgumentException("restore failed: unknown txn ${t.guid}")
                    t.postings.forEachIndexed { index, p ->
                        db.postingQueries.insertPosting(
                            txn_id = txnId,
                            account_id =
                                accountIds[p.account]
                                    ?: throw IllegalArgumentException("restore failed: unknown account ${p.account}"),
                            side = p.side.name.lowercase(),
                            amount_minor = p.amountNative,
                            currency_code = p.currency,
                            amount_base_minor = p.amountBase,
                            fx_rate = null,
                            rate_as_of = null,
                            sort_order = index.toLong(),
                        )
                    }
                    db.txn_eventsQueries.insertEvent(
                        txn_id = txnId,
                        event_type = "posted",
                        actor = "user",
                        occurred_at = clock(),
                        payload_json = "{}",
                    )
                }
                db.settingsQueries.upsertSetting(
                    key = "book.base_currency",
                    value_ = journal.baseCurrency,
                    updated_at = clock(),
                )
                rebuildSearchIndex()
                true
            }
        } catch (e: Exception) {
            false
        }

    /**
     * S-011 Sprint 1 — upgrade/backfill gate, called once at database
     * open. Books created before FTS population (S-010) have journal rows
     * but an empty index; this check heals that divergence exactly once
     * and also self-heals any future drift (a crash mid-rebuild retries
     * on the next launch). Divergence detection doubles as the version
     * marker: posted-txn count == index row count means no work to do,
     * so the common path is a single COUNT per launch.
     */
    fun ensureSearchIndexBackfilled() {
        val postedTxns = db.txnQueries.countTxns().executeAsOne()
        val indexedRows = db.search_indexQueries.countIndexRows().executeAsOne()
        if (postedTxns == indexedRows) return
        db.transaction {
            // Re-check inside the transaction: another writer may have
            // completed the backfill concurrently on this same connection.
            val nowPosted = db.txnQueries.countTxns().executeAsOne()
            val nowIndexed = db.search_indexQueries.countIndexRows().executeAsOne()
            if (nowPosted != nowIndexed) rebuildSearchIndex()
        }
    }

    /**
     * S-010 Sprint 1: full index rebuild — used by restore and any future
     * migration. Contentless FTS5 has no stored content to preserve, so
     * the rebuild is `delete-all` + one insert per posted txn, INSIDE the
     * caller's transaction (the restore transaction): either the whole
     * index matches the restored book, or nothing changed at all.
     */
    private fun rebuildSearchIndex() {
        // FTS5 'delete-all' command row: SQLDelight's grammar rejects it,
        // so it goes through the raw driver — still INSIDE the restore
        // transaction (the repository is the transaction owner here).
        driver.execute(0, "INSERT INTO search_index(search_index) VALUES('delete-all')", 0) { }
        db.txnQueries
            .selectAllTxnsOrdered()
            .executeAsList()
            .filter { it.status == "posted" }
            .forEach { row ->
                val accountNames =
                    db.postingQueries
                        .selectPostingsForTxn(row.id)
                        .executeAsList()
                        .mapNotNull { posting ->
                            db.accountQueries
                                .selectAccountById(posting.account_id)
                                .executeAsOneOrNull()
                                ?.name
                        }.distinct()
                db.search_indexQueries.insertIndexRow(
                    rowid = row.id,
                    txn_id = row.id.toString(),
                    note = row.note.orEmpty(),
                    payee = "",
                    category = accountNames.joinToString(" "),
                    tag = "",
                )
            }
    }

    private fun idForGuid(guid: String): Long? =
        db.txnQueries
            .selectTxnByGuid(guid)
            .executeAsOneOrNull()
            ?.id

    /**
     * Clears every table (restore replaces the book — SETTINGS.md destructive
     * rule). The posting wipe is the AUTHORIZED path: guards off → delete →
     * guards back on, all inside the caller's transaction.
     */
    private fun wipeAllTables() {
        db.postingQueries.restoreWipeGuardOff()
        db.postingQueries.restoreWipeGuardOff2()
        db.postingQueries.restoreWipeDeleteAll()
        db.postingQueries.restoreWipeGuardOnUpdate()
        db.postingQueries.restoreWipeGuardOnDelete()
        db.txn_eventsQueries.deleteAll()
        db.txnQueries.deleteAll()
        db.accountQueries.deleteAll()
        db.currencyQueries.deleteAll()
        db.settingsQueries.deleteAll()
    }

    // -- internals ---------------------------------------------------------------

    /**
     * The repository's canonical idempotency payload: an injective function
     * of (date, type, postings). The domain engine has its own canonical
     * form with the same contract; each layer compares like-for-like.
     */
    private fun payloadOf(
        txn: Txn,
        accountIds: Map<String, Long>,
    ): String {
        val lines =
            txn.postings.joinToString("~") { p ->
                listOf(
                    accountIds[p.account] ?: UNKNOWN_ACCOUNT,
                    p.side.name,
                    p.amountNative.toString(),
                    p.currency,
                    p.amountBase.toString(),
                ).joinToString("`")
            }
        return listOf(txn.date, txn.txnType.name, lines).joinToString("`")
    }

    private fun TxnType.toDbName(): String =
        when (this) {
            TxnType.INCOME -> "income"
            TxnType.EXPENSE -> "expense"
            TxnType.TRANSFER -> "transfer"
            TxnType.ADJUSTMENT -> "adjustment"
            TxnType.REFUND -> "refund"
            TxnType.REVERSAL -> "reversal"
        }

    private data class PostLinks(
        val reversesId: Long?,
        val refundsId: Long?,
        val supersedesId: Long?,
    )

    private companion object {
        const val UNKNOWN_ACCOUNT = "?"

        /** Sanitizer bounds (S-010): input beyond these degrades to empty. */
        const val MAX_QUERY_LENGTH = 256
        const val MAX_TOKENS = 8

        /**
         * Split on whitespace plus the punctuation FTS5 treats as
         * expression syntax; only letters/digits/underscore survive
         * inside each token.
         */
        val FTS_TOKEN_BOUNDARY = Regex("[\\s,;:!?.()\\[\\]{}<>|+\\-*/&^\"'=]+")
    }
}

/** The chart of accounts already contains this name (domain rule: unique). */
class DuplicateAccountError(
    val name: String,
) : RepositoryError("an account named '$name' already exists")
