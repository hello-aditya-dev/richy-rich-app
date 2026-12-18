package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow

/**
 * CSV export (S-008 Sprint C, P0; REPORTS_AND_EXPORTS.md - free forever,
 * decision D-010: a user's own records are never hostage). RFC-4180-shaped:
 * one row per posting, UTF-8, header included, escaping and quoting exact.
 * The journal is the source; nothing is fabricated.
 */
object CsvExport {
    private const val HEADER =
        "date,txn_guid,txn_type,account,side,amount_minor,currency,amount_base_minor,running_balance_minor"

    /** Builds the whole book's CSV (posting granularity = the journal truth). */
    fun exportBook(repo: JournalRepository): String {
        val rows: List<LedgerRow> = repo.ledger()
        val sb = StringBuilder(HEADER).append("\r\n")
        rows.forEach { r ->
            sb
                .append(
                    listOf(
                        r.dateLocal,
                        r.txnGuid,
                        r.txnType,
                        r.accountName,
                        r.side,
                        r.amountMinor.toString(),
                        r.currencyCode,
                        r.amountBaseMinor.toString(),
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
}
