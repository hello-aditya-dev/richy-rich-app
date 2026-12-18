package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository.PostingRow
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository.TxnRow

/**
 * Transaction detail (S-009 Slice 2): plain-language explanation of one
 * journal transaction — its postings, its links (reversal/refund/
 * supersede), and whether it is already voided. Read-only projection;
 * all writes go through BookService (void-as-linked-reversal).
 */
data class TxnDetail(
    val guid: String,
    val dateLocal: String,
    val txnType: String,
    val status: String,
    val note: String?,
    val voidReason: String?,
    val reversesGuid: String?,
    val refundedOfGuid: String?,
    val supersedesGuid: String?,
    val postings: List<PostingRow>,
    /** GUIDs of transactions that reverse THIS one (usually 0 or 1). */
    val reversedBy: List<String>,
) {
    val isVoided: Boolean get() = reversedBy.isNotEmpty() || status == "voided"

    /** "Cash + ₹1,200 · Food − ₹1,200" style summary of the journal lines. */
    fun plainLanguageSummary(): String =
        postings.joinToString(" · ") { p ->
            val sign = if (p.side == "debit") "+" else "−"
            "$${'$'}{p.accountName} $${'$'}{sign}${'$'}{p.amountMinor}"
        }
}

/**
 * Builds [TxnDetail] projections from the repository's existing row
 * queries — no new schema surface, everything journal-derived.
 */
object TxnDetailBuilder {
    fun forGuid(
        repo: JournalRepository,
        guid: String,
    ): TxnDetail? {
        val txn: TxnRow = repo.postedTxnRows().firstOrNull { it.guid == guid } ?: return null
        val byTxn = repo.postingsByTxn()
        val postings = byTxn[txn.id].orEmpty()
        val reversedBy =
            repo
                .postedTxnRows()
                .filter { it.reversesGuid == guid }
                .map { it.guid }
        return TxnDetail(
            guid = txn.guid,
            dateLocal = txn.dateLocal,
            txnType = txn.txnType,
            status = txn.status,
            note = txn.note,
            voidReason = txn.voidReason,
            reversesGuid = txn.reversesGuid,
            refundedOfGuid = txn.refundsGuid,
            supersedesGuid = txn.supersedesGuid,
            postings = postings,
            reversedBy = reversedBy,
        )
    }
}
