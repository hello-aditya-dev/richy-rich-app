package io.github.helloadityadev.richyrich.domain.verification

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Backlog task 0.3's verification criterion, verbatim: "The ported suite
 * reproduces `scripts/verification/run_all.py`'s 46/46 output exactly."
 * The golden file was generated from the Python harness itself
 * (scripts/gen_port_fixtures.py in the build sandbox).
 */
class HarnessOutputTest {
    @Test fun reproducesPythonHarnessOutputExactly() {
        val (produced, counts) = RunAll.run()
        println(produced) // the verification evidence, as with the Python harness
        val expected =
            javaClass.classLoader!!
                .getResourceAsStream("expected-harness-output.txt")!!
                .readBytes()
                .decodeToString()
        assertEquals(expected, produced, "the ported suite must reproduce the harness output byte-for-byte")
        assertEquals(46 to 0, counts, "46 checks, zero failures")
    }
}
