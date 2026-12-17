package io.github.helloadityadev.richyrich.domain.model

/**
 * One account of the uniform chart of accounts. Every asset/liability account
 * is single-currency (a USD wallet is a separate account from the INR bank);
 * the `FX:` prefix is reserved for the system FX accounts and user categories
 * may never start with it.
 */
data class Account(
    val name: String,
    val type: AccountType,
    val currency: String = "INR",
)
