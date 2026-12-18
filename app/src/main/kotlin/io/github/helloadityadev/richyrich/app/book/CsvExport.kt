package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow

/**
 * CSV export — the explicit S-014 contract (REPORTS_AND_EXPORTS.md: free
 * forever; a user's own records are never hostage). Full contract in
 * docs/features/CSV_EXPORT_CONTRACT.md (app repo).
 *
 * SCHEMA v2 (S-014): one row per POSTING (the journal truth — a split
 * entry contributes one row per line; nothing is aggregated away), with
 * the S-013 metadata attached at txn grain:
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
 *  11  category            the txn's income/expense category NAME if any
 *                          (posting-grain column, txn-grain value: the
 *                          category IS one of the entry's accounts, D-012)
 *  12  payee               txn payee name or empty
 *  13  tags                txn tag names, `; `-joined (a tag can't contain
 *                          the separator: tags are single-line by input
 *                          rule), alphabetical, or empty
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
 * Filtered export: [exportRows] takes the exact row set the caller
 * filtered (the ledger's filter pipeline) — the export equals the view.
 */
object CsvExport {
    const val SCHEMA_VERSION = 2

    private const val HEADER =
        "date,txn_guid,txn_type,status,account,account_type,side,amount_minor,currency," +
            "amount_base_minor,category,payee,tags,note,reverses,running_balance_minor"

    /** The whole book's CSV (posting granularity = the journal truth). */
    fun exportBook(repo: JournalRepository): String {
        val rows: List<LedgerRow> = repo.ledger()
        return exportRows(repo, rows)
    }

    /**
     * The filtered export: exactly the supplied ledger rows (the caller's
     * filtered view), with txn metadata attached. Rows are emitted in the
     * given order; the caller passes the ledger's own ordering.
     */
    fun exportRows(
        repo: JournalRepository,
        rows: List<LedgerRow>,
    ): String {
        // Txn-grain metadata: one lookup per distinct txn (payee, tags,
        // note, reverses, category). Postings of one txn share them.
        val txnIds = rows.map { it.txnDbId }.distinct()
        val meta = HashMap<Long, StringArray>()
        txnIds.forEach { id ->
            val txn = repo.txnRowById(id)
            if (txn != null) {
                val payee = repo.payeeNameForTxn(id) ?: ""
                val tags = repo.tagsForTxn(id).joinToString("; ") { it.name }
                val category =
                    repo.categoryNameForTxn(id) ?: ""
                meta[id] =
                    StringArray(
                        category,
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
            val m = meta[r.txnDbId] ?: StringArray("", "", "", "", "")
            sb
                .append(
                    listOf(
                        r.dateLocal,
                        r.txnGuid,
                        r.txnType,
                        "posted",
                        r.accountName,
                        accountTypes[r.accountId] ?: "",
                        r.side,
                        r.amountMinor.toString(),
                        r.currencyCode,
                        r.amountBaseMinor.toString(),
                        m.category,
                        m.payee,
                        m.tags,
                        m.note,
                        m.reverses,
                        r.runningSigned.toString(),
                    ).joinToString(",") { field(it) },
                ).append("\r\n")
        }
        return sb.toString()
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
        val category: String,
        val payee: String,
        val tags: String,
        val note: String,
        val reverses: String,
    )
}
