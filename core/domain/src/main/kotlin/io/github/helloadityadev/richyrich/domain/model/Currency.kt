package io.github.helloadityadev.richyrich.domain.model

/**
 * A currency: ISO-4217-style code plus the exponent that defines its
 * minor unit (10^exponent minor units per major unit — paise for INR,
 * cents for USD, whole yen for JPY, fils for BHD/KWD). The database CHECK
 * constraint admits exponents {0, 2, 3} (DATABASE_SCHEMA.md `currency`).
 *
 * Instances are immutable; the built-in table ([Currencies]) covers the
 * blueprint's launch scope and the exponent test matrix.
 */
class Currency(
    val code: String,
    val exponent: Int,
    val symbol: String,
    val name: String,
    val grouping: Grouping = Grouping.WESTERN,
) {
    init {
        require(code.length == 3 && code.all { it in 'A'..'Z' }) { "currency code must be 3 upper-case letters: $code" }
        require(exponent in intArrayOf(0, 2, 3)) { "exponent must be 0, 2 or 3: $exponent" }
    }

    /** Minor units per major unit, as a safe Long power of ten. */
    val minorPerMajor: Long = POWERS_OF_TEN[exponent]

    enum class Grouping { WESTERN, INDIA }

    override fun equals(other: Any?): Boolean = other is Currency && other.code == code

    override fun hashCode(): Int = code.hashCode()

    override fun toString(): String = code

    companion object {
        private val POWERS_OF_TEN = longArrayOf(1L, 10L, 100L, 1_000L)
    }
}

/**
 * The launch currency set (per-currency exponent is the money-formatting
 * truth; rates are a separate concern — `exchange_rate` register).
 */
object Currencies {
    val INR = Currency("INR", 2, "₹", "Indian Rupee", Currency.Grouping.INDIA)
    val USD = Currency("USD", 2, "$", "US Dollar")
    val EUR = Currency("EUR", 2, "€", "Euro")
    val GBP = Currency("GBP", 2, "£", "Pound Sterling")
    val JPY = Currency("JPY", 0, "¥", "Japanese Yen")
    val BHD = Currency("BHD", 3, "BD", "Bahraini Dinar")
    val KWD = Currency("KWD", 3, "KD", "Kuwaiti Dinar")

    private val byCode: Map<String, Currency> =
        listOf(INR, USD, EUR, GBP, JPY, BHD, KWD)
            .associateBy { it.code }

    fun forCode(code: String): Currency = byCode[code] ?: throw IllegalArgumentException("unknown currency code: $code")

    val all: List<Currency> get() = byCode.values.toList()
}
