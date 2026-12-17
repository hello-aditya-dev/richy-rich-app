package io.github.helloadityadev.richyrich.domain.engine

/**
 * Typed rejections of the validation gate (E13 — reject, never "fix").
 * Mirrors the reference model's exception hierarchy so the ported suite
 * asserts the same rejection types: [RefundExceeded] IS a
 * [ValidationFailure], [AlreadyReversed] IS a [LinkError]. The repository
 * layer maps these to results at its boundary; the domain raises.
 *
 * The reference model also raises bare `ModelError` from its internal
 * consistency checks (FX replay, recurring run-book); those become
 * [ConsistencyError] here — still a [ModelError] for every catch site.
 */
sealed class ModelError(
    message: String,
) : RuntimeException(message)

open class ValidationFailure(
    message: String,
) : ModelError(message)

class DuplicateKey(
    message: String,
) : ModelError(message)

open class LinkError(
    message: String,
) : ModelError(message)

class AlreadyReversed(
    message: String,
) : LinkError(message)

class RefundExceeded(
    message: String,
) : ValidationFailure(message)

class ConsistencyError(
    message: String,
) : ModelError(message)
