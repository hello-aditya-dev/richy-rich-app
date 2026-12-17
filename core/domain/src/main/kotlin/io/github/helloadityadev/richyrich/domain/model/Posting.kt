package io.github.helloadityadev.richyrich.domain.model

/**
 * A posting side. The reference model carried 'debit'/'credit' strings and
 * rejected other values at the gate (E13); a Kotlin enum makes that error
 * class unrepresentable — typed by construction, one less validation rule.
 */
enum class Side {
    DEBIT,
    CREDIT,
}

/**
 * One line of a committed journal entry. Amounts are signed integers in
 * minor units (paise) — never floating point (INV-2: amount > 0 enforced at
 * the gate). `amountBase` is the base-currency equivalent (rounded half-up).
 */
data class Posting(
    val txn: String,
    val account: String,
    val side: Side,
    val amountNative: Long,
    val currency: String,
    val amountBase: Long,
)

/**
 * A draft line supplied to [io.github.helloadityadev.richyrich.domain.engine.Journal.post]:
 * (account, side, native, currency, base) — the five-tuple of the
 * specification's worked examples.
 */
data class Line(
    val account: String,
    val side: Side,
    val amountNative: Long,
    val currency: String,
    val amountBase: Long,
)
