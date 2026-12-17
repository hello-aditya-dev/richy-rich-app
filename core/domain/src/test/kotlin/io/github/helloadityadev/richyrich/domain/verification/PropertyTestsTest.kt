package io.github.helloadityadev.richyrich.domain.verification

import org.junit.Test

/** P01–P12 as named unit tests — each with the fixed harness seed. */
class PropertyTestsTest {
    private fun runProperty(exactName: String) {
        PropertyTests.PROPERTY_TESTS.first { it.first == exactName }.second(PythonRandom(PropertyTests.SEED))
    }

    @Test fun p01EveryEntryBalances() = runProperty("P01  INV-1: every entry balances (200 random events)")

    @Test fun p02TransfersPreserveNetWorth() = runProperty("P02  transfers preserve net worth; self-transfer rejected")

    @Test fun p03CcPurchaseAndRepayment() = runProperty("P03  CC purchase −NW / repayment neutral (50 cycles)")

    @Test fun p04ReversalExactOpposite() = runProperty("P04  reversal is the exact opposite; no double void")

    @Test fun p05RefundsCapped() = runProperty("P05  refunds capped at refundable remaining")

    @Test fun p06FxReconciliation() = runProperty("P06  FX average-cost reconciliation; no money lost")

    @Test fun p07Idempotency() = runProperty("P07  idempotency keys never duplicate postings")

    @Test fun p08Atomicity() = runProperty("P08  rejected writes leave the journal identical")

    @Test fun p09BackupRoundTrip() = runProperty("P09  backup export/import round-trip identity")

    @Test fun p10RecurringIdempotency() = runProperty("P10  recurring materialisation once per date")

    @Test fun p11VoidNeverExcludes() = runProperty("P11  voided pairs stay in balances and net to zero")

    @Test fun p12NetWorthIdentity() = runProperty("P12  net worth == equity + income − expenses")
}
