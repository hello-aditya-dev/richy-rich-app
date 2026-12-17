package io.github.helloadityadev.richyrich.domain.model

import java.math.BigDecimal
import kotlin.math.abs

/**
 * An amount of money in one currency, as **signed 64-bit integer minor
 * units** (ACCOUNTING_ENGINE.md § 3 — never floating point). ₹1,234.56 is
 * `Money(123456, INR)`; ¥1,234 is `Money(1234, JPY)` (exponent 0).
 *
 * All arithmetic is overflow-checked (belt-and-braces: Int64 paise vastly
 * exceeds personal-finance magnitudes, but a silent wrap would still be a
 * bug). Mixing currencies raises [CurrencyMismatch] — conversion is a
 * deliberate act performed by the FX engine with an explicit rate, never
 * implicit arithmetic here.
 *
 * The verified journal engine keeps its arithmetic in raw minor units
 * (mirroring the reference model exactly); [Money] is the boundary value
 * type used by storage mapping and presentation.
 */
data class Money(
    val minor: Long,
    val currency: Currency,
) {
    val isNegative: Boolean get() = minor < 0

    operator fun plus(other: Money): Money {
        checkSameCurrency(other)
        return Money(Math.addExact(minor, other.minor), currency)
    }

    operator fun minus(other: Money): Money {
        checkSameCurrency(other)
        return Money(Math.subtractExact(minor, other.minor), currency)
    }

    operator fun unaryMinus(): Money = Money(Math.negateExact(minor), currency)

    /** Whole-number multiplication (exact, overflow-checked). */
    operator fun times(factor: Long): Money = Money(Math.multiplyExact(minor, factor), currency)

    /** This amount expressed in the currency's major-unit decimal text. */
    fun toMajorDecimal(): BigDecimal = BigDecimal(minor).movePointLeft(currency.exponent)

    /**
     * Canonical display string: sign, symbol, grouped digits and exactly
     * `exponent` decimals — e.g. `₹12,34,567.89` (INR, lakh grouping),
     * `¥1,234` (JPY, no decimals), `BD 1.234` (BHD, three decimals).
     */
    fun format(): String {
        val negative = minor < 0
        val absMinor = abs(minor)
        val digits = absMinor.toString().padStart(currency.exponent + 1, '0')
        val wholePart: String
        val fractionPart: String
        if (currency.exponent == 0) {
            wholePart = digits
            fractionPart = ""
        } else {
            wholePart = digits.substring(0, digits.length - currency.exponent)
            fractionPart = digits.substring(digits.length - currency.exponent)
        }
        val groupedWhole =
            when (currency.grouping) {
                Currency.Grouping.INDIA -> groupIndian(wholePart)
                Currency.Grouping.WESTERN -> groupFromRight(wholePart, 3)
            }
        val fraction = if (fractionPart.isEmpty()) "" else ".$fractionPart"
        return "${if (negative) "−" else ""}${currency.symbol}$groupedWhole$fraction"
    }

    private fun checkSameCurrency(other: Money) {
        if (other.currency != currency) {
            throw CurrencyMismatch("$currency amount combined with ${other.currency}")
        }
    }

    companion object {
        /** Money of a whole major-unit quantity (e.g. `ofMajor(10, INR)` → ₹10.00). */
        fun ofMajor(
            major: Long,
            currency: Currency,
        ): Money = Money(Math.multiplyExact(major, currency.minorPerMajor), currency)

        /**
         * Money from a major/fraction split (e.g. `of(12, 34, INR)` →
         * ₹12.34). The fraction must fit the currency's exponent.
         */
        fun of(
            major: Long,
            fraction: Long,
            currency: Currency,
        ): Money {
            require(fraction >= 0) { "fraction must be non-negative: $fraction" }
            require(fraction < currency.minorPerMajor) {
                "fraction $fraction exceeds the currency's minor unit (${currency.minorPerMajor})"
            }
            val majorMinor = Math.multiplyExact(major, currency.minorPerMajor)
            val signedFraction = if (major < 0) -fraction else fraction
            return Money(Math.addExact(majorMinor, signedFraction), currency)
        }
    }
}

/** Raised when two different currencies meet in Money arithmetic. */
class CurrencyMismatch(
    message: String,
) : IllegalArgumentException(message)

/** Groups digits from the right in fixed-size chunks: 1234567 → "1,234,567". */
private fun groupFromRight(
    digits: String,
    size: Int,
): String {
    if (digits.length <= size) return digits
    val sb = StringBuilder()
    val firstGroup = digits.length % size
    var i = 0
    if (firstGroup > 0) {
        sb.append(digits, 0, firstGroup)
        i = firstGroup
    }
    while (i < digits.length) {
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(digits, i, i + size)
        i += size
    }
    return sb.toString()
}

/** Indian lakh/crore grouping: the last 3 digits, then pairs: 1234567 → "12,34,567". */
private fun groupIndian(digits: String): String {
    if (digits.length <= 3) return digits
    val last3 = digits.substring(digits.length - 3)
    val rest = digits.substring(0, digits.length - 3)
    return "${groupFromRight(rest, 2)},$last3"
}
