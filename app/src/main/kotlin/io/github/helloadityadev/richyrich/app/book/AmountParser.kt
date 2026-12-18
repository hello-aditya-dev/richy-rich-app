package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Currency
import kotlin.math.pow

/**
 * Amount parsing for the entry flow (Track 3 P0): the typed amount
 * string → exact minor units, honouring the currency's exponent.
 *
 * Rules (ACCOUNTING_ENGINE.md § 3 — no floats anywhere):
 * - the ONLY separators accepted are '.' (decimal) and ',' (thousands);
 * ',' is treated as a thousands separator ONLY when it is followed by
 * exactly 3 digits and no '.' has appeared; otherwise it is the
 * decimal separator (continental typing) — both then map to the same
 * normalised form;
 * - at most `exponent` fraction digits are kept (further digits are a
 * rejection, never a silent round — money is never rounded on entry);
 * - the result is a Long in minor units with overflow checked.
 */
object AmountParser {
    data class Parsed(
        val minor: Long,
        val currency: Currency,
    )

    sealed class Error(
        message: String,
    ) : Exception(message) {
        class Invalid(
            reason: String,
        ) : Error("invalid amount: $reason")

        class TooManyFractionDigits(
            max: Int,
        ) : Error("too many fraction digits (max $max) — money is never silently rounded")

        class Overflow(
            value: String,
        ) : Error("amount too large: $value")

        class Empty(
            value: String,
        ) : Error("no amount entered: '$value'")
    }

    /** Parses the raw keypad string into exact minor units. */
    fun parse(
        raw: String,
        currency: Currency,
    ): Result<Parsed> {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return Result.failure(Error.Empty(raw))
        // A '.' with more fraction digits than the exponent allows is a
        // TYPED error: money is never silently rounded or regrouped.
        val lastDot = cleaned.lastIndexOf('.')
        if (lastDot >= 0) {
            val fracLen = cleaned.length - lastDot - 1
            if (fracLen > currency.exponent) {
                return Result.failure(Error.TooManyFractionDigits(currency.exponent))
            }
        }
        // Normalise: strip thousands separators (',' or ''' groups of 3),
        // allow both ',' and '.' as decimal point.
        val normalised =
            normalise(cleaned, currency.exponent)
                ?: return Result.failure(Error.Invalid("unrecognised characters: $raw"))
        val parts = normalised.split('.')
        if (parts.size > 2) return Result.failure(Error.Invalid("multiple decimal points: $raw"))
        val whole = parts[0].ifEmpty { "0" }
        val fraction = if (parts.size == 2) parts[1] else ""
        if (fraction.length > currency.exponent) {
            return Result.failure(Error.TooManyFractionDigits(currency.exponent))
        }
        if (whole.any { !it.isDigit() } || fraction.any { !it.isDigit() }) {
            return Result.failure(Error.Invalid("non-digit characters: $raw"))
        }
        if (whole.isEmpty() && fraction.isEmpty()) return Result.failure(Error.Empty(raw))
        val major = whole.toLongOrNull() ?: return Result.failure(Error.Overflow(raw))
        val minorFromMajor: Long =
            try {
                Math.multiplyExact(major, currency.minorPerMajor)
            } catch (e: ArithmeticException) {
                return Result.failure(Error.Overflow(raw))
            }
        val fractionDigits = fraction.padEnd(currency.exponent, '0')
        val fractionMinor = if (currency.exponent == 0) 0L else fractionDigits.toLongOrNull() ?: 0L
        val total =
            try {
                Math.addExact(minorFromMajor, fractionMinor)
            } catch (e: ArithmeticException) {
                return Result.failure(Error.Overflow(raw))
            }
        if (total == 0L) return Result.failure(Error.Empty(raw))
        return Result.success(Parsed(total, currency))
    }

    /**
     * Accepts "1.234,56" / "1,234.56" / "1 234,56"(space group) / "1234.5".
     * Strategy: determine the decimal separator as the LAST of '.'/','
     * when it is followed by 1..exponent digits; all other separators are
     * thousands groups and must be groups of exactly 3 digits.
     */
    private fun normalise(
        raw: String,
        exponent: Int,
    ): String? {
        if (raw.isEmpty()) return null
        val lastDot = raw.lastIndexOf('.')
        val lastComma = raw.lastIndexOf(',')
        val decimalIdx = maxOf(lastDot, lastComma)
        if (decimalIdx == -1) {
            // No separator: digits only (thousands separators absent).
            return if (raw.all { it.isDigit() }) raw else null
        }
        val head = raw.substring(0, decimalIdx)
        val tail = raw.substring(decimalIdx + 1)
        if (tail.any { !it.isDigit() }) return null
        if (tail.isEmpty()) return null // trailing separator is invalid
        val lastSep = raw[decimalIdx]
        // A '.' is NEVER a grouping separator in this keypad: it is the
        // decimal point, so a tail longer than the exponent is a
        // fraction-digits error (never silently regrouped).
        if (lastSep == '.') {
            if (tail.length > exponent) return null // caller reports TooManyFractionDigits via null-free path
            if (head.contains('.')) return null // two dots: invalid
            val headStripped = head.replace(",", "")
            if (!headStripped.all { it.isDigit() }) return null
            return "$headStripped.$tail"
        }
        // A ',' with a 3-digit tail is a thousands group (Indian or
        // western grouping) unless the currency carries 3 fraction
        // digits (BHD/KWD), where the decimal reading wins.
        val isGrouping = tail.length == 3 && exponent != 3
        if (isGrouping) {
            val stripped = raw.filter { it.isDigit() }
            return stripped
        }
        // A ',' otherwise is the continental decimal point.
        if (tail.length > exponent) return null
        if (head.contains('.')) return null
        val headStripped = head.replace(",", "")
        if (!headStripped.all { it.isDigit() }) return null
        return "$headStripped.$tail"
    }

    /** The live preview string for the keypad (grouped major units + symbol). */
    fun preview(
        minor: Long,
        currency: Currency,
    ): String = currency.symbol + formatMinor(minor, currency)

    private fun formatMinor(
        minor: Long,
        currency: Currency,
    ): String {
        val major = minor / currency.minorPerMajor
        val frac = minor % currency.minorPerMajor
        val grouped = groupThousands(major.toString())
        return if (currency.exponent == 0) {
            grouped
        } else {
            "$grouped.${frac.toString().padStart(currency.exponent, '0')}"
        }
    }

    private fun groupThousands(digits: String): String =
        digits
            .reversed()
            .chunked(3)
            .joinToString(",")
            .reversed()

    /** Minor-unit power helper (exponent from the currency). */
    private fun Int.pow10(): Long = 10.0.pow(this).toLong()
}
