package io.github.helloadityadev.richyrich.core.database.repo

import io.github.helloadityadev.richyrich.core.database.Account
import io.github.helloadityadev.richyrich.core.database.Payee
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.Tag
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

    /** S-013: one-pass parent map (no N+1 in the accounts/picker paths). */
    fun accountParentIds(): Map<Long, Long?> =
        db.accountQueries
            .selectAllAccounts()
            .executeAsList()
            .associate { it.id to it.parent_id }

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
        metadata: PostMetadata? = null,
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
                // S-013: payee get-or-create INSIDE the post transaction —
                // a posting failure rolls the payee row back too (no orphans).
                val payeeId = metadata?.payeeName?.let { resolveOrCreatePayee(it) }
                db.txnQueries.insertTxn(
                    guid = txn.guid,
                    idempotency_key = key,
                    date_local = txn.date,
                    status = "posted",
                    txn_type = txn.txnType.toDbName(),
                    payee_id = payeeId,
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
                metadata?.tags?.takeIf { it.isNotEmpty() }?.let { names ->
                    linkTags(txnId, names)
                }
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
        val text = indexTextFor(txnId)
        db.search_indexQueries.insertIndexRow(
            rowid = txnId,
            txn_id = txnId.toString(),
            note = text.first,
            payee = text.second,
            category = text.third,
            tag = text.fourth,
        )
    }

    /**
     * S-013: the exact searchable text of one posted txn, computed from
     * current DB state. This MUST stay the single definition of indexed
     * text: rebuild and per-row updates both call it, so the contentless
     * delete contract (delete with the exact stored values) holds.
     * Category text includes posting account names AND, for merged-away
     * sources (ADR-0004 fold), the fold target name — searches hit under
     * either name while the journal itself stays untouched.
     */
    internal fun indexTextFor(txnId: Long): ComputedIndexText {
        val txnRow =
            db.txnQueries.selectTxnById(txnId).executeAsOneOrNull()
                ?: return ComputedIndexText("", "", "", "")
        val note = txnRow.note.orEmpty()
        val payee =
            db.payeeQueries
                .selectPayeeForTxn(txnId)
                .executeAsOneOrNull()
                ?.name ?: ""
        val names =
            db.postingQueries
                .selectPostingsForTxn(txnId)
                .executeAsList()
                .mapNotNull {
                    db.accountQueries
                        .selectAccountById(it.account_id)
                        .executeAsOneOrNull()
                        ?.name
                }.distinct()
        val foldTargets =
            names.mapNotNull { raw ->
                db.accountQueries
                    .selectAccountByName(raw)
                    .executeAsOneOrNull()
                    ?.subtype
                    ?.takeIf { it.startsWith(MERGE_SUBTYPE_PREFIX) }
                    ?.removePrefix(MERGE_SUBTYPE_PREFIX)
                    ?.toLongOrNull()
                    ?.let {
                        db.accountQueries
                            .selectAccountById(it)
                            .executeAsOneOrNull()
                            ?.name
                    }
            }
        val category = (names + foldTargets).distinct().joinToString(" ")
        val tags =
            db.tagQueries
                .selectTagsForTxn(txnId)
                .executeAsList()
                .joinToString(" ") { it.name }
        return ComputedIndexText(note, payee, category, tags)
    }

    // Payee get-or-create with Kotlin-side normalization (SQLite UNIQUE
    // is BINARY and NOCASE is ASCII-only — Unicode folding happens here).
    private fun resolveOrCreatePayee(raw: String): Long {
        val name = requireTypeNameSafe(raw, "payee")
        db.payeeQueries
            .selectPayeeByName(name)
            .executeAsOneOrNull()
            ?.let { return it.id }
        db.payeeQueries.selectAllPayees().executeAsList().firstOrNull { it.name.lowercase() == name.lowercase() }?.let {
            return it.id
        }
        db.payeeQueries.insertPayee(name)
        return db.payeeQueries.lastInsertRowId().executeAsOne()
    }

    /** Tag get-or-create + link; idempotent per (txn, tag) via OR IGNORE. */
    private fun linkTags(
        txnId: Long,
        rawNames: List<String>,
    ) {
        val seen = mutableMapOf<String, Long>()
        rawNames.map { requireTypeNameSafe(it, "tag") }.forEach { name ->
            val tagId =
                seen[name.lowercase()]
                    ?: db.tagQueries
                        .selectTagByName(name)
                        .executeAsOneOrNull()
                        ?.id
                    ?: db.tagQueries
                        .selectAllTags()
                        .executeAsList()
                        .firstOrNull { it.name.lowercase() == name.lowercase() }
                        ?.id
                    ?: run {
                        db.tagQueries.insertTag(name)
                        db.tagQueries.lastInsertRowId().executeAsOne()
                    }
            seen[name.lowercase()] = tagId
            db.tagQueries.insertTxnTagIfAbsent(txnId, tagId)
        }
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

    // -- S-014: backup metadata export (the v1.1 payload fields) ------------

    /** Every account with its S-013/S-014 metadata (hierarchy, merge, archive, sort). */
    fun accountMetadataRows(): Map<String, AccountMetadataExport> =
        db.accountQueries
            .selectAllAccounts()
            .executeAsList()
            .associate { row ->
                row.name to
                    AccountMetadataExport(
                        // The payload carries merge markers by TARGET NAME
                        // (storage ids are freshly allocated on restore).
                        subtype = row.subtype?.let { translateMergeMarkerToPayload(it) },
                        parentName =
                            row.parent_id?.let { pid ->
                                db.accountQueries
                                    .selectAccountById(pid)
                                    .executeAsOneOrNull()
                                    ?.name
                            },
                        archivedAt = row.archived_at,
                        sortOrder = row.sort_order,
                        icon = row.icon,
                        color = row.color,
                    )
            }

    /**
     * S-014: `merged_into:<id>` in the database → `merged_into:<name>` in
     * the backup payload (ids are not stable across restore; names are
     * the payload's reference form, as for parents and postings).
     */
    private fun translateMergeMarkerToPayload(subtype: String): String {
        if (!subtype.startsWith(MERGE_SUBTYPE_PREFIX)) return subtype
        val targetId = subtype.removePrefix(MERGE_SUBTYPE_PREFIX).toLongOrNull() ?: return subtype
        val targetName =
            db.accountQueries
                .selectAccountById(targetId)
                .executeAsOneOrNull()
                ?.name ?: return subtype
        return "$MERGE_SUBTYPE_PREFIX$targetName"
    }

    /** The inverse translation for restore: name form → id form. */
    private fun translateMergeMarkerFromPayload(subtype: String): String {
        if (!subtype.startsWith(MERGE_SUBTYPE_PREFIX)) return subtype
        val targetName = subtype.removePrefix(MERGE_SUBTYPE_PREFIX)
        val targetId =
            db.accountQueries
                .selectAccountByName(targetName)
                .executeAsOneOrNull()
                ?.id
        return if (targetId != null) "$MERGE_SUBTYPE_PREFIX$targetId" else subtype
    }

    /** The export shape of one account's metadata (names, not storage ids). */
    data class AccountMetadataExport(
        val subtype: String?,
        val parentName: String?,
        val archivedAt: Long?,
        val sortOrder: Long,
        val icon: String?,
        val color: String?,
    )

    /**
     * S-014 v1.1: per-account metadata in backup-payload form (shared by
     * the codec's encode and this repository's restore). Defined here —
     * core:backup depends on core:database, not the other way round.
     */
    data class AccountBackupMetadata(
        val subtype: String? = null,
        val parentName: String? = null,
        val archivedAt: Long? = null,
        val sortOrder: Long = 0,
        val icon: String? = null,
        val color: String? = null,
    )

    /** The payee directory (ordered by name for a deterministic payload). */
    fun payeeNames(): List<String> =
        db.payeeQueries
            .selectAllPayees()
            .executeAsList()
            .map { it.name }

    /** The tag vocabulary (ordered by name for a deterministic payload). */
    fun tagNames(): List<String> =
        db.tagQueries
            .selectAllTags()
            .executeAsList()
            .map { it.name }

    /** Every txn→tag assignment keyed by txn GUID (the join table's export form). */
    fun tagsByTxnGuid(): Map<String, List<String>> {
        val txnIdToGuid =
            db.txnQueries
                .selectAllTxnsOrdered()
                .executeAsList()
                .associate { it.id to it.guid }
        val byTxn = HashMap<Long, MutableList<String>>()
        db.tagQueries.selectAllTags().executeAsList().forEach { tag ->
            db.tagQueries.selectTxnIdsForTag(tag.id).executeAsList().forEach { txnId ->
                val guid = txnIdToGuid[txnId] ?: return@forEach
                byTxn.getOrPut(txnId) { mutableListOf() }.add(tag.name)
            }
        }
        return byTxn
            .mapKeys { (id, _) -> txnIdToGuid[id]!! }
            .mapValues { (_, names) -> names.sorted() }
    }

    /** Every txn→payee link keyed by txn GUID. */
    fun payeesByTxnGuid(): Map<String, String> =
        db.txnQueries
            .selectTxnGuidPayeeName()
            .executeAsList()
            .associate { it.guid to it.payee_name }

    /** Book-scoped settings for the backup: `book.*` + `recurring.v1.*` (device-scoped keys stay out). */
    fun bookSettings(): Map<String, String> =
        db.settingsQueries
            .selectAllSettings()
            .executeAsList()
            .filter { it.key.startsWith("book.") || it.key.startsWith("recurring.v1.") }
            .associate { it.key to it.value_ }

    // -- S-014: CSV export support (posting-grain rows + txn metadata) ----

    /** One txn's export row by database id (the CSV attaches txn metadata to posting rows). */
    fun txnRowById(id: Long): TxnRow? =
        db.txnQueries.selectTxnById(id).executeAsOneOrNull()?.let { row ->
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

    /** Account id → type (the CSV carries the posting's account class). */
    fun accountTypesById(): Map<Long, String> =
        db.accountQueries
            .selectAllAccounts()
            .executeAsList()
            .associate { it.id to it.type }

    /**
     * The txn's category: the income/expense account among its postings
     * (D-012 — the category IS an account). Null when the entry touches
     * none (e.g. a plain transfer between two asset accounts).
     */
    fun categoryNameForTxn(txnId: Long): String? =
        db.postingQueries
            .selectPostingsForTxn(txnId)
            .executeAsList()
            .mapNotNull { p ->
                db.accountQueries.selectAccountById(p.account_id).executeAsOneOrNull()
            }.firstOrNull { it.type == "income" || it.type == "expense" }
            ?.name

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
     *
     * S-014: v1 payload restore (no metadata) — delegates to
     * [rebuildFromSnapshot] with empty metadata.
     */
    fun rebuildFromJournal(journal: io.github.helloadityadev.richyrich.domain.engine.Journal): Boolean =
        rebuildFromSnapshot(
            journal,
            BackupMetadata(),
        )

    /**
     * S-014 v1.1: the restore-side metadata bundle. All fields optional —
     * a v1.0 payload produces empty metadata and the v1 behaviour (no
     * merge markers, tags, payees or settings carry-over).
     */
    data class BackupMetadata(
        val accountMetadata: Map<String, AccountBackupMetadata> = emptyMap(),
        val payees: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val txnTags: Map<String, List<String>> = emptyMap(),
        val txnPayees: Map<String, String> = emptyMap(),
        val settings: Map<String, String> = emptyMap(),
    )

    /**
     * S-015 P1-E: fail-closed pre-commit validation of payload v1.1
     * metadata. Every malformed shape below REJECTS the restore (throws
     * before the wipe) — nothing is silently rooted, dropped or flattened.
     * Diagnostics are typed codes WITHOUT names/values: payload content may
     * be hostile or private, and must never reach logs.
     */
    private fun validateRestoreMetadata(
        journal: io.github.helloadityadev.richyrich.domain.engine.Journal,
        metadata: BackupMetadata,
    ) {
        val accountNames =
            journal.accounts.values
                .map { it.name }
                .toHashSet()

        // Duplicate account names in the payload (ambiguous references).
        if (accountNames.size != journal.accounts.size) {
            throw IllegalArgumentException("restore rejected: duplicate account name in payload")
        }
        // Duplicate payee/tag directory entries.
        if (metadata.payees.size != metadata.payees.toSet().size) {
            throw IllegalArgumentException("restore rejected: duplicate payee name in payload")
        }
        if (metadata.tags.size != metadata.tags.toSet().size) {
            throw IllegalArgumentException("restore rejected: duplicate tag name in payload")
        }

        // Per-account metadata: parent reference, self-parent, merge target.
        metadata.accountMetadata.forEach { (name, m) ->
            if (name !in accountNames) {
                throw IllegalArgumentException(
                    "restore rejected: account metadata references an account absent from the payload",
                )
            }
            m.parentName?.let { parent ->
                if (parent == name) {
                    throw IllegalArgumentException("restore rejected: account is its own parent")
                }
                if (parent !in accountNames) {
                    throw IllegalArgumentException("restore rejected: parent account absent from the payload")
                }
            }
            m.subtype?.takeIf { it.startsWith(MERGE_SUBTYPE_PREFIX) }?.let { marker ->
                val target = marker.removePrefix(MERGE_SUBTYPE_PREFIX)
                if (target.isEmpty() || target == name) {
                    throw IllegalArgumentException("restore rejected: merge marker target is empty or self")
                }
                val targetAccount =
                    journal.accounts.values.firstOrNull { it.name == target }
                        ?: throw IllegalArgumentException(
                            "restore rejected: merge marker target absent from the payload",
                        )
                if (targetAccount.type.name.lowercase() != "income" &&
                    targetAccount.type.name.lowercase() != "expense"
                ) {
                    throw IllegalArgumentException("restore rejected: merge marker target is not a category account")
                }
            }
        }
        // Parent cycles (the insertion loop can only stall on a cycle).
        metadata.accountMetadata.forEach { (start, _) ->
            var cursor: String? = start
            var hops = 0
            while (cursor != null) {
                cursor = metadata.accountMetadata[cursor]?.parentName
                if (cursor == start) {
                    throw IllegalArgumentException("restore rejected: parent hierarchy contains a cycle")
                }
                if (++hops > accountNames.size + 1) break
            }
        }

        // Txn-scoped references: every guid must exist; every payee/tag
        // name must exist in its payload directory.
        val guids = journal.txns.map { it.guid }.toHashSet()
        if (guids.size != journal.txns.size) {
            throw IllegalArgumentException("restore rejected: duplicate transaction guid in payload")
        }
        val payeeDirectory = metadata.payees.toHashSet()
        val tagDirectory = metadata.tags.toHashSet()
        metadata.txnPayees.forEach { (guid, payee) ->
            if (guid !in
                guids
            ) {
                throw IllegalArgumentException(
                    "restore rejected: payee link references an unknown transaction guid",
                )
            }
            if (payee !in
                payeeDirectory
            ) {
                throw IllegalArgumentException(
                    "restore rejected: payee link references a payee absent from the payload directory",
                )
            }
        }
        metadata.txnTags.forEach { (guid, names) ->
            if (guid !in
                guids
            ) {
                throw IllegalArgumentException(
                    "restore rejected: tag assignment references an unknown transaction guid",
                )
            }
            names.forEach { tag ->
                if (tag !in
                    tagDirectory
                ) {
                    throw IllegalArgumentException(
                        "restore rejected: tag assignment references a tag absent from the payload vocabulary",
                    )
                }
            }
        }
        // Journal-side link guids must resolve inside the payload itself.
        journal.txns.forEach { t ->
            t.reverses?.let {
                if (it !in
                    guids
                ) {
                    throw IllegalArgumentException(
                        "restore rejected: reverses link references an unknown transaction guid",
                    )
                }
            }
            t.refunds?.let {
                if (it !in
                    guids
                ) {
                    throw IllegalArgumentException(
                        "restore rejected: refunds link references an unknown transaction guid",
                    )
                }
            }
            t.supersedes?.let {
                if (it !in
                    guids
                ) {
                    throw IllegalArgumentException(
                        "restore rejected: supersedes link references an unknown transaction guid",
                    )
                }
            }
        }

        // Settings: only approved book-scoped prefixes may be restored —
        // a crafted payload must never overwrite device-scoped state
        // (app.*, onboarding.*, lock.*, theme…).
        metadata.settings.forEach { (key, _) ->
            if (!key.startsWith("book.") && !key.startsWith("recurring.v1.")) {
                throw IllegalArgumentException("restore rejected: settings key outside the book-scoped allowlist")
            }
        }

        // Name safety on every carried name (the same rule the live
        // create/rename paths enforce — S-015 P1-D).
        metadata.tags.forEach { requireTypeNameSafe(it, "tag") }
        metadata.payees.forEach { requireTypeNameSafe(it, "payee") }
        metadata.accountMetadata.forEach { (name, _) -> requireTypeNameSafe(name, "account") }
    }

    /**
     * ATOMIC restore with S-014 metadata (payload v1.1): one transaction
     * wipes and rebuilds every table — accounts WITH hierarchy/merge/
     * archive/sort metadata, txns WITH reverses/refunds/supersedes links
     * and payee links, the tag vocabulary and txn_tag joins, book-scoped
     * settings — then rebuilds the FTS index from the final state. Any
     * failure rolls back completely; the existing book is untouched.
     *
     * S-015 P1-E: [validateRestoreMetadata] runs FIRST, inside the same
     * transaction — malformed metadata fails closed BEFORE the wipe, so a
     * rejected restore cannot even transiently touch the current book.
     * The S-014 permissive fallbacks (rooting an unresolvable parent,
     * keeping an untranslatable merge marker, skipping unknown tag/payee
     * references) are REMOVED: validation rejects those shapes up front.
     *
     * Restore order (parents before children; headers before links):
     * currencies → accounts(+metadata) → payees → tags → txn headers →
     * link + payee backfill → txn_tag joins → postings + events →
     * settings → FTS rebuild.
     */
    fun rebuildFromSnapshot(
        journal: io.github.helloadityadev.richyrich.domain.engine.Journal,
        metadata: BackupMetadata,
    ): Boolean =
        try {
            db.transactionWithResult {
                validateRestoreMetadata(journal, metadata)
                wipeAllTables()
                // currencies first (accounts reference them).
                journal.accounts.values.forEach { a ->
                    val currency = Currencies.forCode(a.currency)
                    db.currencyQueries.insertCurrency(
                        code = a.currency,
                        exponent = currency.exponent.toLong(),
                        symbol = currency.symbol,
                        name = currency.name,
                    )
                }
                // accounts + metadata, PARENTS FIRST (self-referencing FK):
                // roots (or GUIDs whose parent is absent — v1 snapshots had
                // no hierarchy) before children.
                val accountsByName = HashMap<String, Long>()
                val metadataByName = metadata.accountMetadata
                val pending = journal.accounts.values.toMutableList()
                var guard = 0
                while (pending.isNotEmpty()) {
                    val progressed =
                        pending.removeAll { a ->
                            val parentName = metadataByName[a.name]?.parentName
                            if (parentName == null || accountsByName.containsKey(parentName)) {
                                val m = metadataByName[a.name]
                                val now = clock()
                                db.accountQueries.insertAccount(
                                    name = a.name,
                                    type = a.type.name.lowercase(),
                                    subtype = m?.subtype,
                                    currency_code = a.currency,
                                    parent_id = parentName?.let { accountsByName[it] },
                                    icon = m?.icon,
                                    color = m?.color,
                                    sort_order = m?.sortOrder ?: 0L,
                                    created_at = now,
                                    updated_at = now,
                                )
                                accountsByName[a.name] = db.accountQueries.lastInsertRowId().executeAsOne()
                                true
                            } else {
                                false
                            }
                        }
                    if (!progressed) {
                        // P1-E: unreachable after validateRestoreMetadata
                        // (every parentName resolves to a payload account
                        // and cycles are rejected) — kept as a fail-closed
                        // guard, never a silent re-rooting.
                        return@transactionWithResult false
                    }
                    if (++guard > 10_000) return@transactionWithResult false
                }
                // archived_at + merge-marker translation AFTER the accounts
                // exist (archive is an UPDATE; the payload's name-form
                // marker resolves against the freshly allocated ids).
                // P1-E: validation guarantees every marker target exists
                // and is a category account, so translation must succeed —
                // an untranslatable marker fails the restore rather than
                // being kept in ambiguous name form.
                metadataByName.forEach { (name, m) ->
                    val id =
                        accountsByName[name]
                            ?: throw IllegalArgumentException("restore failed: account vanished during restore")
                    if (m.archivedAt != null) {
                        db.accountQueries.archiveAccount(m.archivedAt, clock(), id)
                    }
                    if (m.subtype != null) {
                        val marker = translateMergeMarkerFromPayload(m.subtype)
                        if (marker == m.subtype && m.subtype.startsWith(MERGE_SUBTYPE_PREFIX)) {
                            throw IllegalArgumentException("restore failed: merge marker target unresolvable")
                        }
                        db.accountQueries.updateAccountSubtype(marker, clock(), id)
                    }
                }
                // payee directory (before txn payee links).
                val payeeIds = HashMap<String, Long>()
                metadata.payees.forEach { name ->
                    db.payeeQueries.insertPayee(name)
                    payeeIds[name] = db.payeeQueries.lastInsertRowId().executeAsOne()
                }
                // tag vocabulary (before txn_tag joins).
                val tagIds = HashMap<String, Long>()
                metadata.tags.forEach { name ->
                    db.tagQueries.insertTag(name)
                    tagIds[name] = db.tagQueries.lastInsertRowId().executeAsOne()
                }
                // txn headers first (links may be forward references).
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
                val txnIdByGuid =
                    db.txnQueries
                        .selectAllTxnsOrdered()
                        .executeAsList()
                        .associate { it.guid to it.id }
                // link + payee backfill now that every guid has an id.
                // P1-E: validation guarantees every referenced guid and
                // payee name resolves; a miss here is a hard failure,
                // never a silently dropped link (the S-014 defect class).
                journal.txns.forEach { t ->
                    val reversesId =
                        t.reverses?.let {
                            txnIdByGuid[it]
                                ?: throw IllegalArgumentException("restore failed: reverses guid unresolvable")
                        }
                    val refundsId =
                        t.refunds?.let {
                            txnIdByGuid[it]
                                ?: throw IllegalArgumentException("restore failed: refunds guid unresolvable")
                        }
                    val supersedesId =
                        t.supersedes?.let {
                            txnIdByGuid[it]
                                ?: throw IllegalArgumentException("restore failed: supersedes guid unresolvable")
                        }
                    val payeeId =
                        metadata.txnPayees[t.guid]?.let {
                            payeeIds[it]
                                ?: throw IllegalArgumentException("restore failed: payee name unresolvable")
                        }
                    if (reversesId != null || refundsId != null || supersedesId != null || payeeId != null) {
                        db.txnQueries.updateTxnLinks(
                            reverses_txn_id = reversesId,
                            refund_of_txn_id = refundsId,
                            supersedes_txn_id = supersedesId,
                            guid = t.guid,
                        )
                        if (payeeId != null) {
                            db.txnQueries.updateTxnPayee(payeeId, t.guid)
                        }
                    }
                }
                // txn_tag joins — P1-E: validation guarantees every guid and
                // tag name resolves; a miss here is a hard failure, never a
                // silent skip.
                metadata.txnTags.forEach { (guid, names) ->
                    val txnId =
                        txnIdByGuid[guid]
                            ?: throw IllegalArgumentException("restore failed: unknown txn guid in tag metadata")
                    names.forEach { name ->
                        val tagId =
                            tagIds[name]
                                ?: throw IllegalArgumentException("restore failed: unknown tag name in assignment")
                        db.tagQueries.insertTxnTagIfAbsent(txnId, tagId)
                    }
                }
                // postings + regenerated events.
                journal.txns.forEach { t ->
                    val txnId =
                        txnIdByGuid[t.guid]
                            // S-016 security scrub: no payload-derived value
                            // (guids/names) in diagnostics — typed code only.
                            ?: throw IllegalArgumentException("restore failed: unknown txn guid in postings")
                    t.postings.forEachIndexed { index, p ->
                        db.postingQueries.insertPosting(
                            txn_id = txnId,
                            account_id =
                                accountsByName[p.account]
                                    // S-016 security scrub: typed code only.
                                    ?: throw IllegalArgumentException("restore failed: unknown account in posting"),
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
                // book-scoped settings (base currency first for determinism).
                db.settingsQueries.upsertSetting(
                    key = "book.base_currency",
                    value_ = journal.baseCurrency,
                    updated_at = clock(),
                )
                metadata.settings.forEach { (key, value) ->
                    db.settingsQueries.upsertSetting(key, value, clock())
                }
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
                val text = indexTextFor(row.id)
                db.search_indexQueries.insertIndexRow(
                    rowid = row.id,
                    txn_id = row.id.toString(),
                    note = text.first,
                    payee = text.second,
                    category = text.third,
                    tag = text.fourth,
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
        db.postingQueries.restoreWipeGuardOff3()
        db.postingQueries.restoreWipeGuardOff4()
        db.postingQueries.restoreWipeDeleteAll()
        db.postingQueries.restoreWipeGuardOnUpdate()
        db.postingQueries.restoreWipeGuardOnDelete()
        db.txn_eventsQueries.deleteAll()
        db.txnQueries.deleteAll()
        db.tagQueries.deleteAllTxnTags()
        db.tagQueries.deleteAllTags()
        db.payeeQueries.deleteAllPayees()
        db.accountQueries.deleteAll()
        db.currencyQueries.deleteAll()
        db.settingsQueries.deleteAll()
    }

    // -- internals ---------------------------------------------------------------

    // -- S-013: categories (chart-of-accounts accounts, D-012) -----------------

    /** Active income/expense categories of one type (picker + management). */
    fun categoriesByType(
        type: String,
        includeArchived: Boolean = false,
    ): List<Account> =
        if (includeArchived) {
            db.accountQueries.selectAllCategoriesByType(type).executeAsList()
        } else {
            db.accountQueries.selectCategoriesByType(type).executeAsList()
        }

    fun categoryChildren(parentId: Long): List<Account> =
        db.accountQueries.selectChildAccounts(parentId).executeAsList()

    fun accountById(id: Long): Account? = db.accountQueries.selectAccountById(id).executeAsOneOrNull()

    /**
     * Creates an income/expense category or subcategory. Central validation
     * (type, name, uniqueness, parent rules, depth ≤ 2) — the UI only
     * renders what this layer decides.
     */
    fun createCategory(
        name: String,
        type: String,
        parentId: Long?,
        currencyCode: String,
    ): Long {
        val clean = requireTypeNameSafe(name, "category")
        if (type != "income" && type != "expense") {
            throw CategoryRuleError("only income/expense categories are user-manageable")
        }
        db.accountQueries.selectAccountByName(clean).executeAsOneOrNull()?.let {
            throw CategoryRuleError("an account named '$clean' already exists")
        }
        val parent =
            parentId?.let { id ->
                val row =
                    db.accountQueries.selectAccountById(id).executeAsOneOrNull()
                        ?: throw CategoryRuleError("parent category does not exist")
                if (row.type != type) throw CategoryRuleError("a subcategory must match its parent's type")
                if (row.archived_at != null) throw CategoryRuleError("cannot nest under an archived category")
                if (row.parent_id != null) throw CategoryRuleError("categories nest at most two levels")
                row
            }
        val now = clock()
        return db.transactionWithResult {
            db.accountQueries.insertAccount(
                name = clean,
                type = type,
                subtype = null,
                currency_code = currencyCode,
                parent_id = parentId,
                icon = null,
                color = null,
                sort_order = 0,
                created_at = now,
                updated_at = now,
            )
            db.accountQueries.lastInsertRowId().executeAsOne()
        }
    }

    /** Display-name change only — posting/account identity is untouched. */
    fun renameCategory(
        id: Long,
        newName: String,
    ) {
        val clean = requireTypeNameSafe(newName, "category")
        val row =
            db.accountQueries.selectAccountById(id).executeAsOneOrNull()
                ?: throw CategoryRuleError("category does not exist")
        db.accountQueries.selectAccountByName(clean).executeAsOneOrNull()?.let {
            if (it.id != id) throw CategoryRuleError("an account named '$clean' already exists")
        }
        db.accountQueries.renameAccount(clean, clock(), id)
        // The index stores account-name text; refresh it atomically.
        reindexAll()
    }

    /** Archive = unselectable for new entries; history and reports keep it. */
    fun archiveCategory(id: Long) {
        db.accountQueries.selectAccountById(id).executeAsOneOrNull()
            ?: throw CategoryRuleError("category does not exist")
        db.accountQueries.archiveAccount(clock(), clock(), id)
    }

    fun unarchiveCategory(id: Long) {
        db.accountQueries.selectAccountById(id).executeAsOneOrNull()
            ?: throw CategoryRuleError("category does not exist")
        db.accountQueries.unarchiveAccount(clock(), id)
    }

    fun setCategorySortOrder(
        id: Long,
        sortOrder: Long,
    ) {
        db.accountQueries.selectAccountById(id).executeAsOneOrNull()
            ?: throw CategoryRuleError("category does not exist")
        db.accountQueries.updateAccountSortOrder(sortOrder, clock(), id)
    }

    /**
     * Merge = view-level folding (ADR-0004): the source is archived and
     * marked `merged_into:<targetId>` in its free subtype column; the
     * journal is untouched (INV-7). Reports/filters/pickers fold source
     * history onto the target; search hits under either name.
     */
    fun mergeCategory(
        sourceId: Long,
        targetId: Long,
    ) {
        if (sourceId == targetId) throw CategoryRuleError("cannot merge a category into itself")
        val source =
            db.accountQueries.selectAccountById(sourceId).executeAsOneOrNull()
                ?: throw CategoryRuleError("source category does not exist")
        val target =
            db.accountQueries.selectAccountById(targetId).executeAsOneOrNull()
                ?: throw CategoryRuleError("target category does not exist")
        if (source.type !in listOf("income", "expense") || target.type != source.type) {
            throw CategoryRuleError("categories can only merge within the same income/expense type")
        }
        if (target.subtype?.startsWith(MERGE_SUBTYPE_PREFIX) == true) {
            throw CategoryRuleError("the target is itself merged; merge into a live category")
        }
        // A LIVE child under a merged-away parent would be an incoherent
        // picker state; archived children keep their own history untouched.
        if (db.accountQueries.selectActiveChildCount(sourceId).executeAsOne() > 0) {
            throw CategoryRuleError("archive, merge or move the active subcategories first")
        }
        db.accountQueries.markMergedInto(
            "$MERGE_SUBTYPE_PREFIX$targetId",
            clock(),
            clock(),
            sourceId,
        )
        // Index text now folds source→target so search hits under either name.
        reindexAll()
    }

    /** The fold target of a merged-away category, or null when live. */
    fun categoryFoldTarget(accountId: Long): Long? =
        db.accountQueries
            .selectAccountById(accountId)
            .executeAsOneOrNull()
            ?.subtype
            ?.takeIf { it.startsWith(MERGE_SUBTYPE_PREFIX) }
            ?.removePrefix(MERGE_SUBTYPE_PREFIX)
            ?.toLongOrNull()

    /** Recent-first, type-scoped category ids for the entry picker. */
    fun recentCategoryIds(
        type: String,
        limit: Long = 8,
    ): List<Long> =
        db.postingQueries
            .selectRecentCategoryIds(type, limit)
            .executeAsList()
            .map { it.account_id }

    /** Per-category posted totals with merge folding applied at query level. */
    fun categoryTotals(type: String): Map<Long, Long> {
        val totals = mutableMapOf<Long, Long>()
        db.accountQueries.selectAllCategoriesByType(type).executeAsList().forEach { row ->
            val sum =
                db.postingQueries
                    .postingsLedgerForAccount(row.id)
                    .executeAsList()
                    .filter { it.currency_code == baseCurrencyCode() }
                    .sumOf { if (row.type == "income") it.amount_base_minor else -it.amount_base_minor }
            val key = categoryFoldTarget(row.id) ?: row.id
            totals[key] = (totals[key] ?: 0L) + sum
        }
        return totals
    }

    // -- S-013: tags (metadata lenses — never accounts, never balances) --------

    fun allTags(): List<Tag> = db.tagQueries.selectAllTags().executeAsList()

    fun tagsForTxn(txnId: Long): List<Tag> = db.tagQueries.selectTagsForTxn(txnId).executeAsList()

    /** Assigns tags to an EXISTING txn (metadata edit; journal untouched).
     *  Per-row index update: old text == current DB state before the change. */
    fun addTagsToTxn(
        txnId: Long,
        rawNames: List<String>,
    ) {
        if (rawNames.isEmpty()) return
        db.transaction {
            val before = indexTextFor(txnId)
            db.search_indexQueries.deleteIndexRow(
                rowid = txnId,
                txn_id = txnId.toString(),
                note = before.first,
                payee = before.second,
                category = before.third,
                tag = before.fourth,
            )
            linkTags(txnId, rawNames)
            val after = indexTextFor(txnId)
            db.search_indexQueries.insertIndexRow(
                rowid = txnId,
                txn_id = txnId.toString(),
                note = after.first,
                payee = after.second,
                category = after.third,
                tag = after.fourth,
            )
        }
    }

    /** Removes one tag assignment; balances cannot move (no posting path). */
    fun removeTagFromTxn(
        txnId: Long,
        tagId: Long,
    ) {
        db.transaction {
            val before = indexTextFor(txnId)
            db.search_indexQueries.deleteIndexRow(
                rowid = txnId,
                txn_id = txnId.toString(),
                note = before.first,
                payee = before.second,
                category = before.third,
                tag = before.fourth,
            )
            db.tagQueries.deleteTxnTag(txnId, tagId)
            val after = indexTextFor(txnId)
            db.search_indexQueries.insertIndexRow(
                rowid = txnId,
                txn_id = txnId.toString(),
                note = after.first,
                payee = after.second,
                category = after.third,
                tag = after.fourth,
            )
        }
    }

    fun renameTag(
        tagId: Long,
        newName: String,
    ) {
        val clean = requireTypeNameSafe(newName, "tag")
        db.tagQueries.selectTagById(tagId).executeAsOneOrNull()
            ?: throw CategoryRuleError("tag does not exist")
        db.tagQueries
            .selectAllTags()
            .executeAsList()
            .firstOrNull {
                it.name.lowercase() == clean.lowercase() && it.id != tagId
            }?.let { throw CategoryRuleError("a tag named '$clean' already exists") }
        db.tagQueries.renameTag(clean, tagId)
        reindexAll()
    }

    /** Physical delete ONLY for genuinely unused tags — history is safe. */
    fun deleteUnusedTag(tagId: Long) {
        db.tagQueries.selectTagById(tagId).executeAsOneOrNull()
            ?: throw CategoryRuleError("tag does not exist")
        val deleted = db.tagQueries.deleteTagIfUnused(tagId).value
        if (deleted <= 0) throw CategoryRuleError("tag is assigned to transactions; remove the assignments first")
    }

    // -- S-013: payees (minimum capture; the directory stays P1) ---------------

    fun allPayees(): List<Payee> = db.payeeQueries.selectAllPayees().executeAsList()

    fun payeeNameForTxn(txnId: Long): String? =
        db.payeeQueries
            .selectPayeeForTxn(txnId)
            .executeAsOneOrNull()
            ?.name

    /** Public wrapper: full rebuild of the contentless index (rare,
     *  management-time operations — rename/merge/tag rename). */
    fun reindexAll() {
        db.transaction { rebuildSearchIndex() }
    }

    private fun baseCurrencyCode(): String {
        val code = setting("book.base_currency")
        return code ?: "INR"
    }

    private fun normalizeName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ")

    /**
     * S-015 P1-D: the single central validation boundary for tag/category/
     * payee NAME data. Control characters (specifically U+001F UNIT
     * SEPARATOR, the CSV `tags` join separator — but any C0/C1 control) are
     * REJECTED rather than normalized: a name containing the join separator
     * would make the exported `tags` field ambiguous, and silently stripping
     * characters would silently rename the user's tag. Callers surface the
     * typed error to the UI; the restore path validates the whole payload
     * before committing (see `validateRestoreMetadata`).
     */
    private fun requireTypeNameSafe(
        raw: String,
        what: String,
    ): String {
        val clean = normalizeName(raw)
        if (clean.isEmpty()) throw CategoryRuleError("$what name cannot be empty")
        if (clean.any { it.code in 0x00..0x1F || it.code == 0x7F || it.code in 0x80..0x9F }) {
            // No names/log content in the error — the value may be hostile input.
            throw CategoryRuleError("$what name contains a control character (not allowed)")
        }
        return clean
    }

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

        /** ADR-0004: subtype marker carrying the merge fold target. */
        const val MERGE_SUBTYPE_PREFIX = "merged_into:"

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

/** S-013 metadata riding the atomic post transaction (ADR-0004 seam). */
data class PostMetadata(
    val payeeName: String?,
    val tags: List<String>,
)

/** The computed searchable text of one posted txn (single source of truth). */
internal data class ComputedIndexText(
    val first: String,
    val second: String,
    val third: String,
    val fourth: String,
)

/** A category/tag/payee rule the domain layer refuses (plain-language). */
class CategoryRuleError(
    message: String,
) : RepositoryError(message)
