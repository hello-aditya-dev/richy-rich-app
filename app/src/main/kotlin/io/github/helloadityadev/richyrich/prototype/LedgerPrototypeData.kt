package io.github.helloadityadev.richyrich.prototype

/**
 * The ledger-scrolling prototype's row model (backlog task 0.2). Immutable
 * and flat on purpose: stable inputs for Compose skipping, precomputed
 * running balance (no scroll-time arithmetic), key = id, single content
 * type so LazyColumn can recycle row layouts.
 */
data class LedgerRow(
    val id: Long,
    val date: String,
    val payee: String,
    val category: String,
    val amountMinor: Long,
    val runningBalanceMinor: Long,
    val isIncome: Boolean,
    val isTransfer: Boolean,
)

/**
 * Deterministic 10k-row generator (seeded LCG — no platform RNG, so every
 * build and every device renders the identical dataset the measurement
 * runs against). The rows mimic the ledger view: dated entries, payees,
 * categories, signed amounts and a running balance.
 */
object LedgerPrototypeData {
    const val ROW_COUNT = 10_000
    private const val OPENING_BALANCE_MINOR = 5_000_00L // ₹5,000.00
    private const val ENTRIES_PER_DAY = 3

    private val PAYEES =
        listOf(
            "Salary — Acme Corp",
            "Groceries — Fresh Mart",
            "Rent",
            "Metro Card",
            "Coffee — Blue Tokai",
            "Electricity — BESCOM",
            "Movie — PVR",
            "Amazon",
            "Zomato",
            "Swiggy",
            "Uber",
            "Pharmacy — Apollo",
            "Gym Membership",
            "Netflix",
            "Spotify",
            "Airtel Postpaid",
            "Interest — HDFC Savings",
            "ATM Withdrawal",
            "Bookstore",
            "Weekend Trip — Fuel",
        )

    private val CATEGORIES =
        listOf(
            "Income:Salary",
            "Income:Interest",
            "Expenses:Food",
            "Expenses:Transport",
            "Expenses:Housing",
            "Expenses:Utilities",
            "Expenses:Entertainment",
            "Expenses:Shopping",
            "Expenses:Health",
            "Expenses:Subscriptions",
            "Expenses:Travel",
            "Transfer:Cash",
        )

    fun generate(count: Int = ROW_COUNT): List<LedgerRow> {
        val rows = ArrayList<LedgerRow>(count)
        var state = 0x4D59576CL // seed
        var balance = OPENING_BALANCE_MINOR
        for (i in 0 until count) {
            state = lcg(state)
            val dayIndex = i / ENTRIES_PER_DAY
            val date = "2026-%02d-%02d".format(1 + (dayIndex / 30) % 12, 1 + dayIndex % 30)
            val roll = (state ushr 8) % 100
            val income = roll < 5
            val transfer = !income && roll < 13
            val amount =
                when {
                    income -> 500_00L + state % 1_500_00L
                    transfer -> 1_000_00L + state % 4_000_00L
                    else -> 40L + state % 9_600L
                }
            val payee = PAYEES[((state ushr 16) % PAYEES.size).toInt()]
            val category =
                when {
                    income -> CATEGORIES[((state ushr 4) % 2).toInt()]
                    transfer -> CATEGORIES[CATEGORIES.size - 1]
                    else -> CATEGORIES[2 + ((state ushr 4) % (CATEGORIES.size - 3)).toInt()]
                }
            if (income) balance += amount
            if (!income && !transfer) balance -= amount
            rows.add(
                LedgerRow(
                    id = i.toLong(),
                    date = date,
                    payee = payee,
                    category = category,
                    amountMinor = if (income) amount else -amount,
                    runningBalanceMinor = balance,
                    isIncome = income,
                    isTransfer = transfer,
                ),
            )
        }
        return rows
    }

    private fun lcg(state: Long): Long = (state * 6364136223846793005L + 1442695040888963407L) and 0x7FFFFFFF

    /** Opening balance of the generated ledger, for test assertions. */
    val openingBalanceMinor: Long get() = OPENING_BALANCE_MINOR
}
