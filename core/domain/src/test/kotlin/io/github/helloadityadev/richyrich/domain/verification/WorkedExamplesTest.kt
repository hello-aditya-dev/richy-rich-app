package io.github.helloadityadev.richyrich.domain.verification

import io.github.helloadityadev.richyrich.domain.engine.Journal
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters

/**
 * E1–E33 as named unit tests (backlog task 0.3: "every example becomes a
 * named unit test"). The examples run sequentially on ONE shared journal —
 * exactly like the Python harness's `run()` — so METHOD ORDER IS LOAD
 * BEARING: e01 must run before e05, which asserts state produced by e01–e04.
 * [MethodSorters.NAME_ASCENDING] with the eNN name prefix guarantees it.
 */
@Suppress("TooManyFunctions") // 34 test methods — one per spec example, not a god class
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WorkedExamplesTest {
    private fun runExample(exactName: String) {
        WorkedExamples.EXAMPLES.first { it.first == exactName }.second(shared)
    }

    @Test fun e01IncomeSalary() = runExample("E1  income ₹10,000 salary to bank")

    @Test fun e02ExpenseCash() = runExample("E2  expense ₹2,000 groceries from cash")

    @Test fun e03TransferInvariant() = runExample("E3  transfer ₹3,000 bank→cash (net-worth invariant)")

    @Test fun e04CreditCardPurchase() = runExample("E4  credit-card purchase ₹1,500 (net worth −1,500)")

    @Test fun e05CcRepayment() = runExample("E5  credit-card repayment ₹1,500 (net-worth neutral)")

    @Test fun e06RefundBeforePayment() = runExample("E6  refund before payment")

    @Test fun e07Split() = runExample("E7  split ₹1,000 = ₹700 + ₹300")

    @Test fun e08OpeningBalance() = runExample("E8  opening balance ₹50,000")

    @Test fun e09Reversal() = runExample("E9  reversal (exact opposite; no double reversal)")

    @Test fun e10Edit() = runExample("E10 edit = void + repost (audit trail kept)")

    @Test fun e11VoidSemantics() = runExample("E11 void stays in the journal (mirror cancels)")

    @Test fun e12FxAverageCost() = runExample("E12 FX weighted-average cost ($ wallet @80/85)")

    @Test fun e13InvalidEntries() = runExample("E13 zero/negative/unbalanced/self-transfer rejected")

    @Test fun e14Duplicate() = runExample("E14 duplicate idempotency key")

    @Test fun e15Atomicity() = runExample("E15 interrupted/rejected write leaves no partial state")

    @Test fun e16PartialRefund() = runExample("E16 partial refund ₹800 of ₹2,000")

    @Test fun e17MultipleRefunds() = runExample("E17 multiple refunds capped at refundable")

    @Test fun e18RefundAfterCardPayment() = runExample("E18 refund after full card repayment (credit balance)")

    @Test fun e19Cashback() = runExample("E19 credit-card cashback as income")

    @Test fun e20CcFeesAndInterest() = runExample("E20 CC fees and interest on the card")

    @Test fun e21LoanDraw() = runExample("E21 loan draw ₹5,00,000 (net-worth neutral)")

    @Test fun e22LoanEmi() = runExample("E22 loan EMI split principal/interest")

    @Test fun e23ExtraPrincipalRepayment() = runExample("E23 extra principal repayment")

    @Test fun e24FxBuyAndSell() = runExample("E24 FX buy two lots, sell at gain (average cost)")

    @Test fun e25FxLoss() = runExample("E25 FX sell at loss (explicit loss posting)")

    @Test fun e26FxPurchaseJpy() = runExample("E26 JPY exponent-0 purchase")

    @Test fun e27FxRefund() = runExample("E27 foreign-currency refund (original-rate reversal)")

    @Test fun e28ReconciliationShortage() = runExample("E28 cash reconciliation shortage")

    @Test fun e29ReconciliationExcess() = runExample("E29 cash reconciliation excess")

    @Test fun e30NegativeBalances() = runExample("E30 negative balances allowed")

    @Test fun e31AccountClosing() = runExample("E31 account closing requires zero balance")

    @Test fun e32DateChangeAcrossPeriods() = runExample("E32 date change across periods = void + repost")

    @Test fun e33RoundingResidual() = runExample("E33 rounding residual posts to FX:Rounding")

    @Test fun zGlobalInvariants() {
        // the global check the Python suite runs after the loop (the 34th
        // example-branch check): accounting equation + INV-1 + FX consistency
        WorkedExamples.globalInvariants(shared)
    }

    companion object {
        /** One shared journal, cumulative across the ordered examples. */
        private val shared: Journal = baseJournal()
    }
}
