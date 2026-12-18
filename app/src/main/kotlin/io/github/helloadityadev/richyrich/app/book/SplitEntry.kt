package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate

/**
 * Split transactions (S-009 Slice 1): one payment amount spread across
 * multiple categories/accounts. The DOMAIN layer enforces the exact-sum
 * invariant — the split lines must sum to the total in MINOR units with
 * zero drift; the UI merely displays the remainder. Multi-line posting
 * is already first-class in the journal (balanced Txn), so a split is
 * an ordinary multi-posting transaction: source account credited the
 * full total, each split line debited its exact amount.
 */
object SplitEntry {
    data class Line(
        val account: String,
        val amountMinor: Long,
        val note: String? = null,
    )

    data class Draft(
        val type: TxnType,
        val totalMinor: Long,
        val currency: String,
        /** expense: the paying account; income: the receiving account. */
        val primaryAccount: String,
        val lines: List<Line>,
        val date: LocalDate = LocalDate.now(),
        val note: String? = null,
    )

    sealed class Error(
        message: String,
    ) : Exception(message) {
        class EmptySplit : Error("a split needs at least one line")

        class ZeroLine(
            val account: String,
        ) : Exception("line amount must be positive: $account")

        class SumMismatch(
            val total: Long,
            val actual: Long,
        ) : Exception(
                "split lines must sum to the total exactly: total $total, lines $actual",
            )
    }

    /** Remaining amount not yet allocated (UI display value). */
    fun unallocatedMinor(draft: Draft): Long = draft.totalMinor - draft.lines.sumOf { it.amountMinor }

    /** Validates: non-empty lines, every amount > 0, exact sum. */
    fun validate(draft: Draft) {
        if (draft.lines.isEmpty()) throw Error.EmptySplit()
        draft.lines.forEach { l ->
            if (l.amountMinor <= 0L) throw Error.ZeroLine(l.account)
        }
        val sum = draft.lines.sumOf { it.amountMinor }
        if (sum != draft.totalMinor) throw Error.SumMismatch(draft.totalMinor, sum)
    }

    /**
     * Builds the journal transaction for a validated split draft:
     * expense → debit each split line, credit the paying account once
     * for the total; income → debit the receiving account once for the
     * total, credit each source line. Balanced by construction.
     */
    fun toTxn(
        draft: Draft,
        idemKey: String,
    ): Txn {
        validate(draft)
        val postings =
            when (draft.type) {
                TxnType.EXPENSE -> {
                    draft.lines.map { l ->
                        Posting("", l.account, Side.DEBIT, l.amountMinor, draft.currency, l.amountMinor)
                    } +
                        Posting(
                            "",
                            draft.primaryAccount,
                            Side.CREDIT,
                            draft.totalMinor,
                            draft.currency,
                            draft.totalMinor,
                        )
                }

                TxnType.INCOME -> {
                    listOf(
                        Posting(
                            "",
                            draft.primaryAccount,
                            Side.DEBIT,
                            draft.totalMinor,
                            draft.currency,
                            draft.totalMinor,
                        ),
                    ) +
                        draft.lines.map { l ->
                            Posting("", l.account, Side.CREDIT, l.amountMinor, draft.currency, l.amountMinor)
                        }
                }

                else -> {
                    throw IllegalArgumentException("splits support income and expense, not ${draft.type}")
                }
            }
        return Txn(
            guid = "rr-" + java.util.UUID.randomUUID(),
            date = draft.date.toString(),
            txnType = draft.type,
            idempotencyKey = idemKey,
            note = draft.note ?: draft.lines.mapNotNull { it.note }.firstOrNull(),
            postings = postings,
        )
    }

    /** Deterministic idempotency: same split draft → same key (E14 replay). */
    fun idemKey(draft: Draft): String =
        "split:${draft.type}:${draft.date}:${draft.primaryAccount}:" +
            "${draft.totalMinor}:${draft.lines.joinToString("|") { "${it.account}:${it.amountMinor}" }}"
}
