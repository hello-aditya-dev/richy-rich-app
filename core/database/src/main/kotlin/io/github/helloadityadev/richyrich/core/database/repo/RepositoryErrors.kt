package io.github.helloadityadev.richyrich.core.database.repo

/**
 * Typed repository rejections — the persistence boundary never leaks raw
 * SQLite exceptions (CODING_STANDARDS: typed sealed hierarchies).
 */
sealed class RepositoryError(
    message: String,
) : RuntimeException(message)

/** An idempotency key was reused with a DIFFERENT payload (E14 semantics). */
class DuplicateKeyError(
    val key: String,
) : RepositoryError("idempotency key reused with a different payload: $key")

/** A database constraint (UNIQUE/CHECK/FK/trigger) rejected the write. */
class ConstraintViolation(
    detail: String,
) : RepositoryError("database constraint rejected the write: $detail")

/** The entry links (reversal/refund/supersede) to an unknown transaction. */
class UnknownTxnError(
    val guid: String,
) : RepositoryError("no posted transaction with guid $guid")

/** A referenced account does not exist in the chart of accounts. */
class UnknownAccountError(
    val name: String,
) : RepositoryError("unknown account: $name")
