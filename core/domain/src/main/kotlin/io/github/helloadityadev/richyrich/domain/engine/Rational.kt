package io.github.helloadityadev.richyrich.domain.engine

import java.math.BigInteger

/**
 * Exact rational arithmetic (the Kotlin counterpart of Python's
 * `fractions.Fraction`) — no binary floating point anywhere in the money
 * path (ACCOUNTING_ENGINE.md § 3). Rates are exact rationals; every
 * base-currency conversion rounds half-up once, at the final posting.
 */
class Rational private constructor(
    val numerator: BigInteger,
    val denominator: BigInteger,
) : Comparable<Rational> {
    companion object {
        val ZERO: Rational = Rational(BigInteger.ZERO, BigInteger.ONE)
        val ONE: Rational = Rational(BigInteger.ONE, BigInteger.ONE)

        /** Builds a reduced rational with a strictly positive denominator. */
        fun of(
            numerator: Long,
            denominator: Long = 1L,
        ): Rational = of(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator))

        fun of(
            numerator: BigInteger,
            denominator: BigInteger = BigInteger.ONE,
        ): Rational {
            require(denominator.signum() != 0) { "zero denominator" }
            val sign = denominator.signum()
            val n = numerator.multiply(BigInteger.valueOf(sign.toLong()))
            val d = denominator.multiply(BigInteger.valueOf(sign.toLong()))
            val g = n.gcd(d)
            val gg = if (g.signum() == 0) BigInteger.ONE else g
            return Rational(n.divide(gg), d.divide(gg))
        }

        /** An exchange rate as an exact rational (num ≥ 0, den ≥ 1). */
        fun rate(
            num: Long,
            den: Long = 1L,
        ): Rational {
            if (den <= 0 || num < 0) {
                throw ValidationFailure("rates must be non-negative with positive denominators")
            }
            return of(num, den)
        }
    }

    operator fun plus(other: Rational): Rational =
        of(
            numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
            denominator.multiply(other.denominator),
        )

    operator fun minus(other: Rational): Rational =
        of(
            numerator.multiply(other.denominator).subtract(other.numerator.multiply(denominator)),
            denominator.multiply(other.denominator),
        )

    operator fun times(other: Rational): Rational =
        of(numerator.multiply(other.numerator), denominator.multiply(other.denominator))

    operator fun div(other: Rational): Rational =
        of(numerator.multiply(other.denominator), denominator.multiply(other.numerator))

    operator fun unaryMinus(): Rational = of(numerator.negate(), denominator)

    override fun compareTo(other: Rational): Int {
        val lhs = numerator.multiply(other.denominator)
        val rhs = other.numerator.multiply(denominator)
        return lhs.compareTo(rhs)
    }

    override fun equals(other: Any?): Boolean =
        other is Rational && numerator == other.numerator && denominator == other.denominator

    override fun hashCode(): Int = 31 * numerator.hashCode() + denominator.hashCode()

    override fun toString(): String = "$numerator/$denominator"

    /**
     * Exact conversion — throws if this rational is not an integer.
     * (Python: `round(Fraction)` on an exact integer.)
     */
    fun toLongExact(): Long {
        val rem = numerator.mod(denominator)
        check(rem.signum() == 0) { "$this is not an integer" }
        return numerator.divide(denominator).toLongChecked("toLongExact")
    }

    /**
     * Exact half-up rounding to an integer:
     * `(2·num + den) // (2·den)` with floor division — identical to the
     * reference model for the non-negative rationals the gate admits.
     */
    fun roundHalfUp(): Long {
        val two = BigInteger.TWO
        val num = numerator.multiply(two).add(denominator)
        val den = denominator.multiply(two)
        return num.floorDiv(den).toLongChecked("roundHalfUp")
    }

    private fun BigInteger.floorDiv(other: BigInteger): BigInteger {
        val q = this.divide(other)
        val r = this.subtract(q.multiply(other))
        return if (r.signum() == 0 || signum() == other.signum()) q else q.subtract(BigInteger.ONE)
    }

    private fun BigInteger.toLongChecked(where: String): Long {
        check(bitLength() <= 63) { "$where overflow: $this" }
        return longValueExact()
    }
}

/** `round_half_up` as a standalone function, mirroring the harness API. */
fun roundHalfUp(x: Rational): Long = x.roundHalfUp()

/** `rate(num, den)` as a standalone function, mirroring the harness API. */
fun rate(
    num: Long,
    den: Long = 1L,
): Rational = Rational.rate(num, den)
