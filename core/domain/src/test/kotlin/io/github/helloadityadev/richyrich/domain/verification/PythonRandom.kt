package io.github.helloadityadev.richyrich.domain.verification

/**
 * Bit-exact port of CPython's `random.Random` (Mersenne Twister MT19937,
 * as used by the planning repository's property tests with a fixed seed).
 *
 * Reproduces: seeding via init_by_array on the 32-bit little-endian words
 * of the absolute seed; `getrandbits(k)` for k ≤ 32 (top k bits of one
 * 32-bit draw); `_randbelow(n)` = getrandbits(bit_length(n)) with rejection;
 * `randint(a, b)` = a + _randbelow(b - a + 1); `choice(seq)`.
 *
 * Verified against Python 3.12 output in PythonRandomParityTest
 * (rng-parity.txt fixture). Test-side only: the production domain never
 * depends on randomness.
 */
class PythonRandom(
    seed: Long,
) {
    private val mt = IntArray(N)
    private var mti = N

    init {
        seedWithArray(seed)
    }

    fun getrandbits(k: Int): Long {
        require(k in 1..32) { "k must be in 1..32 (harness usage)" }
        var r = genrandUint32()
        if (k < 32) r = r ushr (32 - k)
        return r.toLong() and 0xffffffffL
    }

    fun randint(
        a: Long,
        b: Long,
    ): Long {
        require(b >= a) { "empty range for randint($a, $b)" }
        return a + randbelow(b - a + 1)
    }

    fun <T> choice(seq: List<T>): T {
        require(seq.isNotEmpty()) { "choice from empty sequence" }
        return seq[randbelow(seq.size.toLong()).toInt()]
    }

    private fun randbelow(n: Long): Long {
        if (n <= 0) return 0
        val k = bitLength(n)
        var r = getrandbits(k)
        while (r >= n) r = getrandbits(k)
        return r
    }

    private fun bitLength(n: Long): Int = 64 - n.countLeadingZeroBits()

    // -- MT19937 ---------------------------------------------------------------

    private fun initGenrand(s: Int) {
        mt[0] = s
        for (i in 1 until N) {
            mt[i] = 1812433253 * (mt[i - 1] xor (mt[i - 1] ushr 30)) + i
        }
        mti = N
    }

    private fun seedWithArray(seed: Long) {
        // CPython random_seed: key = 32-bit little-endian words of abs(seed)
        val key = ArrayList<Int>()
        var n = kotlin.math.abs(seed)
        if (n == 0L) {
            key.add(0)
        } else {
            while (n > 0L) {
                key.add((n and 0xffffffffL).toInt())
                n = n ushr 32
            }
        }
        initGenrand(19650218)
        var i = 1
        var j = 0
        var k = maxOf(N, key.size)
        while (k > 0) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1664525)) + key[j] + j
            i++
            j++
            if (i >= N) {
                mt[0] = mt[N - 1]
                i = 1
            }
            if (j >= key.size) j = 0
            k--
        }
        k = N - 1
        while (k > 0) {
            mt[i] = (mt[i] xor ((mt[i - 1] xor (mt[i - 1] ushr 30)) * 1566083941)) - i
            i++
            if (i >= N) {
                mt[0] = mt[N - 1]
                i = 1
            }
            k--
        }
        mt[0] = 0x80000000.toInt()
    }

    private fun genrandUint32(): Int {
        if (mti >= N) {
            for (i in 0 until N) {
                val y = (mt[i] and 0x80000000.toInt()) or (mt[(i + 1) % N] and 0x7fffffff)
                mt[i] = mt[(i + 397) % N] xor (y ushr 1)
                if (y and 1 != 0) {
                    mt[i] = mt[i] xor 0x9908b0df.toInt()
                }
            }
            mti = 0
        }
        var y = mt[mti++]
        y = y xor (y ushr 11)
        y = y xor ((y shl 7) and 0x9d2c5680.toInt())
        y = y xor ((y shl 15) and 0xefc60000.toInt())
        y = y xor (y ushr 18)
        return y
    }

    companion object {
        private const val N = 624
    }
}
