package io.github.helloadityadev.richyrich.domain.model

/**
 * The five account types of the chart of accounts (ACCOUNTING_ENGINE.md § 2).
 * Categories are accounts (D-012): income/expense categories live in the same
 * chart, so category reports are journal-derived.
 */
enum class AccountType {
    ASSET,
    LIABILITY,
    INCOME,
    EXPENSE,
    EQUITY,
}

/** An account's displayed balance is (debits − credits) when debit-normal. */
val AccountType.isDebitNormal: Boolean
    get() = this == AccountType.ASSET || this == AccountType.EXPENSE
