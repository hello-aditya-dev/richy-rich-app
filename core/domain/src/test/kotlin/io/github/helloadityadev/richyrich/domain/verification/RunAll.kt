package io.github.helloadityadev.richyrich.domain.verification

/**
 * The Kotlin counterpart of `scripts/verification/run_all.py`: composes the
 * worked examples and the property tests and produces byte-identical
 * verification output (asserted in [HarnessOutputTest]).
 */
object RunAll {
    /** Runs the complete suite; returns the output text and (pass, fail). */
    fun run(): Pair<String, Pair<Int, Int>> {
        val out = StringBuilder()

        fun printer(line: String) {
            out.appendLine(line)
        }
        printer("== Richy Rich accounting verification (Phase 0.1) ==")
        printer("-- Worked examples E1-E33 (docs/architecture/ACCOUNTING_ENGINE.md) --")
        val j = baseJournal()
        val (wePass, weFail) = WorkedExamples.run(j, ::printer)
        printer("-- Property tests (invariants over randomised journals) --")
        val (ptPass, ptFail) = PropertyTests.run(::printer)
        printer("--")
        printer(
            "RESULT: ${wePass + ptPass} passed, ${weFail + ptFail} failed " +
                "($wePass+$ptPass examples+properties)",
        )
        if (weFail + ptFail > 0) {
            printer("VERIFICATION FAILED")
        } else {
            printer("ALL CHECKS PASSED")
        }
        return out.toString() to (wePass + ptPass to weFail + ptFail)
    }
}
