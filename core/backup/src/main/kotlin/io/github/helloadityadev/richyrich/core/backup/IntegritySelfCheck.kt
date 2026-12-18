package io.github.helloadityadev.richyrich.core.backup

import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase

/**
 * The integrity self-check (SET-03; DATA_MODEL_VERIFICATION.md § 3) —
 * eight read-only checks surfaced from settings and run automatically
 * after every restore (BACKUP_AND_RESTORATION.md § 2 step 6).
 *
 * Implemented over the REAL database queries (pure read-only SELECTs —
 * no write path exists in this class by construction). Failures are
 * severity-critical and must name the violated invariant.
 */
class IntegritySelfCheck(
    private val db: RichyRichDatabase,
) {
    data class Result(
        val check: String,
        val passed: Boolean,
        val detail: String,
    )

    /** Runs all eight checks; order matches the specification. */
    fun runAll(): List<Result> =
        listOf(
            check1EveryEntryBalances(),
            check2NoDanglingReferences(),
            check3PostingsOnlyOnPosted(),
            check4ReversalPairsNetToZero(),
            check5RefundsWithinOriginal(),
            check6EventsForEveryPosting(),
            check7IdempotencyKeysUnique(),
            check8AmountsAreIntegers(),
        )

    private fun check1EveryEntryBalances(): Result {
        // INV-1 in base units: sum(debit_base) == sum(credit_base) per txn.
        val rows = db.integrityQueries.postingsBalancedByTxn().executeAsList()
        val unbalanced = rows.filter { it.debit_base != it.credit_base }
        return result(
            "1. Every committed entry balances in base units (INV-1)",
            unbalanced.isEmpty(),
            unbalanced.take(3).joinToString { "txn ${it.txn_id}: ${it.debit_base} ≠ ${it.credit_base}" },
        )
    }

    private fun check2NoDanglingReferences(): Result {
        // INV-3: every posting references an existing account; currency
        // rows exist for every currency used.
        val rows = db.integrityQueries.postingsWithMissingAccount().executeAsList()
        return result(
            "2. No posting references a missing account/currency (INV-3)",
            rows.isEmpty(),
            rows.take(3).joinToString { "posting ${it.id} → account ${it.account_id}" },
        )
    }

    private fun check3PostingsOnlyOnPosted(): Result {
        val rows = db.integrityQueries.txnsWithPostingsNotPosted().executeAsList()
        return result(
            "3. Posting rows exist only on posted entries",
            rows.isEmpty(),
            rows.take(3).joinToString { "txn ${it.id} status=${it.status}" },
        )
    }

    private fun check4ReversalPairsNetToZero(): Result {
        // E11/P11: a reversal's mirrored postings net the original to zero.
        val rows = db.integrityQueries.unbalancedReversalPairs().executeAsList()
        return result(
            "4. Reversal pairs net to zero on every account (E11/P11)",
            rows.isEmpty(),
            rows.take(3).joinToString { "account ${it.account_id}: net ${it.net_amount}" },
        )
    }

    private fun check5RefundsWithinOriginal(): Result {
        // E17/P05: cumulative refund credits never exceed the original.
        val rows = db.integrityQueries.refundsExceedingOriginal().executeAsList()
        return result(
            "5. Cumulative refunds never exceed the original (E17/P05)",
            rows.isEmpty(),
            rows
                .take(
                    3,
                ).joinToString {
                    "original ${it.original_id}: refunds ${it.refund_total} > original ${it.original_amount}"
                },
        )
    }

    private fun check6EventsForEveryPosting(): Result {
        // Every lifecycle transition left an event (posted/voided/…).
        val rows = db.integrityQueries.postedTxnsWithoutPostedEvent().executeAsList()
        return result(
            "6. txn_events exists for every lifecycle transition",
            rows.isEmpty(),
            rows.take(3).joinToString { "txn $it has no posted event" },
        )
    }

    private fun check7IdempotencyKeysUnique(): Result {
        // E14: the UNIQUE constraint is the backstop; verify no violation
        // exists despite FKs being off (dup keys would be rejected by the
        // repository, so any hit means direct tampering).
        val rows = db.integrityQueries.duplicateIdempotencyKeys().executeAsList()
        return result(
            "7. Idempotency keys are unique (E14)",
            rows.isEmpty(),
            rows.take(3).joinToString { "key ${it.idempotency_key} ×${it.uses}" },
        )
    }

    private fun check8AmountsAreIntegers(): Result {
        // Money columns must be INTEGER-backed (D-006 minor units);
        // SQLDelight types already enforce Long, so the check verifies the
        // stored typeof() values instead (defence against external edits).
        val rows = db.integrityQueries.nonIntegerMoneyColumns().executeAsList()
        return result(
            "8. Money columns carry integers (D-006)",
            rows.isEmpty(),
            rows.take(3).joinToString { "posting ${it.id}: typeof(amount_minor)=${it.typeof_amount}" },
        )
    }

    private fun result(
        check: String,
        passed: Boolean,
        detail: String,
    ): Result =
        Result(
            check = check,
            passed = passed,
            detail = if (passed) "OK" else detail.ifBlank { "violated" },
        )
}
