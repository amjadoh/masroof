package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** What the page of commitments adds up, worked out where it can be tested. Invented loans and orders. */
class OwedInPeriodTest {
    private val today = LocalDate.parse("2027-01-04")
    private val until = LocalDate.parse("2027-01-26")
    private val loan = "BANK_SNB:PERSONAL"

    private fun money(value: String) = Money.of(value, Currency.SAR)
    private fun row(key: String, on: String?, amount: String, source: CommitmentDashboardSource, paidBy: String? = null, paid: Boolean = false) =
        CommitmentDashboardRow(key, source, "invented", money(amount), on?.let(LocalDate::parse),
            if (paid) CommitmentPaymentStatus.PAID else CommitmentPaymentStatus.UNPAID).copy(paymentTransactionId = paidBy)
    private fun installment(number: Int, on: String) = row("loan:$loan#$number", on, "1250", CommitmentDashboardSource.LOAN).copy(loanKey = loan)
    private fun glance(vararg rows: CommitmentDashboardRow) = MoneyAtAGlance.from(emptyList(), emptyList(), null, rows.toList(), today, until)

    /** Regression: the sum of two installments stood beside the day and the lateness of the first alone. */
    @Test fun aLoanAsksForEveryInstallmentByTheDayOfTheHeading_andSaysHowManyAreLate() {
        val glance = glance(installment(1, "2026-12-25"), installment(2, "2027-01-25"), installment(3, "2027-02-25"))
        val ask = loanAsk(glance, glance.upcoming, loan, today)
        assertEquals(money("2500"), ask.amount)
        assertEquals(listOf("2026-12-25", "2027-01-25"), ask.installments.map { it.dueDate.toString() })
        assertEquals(1, ask.late)
        assertFalse(ask.insideAccount)
        assertEquals(glance.owedTotal(OwedGroup.LOANS, today), ask.amount)
    }

    /** Regression: an installment counted with an overdrawn account was said again on its loan as one still to come. */
    @Test fun anInstallmentCountedWithAnOverdrawnAccountIsNotAskedForTwice() {
        val account = row("overdraft:BANK_SNB:1001", null, "300", CommitmentDashboardSource.ACCOUNT_OVERDRAFT)
            .copy(accountKey = "BANK_SNB:1001", referenceAsOf = today.minusDays(5))
        val glance = glance(account, installment(1, "2027-01-01"))
        val ask = loanAsk(glance, glance.upcoming.filter { it.source == CommitmentDashboardSource.LOAN }, loan, today)
        assertTrue(ask.insideAccount)
        assertNull(ask.amount)
    }

    @Test fun theInstallmentsLeftCountTheLastSmallerOne() {
        val left = LoanOverview(bank = Bank("BANK_SNB"), loanType = LoanType.PERSONAL, displayLabel = "", remainingBalance = money("2600"), remainingBalanceAsOf = null,
            salaryPeriodPayment = SignedMoneyAmount.of(money("0")), salaryPeriodLabel = null)
        assertEquals(3, left.installmentsLeft(money("1250")))
        assertNull(left.installmentsLeft(null))
        assertNull(left.copy(remainingBalance = null).installmentsLeft(money("1250")))
    }

    /** Regression: an order with a schedule and the owner's own entry for it were two payments in the paid sum. */
    @Test fun aPaymentIsPaidOnce_andTwoInstallmentsOfOneMovementStayTwo() {
        val paid = paidInPeriod(listOf(
            row("schedule:a#1", "2027-01-05", "300", CommitmentDashboardSource.SCHEDULE, "tx-1", paid = true),
            row("user:1:2027-01-05", "2027-01-05", "300", CommitmentDashboardSource.USER, "tx-1", paid = true),
            row("schedule:b#1", "2027-01-02", "100", CommitmentDashboardSource.SCHEDULE, "tx-2", paid = true),
            row("schedule:b#2", "2027-01-03", "100", CommitmentDashboardSource.SCHEDULE, "tx-2", paid = true),
            row("user:2:2027-01-03", "2027-01-03", "50", CommitmentDashboardSource.USER, null, paid = true),
            row("user:3:2027-01-09", "2027-01-09", "70", CommitmentDashboardSource.USER)))
        assertEquals(4, paid.rows.size)
        assertEquals(money("550"), paid.total)
    }
}
