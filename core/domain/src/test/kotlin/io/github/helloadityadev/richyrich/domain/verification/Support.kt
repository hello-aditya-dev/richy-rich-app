package io.github.helloadityadev.richyrich.domain.verification

import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.engine.ModelError
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn

const val PAISE_PER_RUPEE = 100L

/** The failure-message rupee formatter of the Python suite. */
fun rs(paise: Long): String {
    val negative = paise < 0
    val abs = kotlin.math.abs(paise)
    val whole = abs / PAISE_PER_RUPEE
    val part = abs % PAISE_PER_RUPEE
    val grouped =
        whole
            .toString()
            .reversed()
            .chunked(3)
            .joinToString(",")
            .reversed()
    return "${if (negative) "−" else ""}₹$grouped.${"%02d".format(part)}"
}

/** Shorthand posting line. */
fun line(
    account: String,
    side: Side,
    native: Long,
    currency: String = "INR",
    base: Long = native,
): Line = Line(account, side, native, currency, base)

/**
 * A standard account set so net-worth deltas are attributable — identical
 * to `base_journal()` in the Python worked examples.
 */
fun baseJournal(): Journal {
    val j = Journal()
    j.addAccount("Assets:Bank", AccountType.ASSET)
    j.addAccount("Assets:Cash", AccountType.ASSET)
    j.addAccount("Assets:USD Wallet", AccountType.ASSET, "USD")
    j.addAccount("Assets:JPY Wallet", AccountType.ASSET, "JPY")
    j.addAccount("Liabilities:CC", AccountType.LIABILITY)
    j.addAccount("Liabilities:Home Loan", AccountType.LIABILITY)
    j.addAccount("Income:Salary", AccountType.INCOME)
    j.addAccount("Income:Cashback", AccountType.INCOME)
    j.addAccount("Income:Reconciliation", AccountType.INCOME)
    j.addAccount("Expenses:Food", AccountType.EXPENSE)
    j.addAccount("Expenses:Household", AccountType.EXPENSE)
    j.addAccount("Expenses:Transport", AccountType.EXPENSE)
    j.addAccount("Expenses:Interest", AccountType.EXPENSE)
    j.addAccount("Expenses:CC Fees", AccountType.EXPENSE)
    j.addAccount("Expenses:Reconciliation", AccountType.EXPENSE)
    j.addAccount("Equity:Opening Balances", AccountType.EQUITY)
    j.addAccount("FX:Realised gain", AccountType.INCOME)
    j.addAccount("FX:Realised loss", AccountType.EXPENSE)
    j.addAccount("FX:Rounding", AccountType.INCOME)
    return j
}

/** Net-worth delta of applying fn to j. */
fun delta(
    j: Journal,
    fn: () -> Unit,
): Long {
    val before = j.netWorth()
    fn()
    return j.netWorth() - before
}

fun expect(
    cond: Boolean,
    msg: String,
) {
    if (!cond) throw AssertionError(msg)
}

/**
 * The Python suite's `rejects(fn, exc, msg)`: expected rejection class
 * passes; a different ModelError is a wrong-type failure; no rejection at
 * all is a failure; non-model exceptions propagate.
 */
inline fun <reified T : ModelError> rejects(
    msg: String,
    block: () -> Unit,
) {
    try {
        block()
    } catch (e: ModelError) {
        if (T::class.isInstance(e)) return
        throw AssertionError("$msg: raised ${e::class.simpleName}: ${e.message}")
    }
    throw AssertionError("$msg: was NOT rejected")
}

/** Renders history as (guid → [(account, side, amountBase)]) for E15. */
fun journalSnapshot15(j: Journal): List<String> =
    j.history().map { t ->
        "${t.guid}:" + t.postings.joinToString(",") { "${it.account}|${it.side}|${it.amountBase}" }
    }

/** Renders history as (guid → [(account, side, amountNative, amountBase)]) for P08. */
fun journalSnapshotP08(j: Journal): List<String> =
    j.history().map { t ->
        "${t.guid}:" +
            t.postings.joinToString(",") {
                "${it.account}|${it.side}|${it.amountNative}|${it.amountBase}"
            }
    }

/** The (len, net worth) prefix of the Python snapshots. */
fun journalSizeAndNetWorth(j: Journal): Pair<Int, Long> = j.history().size to j.netWorth()

/** Month-keyed Food debit sum, used by E32's period check. */
fun foodDebitsForMonth(
    j: Journal,
    monthPrefix: String,
    unlinkedOnly: Boolean = false,
): Long {
    var sum = 0L
    for (t in j.history()) {
        if (!t.date.startsWith(monthPrefix)) continue
        if (unlinkedOnly && (t.reverses != null || t.supersedes != null)) continue
        for (p in t.postings) {
            if (p.account == "Expenses:Food" && p.side == Side.DEBIT) sum += p.amountBase
        }
    }
    return sum
}

/** April Food signed sum (debit +, credit −), used by E32. */
fun signedFoodSumForMonth(
    j: Journal,
    monthPrefix: String,
): Long {
    var sum = 0L
    for (t in j.history()) {
        if (!t.date.startsWith(monthPrefix)) continue
        for (p in t.postings) {
            if (p.account == "Expenses:Food") {
                sum += if (p.side == Side.DEBIT) p.amountBase else -p.amountBase
            }
        }
    }
    return sum
}

/** Txns in history whose reversal target is the given original. */
fun reversalsOf(
    j: Journal,
    original: String,
): List<Txn> = j.history().filter { it.reverses == original }

/** Txns in history superseding the given original. */
fun successorsOf(
    j: Journal,
    original: String,
): List<Txn> = j.history().filter { it.supersedes == original }
