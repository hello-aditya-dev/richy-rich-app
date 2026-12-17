package io.github.helloadityadev.richyrich.domain.engine

import io.github.helloadityadev.richyrich.domain.model.Account
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.AccountType.ASSET
import io.github.helloadityadev.richyrich.domain.model.AccountType.EQUITY
import io.github.helloadityadev.richyrich.domain.model.AccountType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.AccountType.INCOME
import io.github.helloadityadev.richyrich.domain.model.AccountType.LIABILITY
import io.github.helloadityadev.richyrich.domain.model.JournalEvent
import io.github.helloadityadev.richyrich.domain.model.JournalSnapshot
import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import io.github.helloadityadev.richyrich.domain.model.isDebitNormal

/**
 * An append-only double-entry journal with derived balances — the Kotlin
 * port of the planning repository's independent reference model
 * (`scripts/verification/reference_model.py`, task 0.3 of the
 * implementation backlog).
 *
 * Design rules (the "model v2" semantics, verbatim from the reference):
 * 1. Append-only journal. A committed posting is never mutated or deleted.
 *    Corrections are new linked entries (reversal / repost).
 * 2. Balances are the sum of ALL postings in the journal — no status
 *    filter. Voids and corrections remain in the journal; their reversal
 *    entries offset them. "Voided" is a derived display state.
 * 3. Draft/pending entries carry NO postings; postings exist only for
 *    journal-committed entries.
 * 4. Every journal entry balances in base-currency minor units (INV-1).
 * 5. Foreign-currency asset accounts are carried at weighted-average cost;
 *    out-flows release base value at the account's average rate at that
 *    moment; the difference against the transaction-date rate is a
 *    realised FX gain/loss posted explicitly. In-flows enter at the
 *    transaction rate.
 * 6. Refunds are partial reversals: the original expense account is
 *    credited at the ORIGINAL posting's base amount; the destination
 *    account receives the refund at the refund-date rate; any difference is
 *    an explicit FX gain/loss posting.
 * 7. All arithmetic uses integers and exact rational rates — no binary
 *    floating point anywhere.
 *
 * Validation happens fully BEFORE any mutation: a rejection leaves the
 * journal structurally identical (E13/E15 semantics).
 */
@Suppress("LongParameterList") // mirrors the reference model's post() signature 1:1
class Journal(
    val baseCurrency: String = "INR",
) {
    val accounts = LinkedHashMap<String, Account>()
    val txns = mutableListOf<Txn>()
    val byGuid = HashMap<String, Txn>()
    val byKey = HashMap<String, Txn>()

    /** original guid -> reversal guid (a reversal exists exactly once, INV-9). */
    val reversalOf = HashMap<String, String>()
    val events = mutableListOf<JournalEvent>()
    private var seq = 0

    // guid -> canonical payload (the reference model's Txn._payload)
    private val payloads = HashMap<String, String>()

    // -- account management -------------------------------------------------

    fun addAccount(
        name: String,
        type: AccountType,
        currency: String = "INR",
    ): Account {
        if (accounts.containsKey(name)) {
            throw ValidationFailure("duplicate account: $name")
        }
        val account = Account(name, type, currency)
        accounts[name] = account
        return account
    }

    fun require(name: String): Account = accounts[name] ?: throw ValidationFailure("unknown account: $name")

    // -- balance queries (pure, derived) -------------------------------------

    /** Displayed balance in BASE minor units, derived from postings. */
    fun balance(
        account: String,
        asOf: String? = null,
    ): Long {
        require(account)
        var dr = 0L
        var cr = 0L
        for (t in txns) {
            if (asOf != null && t.date > asOf) continue
            for (p in t.postings) {
                if (p.account == account) {
                    if (p.side == Side.DEBIT) dr += p.amountBase else cr += p.amountBase
                }
            }
        }
        return if (accounts.getValue(account).type.isDebitNormal) dr - cr else cr - dr
    }

    /** Balance in the account's own currency (native minor units). */
    fun nativeBalance(name: String): Long {
        val account = require(name)
        var dr = 0L
        var cr = 0L
        for (t in txns) {
            for (p in t.postings) {
                if (p.account == name) {
                    if (p.side == Side.DEBIT) dr += p.amountNative else cr += p.amountNative
                }
            }
        }
        return if (account.type.isDebitNormal) dr - cr else cr - dr
    }

    /** Σ assets − Σ liabilities at book value, in base minor units. */
    fun netWorth(asOf: String? = null): Long {
        var total = 0L
        for ((name, account) in accounts) {
            when (account.type) {
                ASSET -> total += balance(name, asOf)
                LIABILITY -> total -= balance(name, asOf)
                else -> Unit
            }
        }
        return total
    }

    /** A − L − (Q + I − E) must be 0 for the whole journal at any time. */
    fun equityIdentityGap(): Long {
        var a = 0L
        var l = 0L
        var q = 0L
        var i = 0L
        var e = 0L
        for ((name, account) in accounts) {
            val b = balance(name)
            when (account.type) {
                ASSET -> a += b
                LIABILITY -> l += b
                EQUITY -> q += b
                INCOME -> i += b
                EXPENSE -> e += b
            }
        }
        return (a - l) - (q + i - e)
    }

    fun touchesIncomeOrExpense(guid: String): Boolean {
        for (p in byGuid.getValue(guid).postings) {
            val type = accounts.getValue(p.account).type
            if (type == INCOME || type == EXPENSE) return true
        }
        return false
    }

    // -- FX carrying (weighted average cost) ----------------------------------

    /** (native, base) book value of an FX asset account by replay. */
    fun book(account: String): Pair<Long, Long> {
        require(account)
        var native = 0L
        var base = 0L
        for (t in txns) {
            for (p in t.postings) {
                if (p.account != account) continue
                val sign = if (p.side == Side.DEBIT) 1L else -1L
                native += sign * p.amountNative
                base += sign * p.amountBase
            }
        }
        return native to base
    }

    /** Assert every FX-account out-flow released base at average cost. */
    fun checkFxConsistency() {
        for ((name, account) in accounts) {
            if (account.currency == baseCurrency) continue
            if (account.type != ASSET) continue
            var native = 0L
            var base = 0L
            for (t in txns) {
                for (p in t.postings) {
                    if (p.account != name) continue
                    if (p.side == Side.DEBIT) {
                        native += p.amountNative
                        base += p.amountBase
                    } else {
                        if (native <= 0) {
                            throw ConsistencyError("$name: out-flow with non-positive book")
                        }
                        val release =
                            Rational
                                .of(
                                    p.amountNative.toBigInteger() * base.toBigInteger(),
                                    native.toBigInteger(),
                                ).roundHalfUp()
                        if (release != p.amountBase) {
                            throw ConsistencyError(
                                "$name: out-flow base ${p.amountBase} != average-cost release $release",
                            )
                        }
                        native -= p.amountNative
                        base -= p.amountBase
                    }
                    if (native < 0) {
                        throw ConsistencyError("$name: native balance negative during replay")
                    }
                }
            }
        }
    }

    // -- posting (validation gate + atomic commit) -----------------------------

    fun post(
        idempotencyKey: String?,
        date: String,
        txnType: TxnType,
        lines: List<Line>,
        reverses: String? = null,
        refunds: String? = null,
        supersedes: String? = null,
        voidReason: String? = null,
        note: String? = null,
        guid: String? = null,
    ): Txn {
        // Idempotency (E14): same key + same payload -> same result;
        // same key + different payload -> rejection.
        val payload = canonicalPayload(date, txnType, lines)
        if (idempotencyKey != null && byKey.containsKey(idempotencyKey)) {
            val existing = byKey.getValue(idempotencyKey)
            if (payloads[existing.guid] == payload) {
                return existing
            }
            throw DuplicateKey("idempotency key reused with new payload: $idempotencyKey")
        }

        // -- validation gate (E13) -------------------------------------------
        if (lines.isEmpty()) throw ValidationFailure("empty entry")
        val accountsIn = LinkedHashMap<String, Int>()
        for ((account, side, native, currency, base) in lines) {
            require(account)
            if (native <= 0 || base <= 0) {
                throw ValidationFailure("zero or negative amount rejected")
            }
            val accountCurrency = accounts.getValue(account).currency
            if (currency != accountCurrency && currency != baseCurrency) {
                throw ValidationFailure(
                    "posting currency $currency is neither the account's " +
                        "($accountCurrency) nor the base ($baseCurrency)",
                )
            }
            accountsIn[account] = (accountsIn[account] ?: 0) + 1
        }
        var dr = 0L
        var cr = 0L
        for (line in lines) {
            if (line.side == Side.DEBIT) dr += line.amountBase else cr += line.amountBase
        }
        if (dr != cr) throw ValidationFailure("unbalanced: debit $dr != credit $cr")
        if (txnType == TxnType.TRANSFER) {
            if (accountsIn.size < 2) {
                throw ValidationFailure("transfer to the same account rejected")
            }
            for (a in accountsIn.keys) {
                val type = accounts.getValue(a).type
                // Money moves between money-place accounts (assets and
                // liabilities: bank, cash, wallets, cards, loans). The only
                // non-money accounts allowed on a transfer are the reserved
                // FX realisation accounts (FX:*), which absorb basis
                // differences on cross-currency conversions.
                if (type != ASSET && type != LIABILITY && !a.startsWith("FX:")) {
                    throw ValidationFailure(
                        "transfer must only touch asset/liability accounts " +
                            "(plus FX realisation accounts)",
                    )
                }
            }
        }

        // -- link validation ---------------------------------------------------
        if (reverses != null) {
            val target = byGuid[reverses]
            if (target == null || target.status != "posted") {
                throw LinkError("reversal target must be a posted entry")
            }
            if (reversalOf.containsKey(reverses)) {
                throw AlreadyReversed("an entry can be reversed exactly once (no double void)")
            }
        }
        if (refunds != null) {
            val target = byGuid[refunds]
            if (target == null || target.status != "posted") {
                throw LinkError("refund target must be a posted entry")
            }
            if (target.txnType == TxnType.REFUND) {
                throw LinkError("a refund may not itself be refunded here")
            }
            if (target.txnType == TxnType.REVERSAL) {
                throw LinkError("cannot refund a reversal entry")
            }
        }
        if (supersedes != null && !byGuid.containsKey(supersedes)) {
            throw LinkError("supersedes target must exist")
        }

        // -- refund cap (cumulative, base units) -------------------------------
        if (refunds != null) {
            checkRefundCap(byGuid.getValue(refunds), lines)
        }

        // -- atomic commit ------------------------------------------------------
        seq += 1
        val resolvedGuid = guid ?: "t%06d".format(seq)
        val txn =
            Txn(
                guid = resolvedGuid,
                date = date,
                txnType = txnType,
                idempotencyKey = idempotencyKey,
                status = "posted",
                reverses = reverses,
                refunds = refunds,
                supersedes = supersedes,
                voidReason = voidReason,
                seq = seq,
                note = note,
                postings =
                    lines.map {
                        Posting(
                            txn = resolvedGuid,
                            account = it.account,
                            side = it.side,
                            amountNative = it.amountNative,
                            currency = it.currency,
                            amountBase = it.amountBase,
                        )
                    },
            )
        payloads[txn.guid] = payload
        txns.add(txn)
        byGuid[txn.guid] = txn
        if (idempotencyKey != null) {
            byKey[idempotencyKey] = txn
        }
        if (reverses != null) {
            reversalOf[reverses] = txn.guid
        }
        events.add(JournalEvent("posted", txn.guid, txnType, date))
        return txn
    }

    // -- refund cap ----------------------------------------------------------

    /** Total base already refunded against one original, per account. */
    fun refundedBase(
        originalGuid: String,
        account: String,
    ): Long {
        var total = 0L
        for (t in txns) {
            if (t.refunds == originalGuid) {
                for (p in t.postings) {
                    if (p.account == account && p.side == Side.CREDIT) total += p.amountBase
                }
            }
        }
        return total
    }

    /** Refund credits may never exceed the original's base amounts. */
    private fun checkRefundCap(
        original: Txn,
        lines: List<Line>,
    ) {
        for ((account, side, _, _, base) in lines) {
            if (side != Side.CREDIT) continue
            val type = accounts.getValue(account).type
            if (type != EXPENSE && type != INCOME) continue
            val already = refundedBase(original.guid, account)
            var originalBase = 0L
            for (p in original.postings) {
                if (p.account == account) originalBase += p.amountBase
            }
            if (originalBase == 0L) {
                throw RefundExceeded(
                    "refund credits $account, which the original did not touch",
                )
            }
            if (already + base > originalBase) {
                throw RefundExceeded(
                    "refund would exceed refundable amount on $account: " +
                        "${already + base} > $originalBase",
                )
            }
        }
    }

    // -- corrections ------------------------------------------------------------

    /** Append the mirror (counter) entry; the original stays in the journal. */
    fun void(
        originalGuid: String,
        reason: String,
        date: String,
    ): Txn {
        val target = byGuid[originalGuid] ?: throw LinkError("void target not found")
        if (target.txnType == TxnType.REVERSAL) {
            throw LinkError("cannot void a reversal entry")
        }
        val lines =
            target.postings.map {
                Line(
                    account = it.account,
                    side = if (it.side == Side.DEBIT) Side.CREDIT else Side.DEBIT,
                    amountNative = it.amountNative,
                    currency = it.currency,
                    amountBase = it.amountBase,
                )
            }
        return post(
            idempotencyKey = "void:$originalGuid",
            date = date,
            txnType = TxnType.REVERSAL,
            lines = lines,
            reverses = originalGuid,
            voidReason = reason,
        )
    }

    /** Edit = void (mirror) + repost; both linked, audit trail intact. */
    fun correct(
        originalGuid: String,
        newLines: List<Line>,
        date: String,
        reason: String = "correction",
    ): Pair<Txn, Txn> {
        val original = byGuid.getValue(originalGuid)
        val reversal = void(originalGuid, reason, date)
        val repost =
            post(
                idempotencyKey = "edit:$originalGuid:$date",
                date = original.date, // corrected entry keeps the original date
                txnType = original.txnType,
                lines = newLines,
                supersedes = originalGuid,
            )
        return reversal to repost
    }

    // -- FX entry helpers ---------------------------------------------------

    /**
     * (base_release, fx_gain) for taking `nativeOut` out of an FX asset
     * account, where the value consumed is nativeOut × txnRate.
     * base_release follows weighted-average cost; the difference is a
     * realised FX gain (> 0) or loss (< 0), both in base minor units.
     */
    fun fxOutflow(
        account: String,
        nativeOut: Long,
        txnRate: Rational,
    ): Pair<Long, Long> {
        val (n, b) = book(account)
        if (n <= 0 || nativeOut > n) {
            throw ValidationFailure("insufficient FX book for out-flow")
        }
        val release =
            Rational
                .of(nativeOut.toBigInteger() * b.toBigInteger(), n.toBigInteger())
                .roundHalfUp()
        val value = (Rational.of(nativeOut) * txnRate).roundHalfUp()
        return release to (value - release)
    }

    /**
     * Foreign-currency purchase: expense at transaction rate; wallet releases
     * at average cost; explicit realised FX gain/loss.
     */
    fun fxExpense(
        date: String,
        wallet: String,
        expense: String,
        native: Long,
        txnRate: Rational,
        key: String? = null,
    ): Txn {
        val (release, gain) = fxOutflow(wallet, native, txnRate)
        val value = (Rational.of(native) * txnRate).roundHalfUp()
        val lines =
            mutableListOf(
                Line(expense, Side.DEBIT, value, baseCurrency, value),
                Line(wallet, Side.CREDIT, native, accounts.getValue(wallet).currency, release),
            )
        if (gain > 0) {
            lines.add(Line("FX:Realised gain", Side.CREDIT, gain, baseCurrency, gain))
        } else if (gain < 0) {
            lines.add(Line("FX:Realised loss", Side.DEBIT, -gain, baseCurrency, -gain))
        }
        return post(key, date, TxnType.EXPENSE, lines)
    }

    /** Convert FX back into base at `txnRate` (cross-currency transfer). */
    fun fxSell(
        date: String,
        wallet: String,
        destination: String,
        native: Long,
        txnRate: Rational,
        key: String? = null,
    ): Txn {
        val (release, gain) = fxOutflow(wallet, native, txnRate)
        val proceeds = (Rational.of(native) * txnRate).roundHalfUp()
        val lines =
            mutableListOf(
                Line(destination, Side.DEBIT, proceeds, baseCurrency, proceeds),
                Line(wallet, Side.CREDIT, native, accounts.getValue(wallet).currency, release),
            )
        if (gain > 0) {
            lines.add(Line("FX:Realised gain", Side.CREDIT, gain, baseCurrency, gain))
        } else if (gain < 0) {
            lines.add(Line("FX:Realised loss", Side.DEBIT, -gain, baseCurrency, -gain))
        }
        return post(key, date, TxnType.TRANSFER, lines)
    }

    /** Buy foreign currency from a base-currency account at txnRate. */
    fun fxBuy(
        date: String,
        source: String,
        wallet: String,
        native: Long,
        txnRate: Rational,
        key: String? = null,
    ): Txn {
        val baseAmount = (Rational.of(native) * txnRate).roundHalfUp()
        val lines =
            listOf(
                Line(wallet, Side.DEBIT, native, accounts.getValue(wallet).currency, baseAmount),
                Line(source, Side.CREDIT, baseAmount, baseCurrency, baseAmount),
            )
        return post(key, date, TxnType.TRANSFER, lines)
    }

    /**
     * Foreign-currency refund. The refund reverses a FRACTION of the
     * original, measured in the original's out-flow from `wallet` (wallet
     * currency minor units). The original's category accounts are credited
     * at their ORIGINAL base amounts pro-rata; the wallet re-enters the
     * returned money at the refund-date rate; the difference is an explicit
     * FX gain/loss.
     */
    fun fxRefund(
        date: String,
        originalGuid: String,
        wallet: String,
        native: Long,
        refundRate: Rational,
        key: String? = null,
    ): Txn {
        val original = byGuid[originalGuid]
        if (original == null || original.txnType !in listOf(TxnType.EXPENSE, TxnType.INCOME)) {
            throw LinkError("FX refund target must be an expense/income entry")
        }
        var outNative = 0L
        for (p in original.postings) {
            if (p.account == wallet && p.side == Side.CREDIT) outNative += p.amountNative
        }
        if (outNative <= 0) {
            throw LinkError("original did not pay from $wallet")
        }
        if (native > outNative) {
            throw RefundExceeded("refund exceeds original out-flow")
        }
        val fraction = Rational.of(native, outNative)
        val credits = LinkedHashMap<String, Long>()
        for (p in original.postings) {
            val type = accounts.getValue(p.account).type
            if (type != EXPENSE && type != INCOME) continue
            val amt = (Rational.of(p.amountBase.toBigInteger()) * fraction).roundHalfUp()
            credits.merge(p.account, amt) { a, b -> a + b }
        }
        val walletBase = (Rational.of(native) * refundRate).roundHalfUp()
        val lines =
            mutableListOf(
                Line(wallet, Side.DEBIT, native, accounts.getValue(wallet).currency, walletBase),
            )
        for ((account, amt) in credits) {
            lines.add(Line(account, Side.CREDIT, amt, baseCurrency, amt))
        }
        val diff = walletBase - credits.values.sum()
        if (diff > 0) {
            lines.add(Line("FX:Realised gain", Side.CREDIT, diff, baseCurrency, diff))
        } else if (diff < 0) {
            lines.add(Line("FX:Realised loss", Side.DEBIT, -diff, baseCurrency, -diff))
        }
        return post(key, date, TxnType.REFUND, lines, refunds = originalGuid)
    }

    // -- refunds (same currency) ---------------------------------------------

    /**
     * Same-currency refund: credits the original's category accounts at
     * their original base amounts, debits the destination.
     */
    fun refund(
        date: String,
        originalGuid: String,
        destination: String,
        amount: Long,
        key: String? = null,
    ): Txn {
        val original = byGuid[originalGuid]
        if (original == null || original.txnType !in listOf(TxnType.EXPENSE, TxnType.INCOME)) {
            throw LinkError("refund target must be an expense/income entry")
        }
        var total = 0L
        for (p in original.postings) {
            val type = accounts.getValue(p.account).type
            if (type == EXPENSE || type == INCOME) total += p.amountNative
        }
        if (amount > total) {
            throw RefundExceeded("refund exceeds original amount")
        }
        // pro-rata native allocation and exact original-rate base allocation
        val alloc = LinkedHashMap<String, Long>()
        val allocBase = LinkedHashMap<String, Long>()
        for (p in original.postings) {
            val type = accounts.getValue(p.account).type
            if (type != EXPENSE && type != INCOME) continue
            val totalBig = total.toBigInteger()
            val share =
                Rational
                    .of(
                        amount.toBigInteger() * p.amountNative.toBigInteger(),
                        totalBig,
                    ).roundHalfUp()
            alloc.merge(p.account, share) { a, b -> a + b }
            allocBase.merge(
                p.account,
                Rational
                    .of(p.amountBase.toBigInteger() * amount.toBigInteger(), totalBig)
                    .roundHalfUp(),
            ) { a, b -> a + b }
        }
        val lines =
            mutableListOf(
                Line(destination, Side.DEBIT, amount, accounts.getValue(destination).currency, amount),
            )
        for ((account, nativeShare) in alloc) {
            lines.add(
                Line(
                    account,
                    Side.CREDIT,
                    nativeShare,
                    accounts.getValue(account).currency,
                    allocBase.getValue(account),
                ),
            )
        }
        return post(key, date, TxnType.REFUND, lines, refunds = originalGuid)
    }

    // -- derived display states ----------------------------------------------

    /** Display state: an entry with an active reversal reads as voided. */
    fun isVoided(guid: String): Boolean = reversalOf.containsKey(guid)

    fun isCorrected(guid: String): Boolean = txns.any { it.supersedes == guid }

    fun history(): List<Txn> = txns.toList()

    // -- backup round-trip ------------------------------------------------------

    fun export(): JournalSnapshot =
        JournalSnapshot(
            baseCurrency = baseCurrency,
            accounts = accounts.values.toList(),
            txns = txns.toList(),
        )

    // -- internals ---------------------------------------------------------------

    /**
     * Canonical, injective rendering of (date, type, lines) — the idempotency
     * payload. The reference model used `json.dumps(..., sort_keys=True)`;
     * the encoding differs but the contract is identical: same entry ⇔ same
     * string. Field separators are control characters that cannot appear in
     * account names.
     */
    private fun canonicalPayload(
        date: String,
        txnType: TxnType,
        lines: List<Line>,
    ): String {
        val field = '\u0001'
        val lineSep = '\u0002'
        val lineStrings =
            lines.joinToString(lineSep.toString()) {
                listOf(
                    it.account,
                    it.side.name,
                    it.amountNative.toString(),
                    it.currency,
                    it.amountBase.toString(),
                ).joinToString(field.toString())
            }
        return listOf(date, txnType.name, lineStrings).joinToString(field.toString())
    }

    companion object {
        /** Rebuild a journal from a snapshot (import does not restore keys). */
        fun import(snapshot: JournalSnapshot): Journal {
            val journal = Journal(snapshot.baseCurrency)
            for (a in snapshot.accounts) {
                journal.addAccount(a.name, a.type, a.currency)
            }
            for (t in snapshot.txns.sortedBy { it.seq }) {
                journal.txns.add(t)
                journal.byGuid[t.guid] = t
                if (t.reverses != null) {
                    journal.reversalOf[t.reverses] = t.guid
                }
            }
            journal.seq = journal.txns.maxOfOrNull { it.seq } ?: 0
            return journal
        }
    }
}
