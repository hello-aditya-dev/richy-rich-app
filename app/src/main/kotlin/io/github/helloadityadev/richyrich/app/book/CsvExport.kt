package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow

/**
 * CSV export — the explicit S-014/S-015 contract (REPORTS_AND_EXPORTS.md:
 * free forever; a user's own records are never hostage). Full contract in
 * docs/features/CSV_EXPORT_CONTRACT.md (app repo).
 *
 * SCHEMA v3 (S-015): one row per POSTING (the journal truth — a split
 * entry contributes one row per line; nothing is aggregated away), with
 * txn metadata attached at txn grain — EXCEPT `category`, which is now
 * POSTING-GRAIN (the S-014 v2 txn-grain category misstated multi-
 * category splits: one category was repeated on every row, losing the
 * other categories; S-015 P0-A).
 *
 *   1  date                ISO-8601 local date (YYYY-MM-DD)
 *   2  txn_guid            stable transaction identity (links a split's rows)
 *   3  txn_type            income|expense|transfer|adjustment|refund|reversal
 *   4  status              posted
 *   5  account             the posting's account NAME (money place or category)
 *   6  account_type        asset|liability|income|expense|equity
 *   7  side                debit|credit
 *   8  amount_minor        INTEGER minor units of `currency` (> 0; sign is `side`)
 *   9  currency            ISO-4217 code of the posting
 *  10  amount_base_minor   INTEGER minor units of the book's base currency
 *  11  category            POSTING-GRAIN (v3): this row's account name when
 *                          that account is an income/expense account (the
 *                          category IS an account, D-012); EMPTY on
 *                          asset/liability/equity counterpart rows. A split
 *                          therefore carries each line's own category; a
 *                          plain transfer carries none; a single-category
 *                          entry shows it on exactly the category's row.
 *                          Historical merged names are preserved verbatim
 *                          (ADR-0004 — the journal is never rewritten).
 *  12  payee               txn payee name or empty
 *  13  tags                txn tag names as a JSON array of strings
 *                          (S-016: printable, RFC-4180 TEXTDATA-safe,
 *                          unambiguous for any tag value — commas,
 *                          quotes, semicolons, Unicode; round-trips via
 *                          CsvExport.parseTags), alphabetical; empty
 *                          field when the txn has no tags
 *  14  note                txn note or empty
 *  15  reverses            GUID of the txn this entry reverses, or empty
 *  16  running_balance_minor  the account's signed running position after
 *                          this posting in ledger order (debit +, credit −)
 *
 * Rules: UTF-8, no BOM (byte-identical text; consumers that need BOM add
 * it), CRLF line endings + RFC-4180 quoting (a comma, quote or CR/LF in a
 * field wraps the field in quotes; embedded quotes double). Sort order is
 * the ledger order (date_local, txn id, posting sort, posting id) — the
 * same order the ledger UI shows. Amounts are INTEGER minor units; never
 * floats, never locale-formatted (the contract is locale-independent by
 * construction). Empty means "absent" for every nullable text column.
 *
 * S-015 P0-B: [exportBook]/[exportRows] return a [Result] carrying the
 * LOGICAL data-record count (one per posting row) — never derive the
 * count from physical newlines: quoted fields may legally contain CR/LF.
 *
 * Filtered export: [exportRows] takes the exact row set the caller
 * filtered (the ledger's filter pipeline) — the export equals the view.
 */
object CsvExport {
    const val SCHEMA_VERSION = 3

    /**
     * S-016: the `tags` field is a JSON array of tag names
     * (`["food","caf\u00e9"]`), alphabetical. JSON replaced the S-015
     * U+001F join after an RFC-4180 audit: raw control bytes are outside
     * the `TEXTDATA` production (printable ASCII 0x20-0x21, 0x23-0x2B,
     * 0x2D-0x7E only), so strict parsers reject such files and
     * spreadsheet importers mangle the field. The JSON form is fully
     * printable and unambiguous for ANY tag value -- commas, quotes,
     * semicolons and Unicode round-trip exactly through [parseTags],
     * with only ordinary RFC-4180 cell quoting on top. A txn with no
     * tags exports an empty field.
     */
    private val TAGS_JSON_CODEC = kotlinx.serialization.json.Json { encodeDefaults = true }

    /** Serializes (already-sorted) tag names into the JSON array cell value. */
    internal fun tagsToJson(names: List<String>): String =
        kotlinx.serialization.json
            .JsonArray(
                names.map { kotlinx.serialization.json.JsonPrimitive(it) },
            ).toString()

    /** The inverse of [tagsToJson]; a malformed or non-array field yields an empty list. */
    internal fun parseTags(field: String): List<String> =
        runCatching {
            TAGS_JSON_CODEC
                .parseToJsonElement(field)
                .let { el ->
                    (el as? kotlinx.serialization.json.JsonArray)?.mapNotNull {
                        (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { p -> p.isString }?.content
                    }
                }.orEmpty()
        }.getOrDefault(emptyList())

    private const val HEADER =
        "date,txn_guid,txn_type,status,account,account_type,side,amount_minor,currency," +
            "amount_base_minor,category,payee,tags,note,reverses,running_balance_minor"

    /** A finished export: the CSV text and the LOGICAL data-record count. */
    data class Result(
        val csv: String,
        /** Data records (posting rows), EXCLUDING the header — exact, not newline-derived. */
        val dataRowCount: Int,
    )

    /** The whole book's CSV (posting granularity = the journal truth). */
    fun exportBook(repo: JournalRepository): Result {
        val rows: List<LedgerRow> = repo.ledger()
        return exportRows(repo, rows)
    }

    /**
     * The filtered export: exactly the supplied ledger rows (the caller's
     * filtered view), with txn metadata attached. Rows are emitted in the
     * given order; the caller passes the ledger's own ordering. The
     * returned [Result.dataRowCount] equals the supplied row count.
     */
    fun exportRows(
        repo: JournalRepository,
        rows: List<LedgerRow>,
    ): Result {
        // Txn-grain metadata: one lookup per distinct txn (payee, tags,
        // note, reverses). Category is POSTING-grain (v3) and comes from
        // the row's own account class below.
        val txnIds = rows.map { it.txnDbId }.distinct()
        val meta = HashMap<Long, StringArray>()
        txnIds.forEach { id ->
            val txn = repo.txnRowById(id)
            if (txn != null) {
                val payee = repo.payeeNameForTxn(id) ?: ""
                val tags = tagsToJson(repo.tagsForTxn(id).map { it.name }.sorted())
                meta[id] =
                    StringArray(
                        payee,
                        tags,
                        txn.note ?: "",
                        txn.reversesGuid ?: "",
                    )
            }
        }
        val accountTypes = repo.accountTypesById()
        val sb = StringBuilder(HEADER).append("\r\n")
        rows.forEach { r ->
            val m = meta[r.txnDbId] ?: StringArray("", "", "", "")
            // P0-A (v3): the category column carries THIS posting's account
            // name exactly when that account is a category account; money-
            // place counterpart rows leave it empty. Every split category
            // is therefore preserved, each on its own line.
            val accountType = accountTypes[r.accountId] ?: ""
            val category = if (accountType == "income" || accountType == "expense") r.accountName else ""
            sb
                .append(
                    listOf(
                        r.dateLocal,
                        r.txnGuid,
                        r.txnType,
                        "posted",
                        r.accountName,
                        accountType,
                        r.side,
                        r.amountMinor.toString(),
                        r.currencyCode,
                        r.amountBaseMinor.toString(),
                        category,
                        m.payee,
                        m.tags,
                        m.note,
                        m.reverses,
                        r.runningSigned.toString(),
                    ).joinToString(",") { field(it) },
                ).append("\r\n")
        }
        return Result(csv = sb.toString(), dataRowCount = rows.size)
    }

    /** RFC-4180: quote when a comma, quote or CR/LF appears; double quotes inside. */
    private fun field(value: String): String =
        if (value.contains(',') || value.contains('"') || value.contains('\r') || value.contains('\n')) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }

    /** Txn-grain metadata columns attached to every posting of the entry. */
    private data class StringArray(
        val payee: String,
        val tags: String,
        val note: String,
        val reverses: String,
    )
}
