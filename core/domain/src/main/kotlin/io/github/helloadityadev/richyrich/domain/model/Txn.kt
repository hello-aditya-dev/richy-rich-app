package io.github.helloadityadev.richyrich.domain.model

/**
 * The entry kinds of the specification. Draft and pending entries carry no
 * postings at all — postings exist only for journal-committed entries, so
 * they cannot affect balances by accident (TRANSACTION_LIFECYCLE.md).
 */
enum class TxnType {
    INCOME,
    EXPENSE,
    TRANSFER,
    ADJUSTMENT,
    REFUND,
    REVERSAL,
}

/**
 * One journal entry (header). The entry plus its postings commit atomically
 * (INV-4); a committed posting is never mutated or deleted (INV-7) —
 * corrections are new linked entries. `reverses` links a void/reversal
 * mirror to the entry it cancels, `refunds` links partial reversals to the
 * original purchase, and `supersedes` links a corrected repost to the entry
 * it replaces.
 */
data class Txn(
    val guid: String,
    val date: String,
    val txnType: TxnType,
    val idempotencyKey: String? = null,
    val status: String = "posted",
    val reverses: String? = null,
    val refunds: String? = null,
    val supersedes: String? = null,
    val voidReason: String? = null,
    val seq: Int = 0,
    val note: String? = null,
    val postings: List<Posting> = emptyList(),
)

/** Audit-trail event appended on every committed post (schema `txn_events`). */
data class JournalEvent(
    val event: String,
    val txn: String,
    val type: TxnType,
    val date: String,
)

/**
 * Snapshot for the backup round-trip (export → import identity, property
 * P09). Mirrors the reference model's JSON export shape.
 */
data class JournalSnapshot(
    val baseCurrency: String,
    val accounts: List<Account>,
    val txns: List<Txn>,
)
