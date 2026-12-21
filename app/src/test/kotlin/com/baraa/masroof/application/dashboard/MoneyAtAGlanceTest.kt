package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Invented banks, accounts and amounts. */
class MoneyAtAGlanceTest {
    private val today = LocalDate.parse("2026-11-10")
    private fun signed(v: String, c: Currency = Currency.SAR) = SignedMoneyAmount(BigDecimal(v).setScale(2), c)
    private fun balance(bank: String, last4: String, opening: String, moved: String, c: Currency = Currency.SAR) =
        AccountBalance(Bank(bank), last4, signed(opening, c), today.minusDays(30), signed(moved, c))
    private fun row(key: String, date: LocalDate?, status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID,
        source: CommitmentDashboardSource = CommitmentDashboardSource.USER, amount: String = "100") =
        CommitmentDashboardRow(key, source, key, Money.of(amount, Currency.SAR), date, status)

    private val monthEnd = LocalDate.parse("2026-11-26")

    @Test fun cashAddsOnlyAccountsAboveZeroAndAnOverdrawnAccountIsOwedOnce() {
        val balances = listOf(balance("BANK_A", "1111", "3000", "0"), balance("BANK_B", "3333", "200", "-1700"),
            balance("BANK_A", "2222", "500", "-120.50"), balance("BANK_C", "4444", "500", "0", Currency.USD))
        val overdraft = CommitmentsOverviewBuilder.buildOverdraftRows(balances, Currency.SAR)
        val glance = MoneyAtAGlance.from(balances, owned = listOf(Bank("BANK_A") to "1111", Bank("BANK_B") to "5555",
            Bank("BANK_D") to "6666"), month = null, commitments = overdraft, today = today, monthEnd = monthEnd)
        // 3000 + 379.50; the -1500 account is not subtracted.
        assertEquals(Money.of("3379.50", Currency.SAR), glance.cashTotal)
        assertEquals(Money.of("0", Currency.SAR), glance.banks.single { it.bank.id == "BANK_B" }.total)
        assertTrue(glance.banks.single { it.bank.id == "BANK_B" }.accounts.single().overdrawn)
        // Below zero is doubtful; a fresh positive reference is not.
        assertTrue(glance.banks.single { it.bank.id == "BANK_B" }.accounts.single().doubtful)
        assertTrue(glance.banks.single { it.bank.id == "BANK_A" }.accounts.none { it.doubtful })
        assertEquals(Money.of("3379.50", Currency.SAR), glance.banks.first().total)
        assertEquals(listOf("5555"), glance.banks.single { it.bank.id == "BANK_B" }.accountsWithoutBalance)
        assertNull(glance.banks.single { it.bank.id == "BANK_C" }.total)
        assertEquals(listOf("6666"), glance.banks.single { it.bank.id == "BANK_D" }.accountsWithoutBalance)
        // The shortfall shows once, as overdue, and is owed this month.
        val owed = glance.upcoming.single()
        assertEquals(DueState.OVERDUE, owed.state)
        assertEquals(Money.of("1500", Currency.SAR), owed.amount)
        assertEquals(Money.of("1500", Currency.SAR), glance.owedThisMonth)
    }

    @Test fun anOldReferenceBalanceIsDoubtful() {
        val old = AccountBalance(Bank("BANK_A"), "1111", signed("900"), today.minusDays(120), signed("0"))
        assertTrue(MoneyAtAGlance.from(listOf(old), emptyList(), null, emptyList(), today, monthEnd).banks.single().accounts.single().doubtful)
    }

    @Test fun cashIsNeverNegativeEvenWhenEveryAccountIs() {
        val glance = MoneyAtAGlance.from(listOf(balance("BANK_A", "1111", "-40", "0")), emptyList(), null, emptyList(), today, monthEnd)
        assertEquals(Money.of("0", Currency.SAR), glance.cashTotal)
    }

    @Test fun upcomingListsOverdueThenNearestWithDaysLeftAndOwedThisMonthStopsAtMonthEnd() {
        val glance = MoneyAtAGlance.from(emptyList(), emptyList(), null, listOf(
            row("paid", today.plusDays(1), CommitmentPaymentStatus.PAID), row("undated", null),
            row("late", today.minusDays(2)), row("next-month", monthEnd.plusDays(3)),
            row("tomorrow", today.plusDays(1), source = CommitmentDashboardSource.CREDIT_CARD, amount = "300")), today, monthEnd)
        assertEquals(listOf("late", "tomorrow", "next-month", "undated"), glance.upcoming.map { it.key })
        assertEquals(1L, glance.nextDue?.daysUntil)
        assertEquals(DueCertainty.CONFIRMED, glance.nextDue?.certainty)
        assertEquals(Money.of("400", Currency.SAR), glance.owedThisMonth)
        assertEquals(listOf("late", "tomorrow", "next-month"), glance.dueWithin(30).map { it.key })
        assertNull(glance.cashTotal)
    }

    @Test fun monthInAndOutLeaveOutOwnTransfersCardRepaymentsAndWalletTopUps() {
        fun m(v: String) = Money.of(v, Currency.SAR)
        val flow = AccountFlow(Currency.SAR, salary = m("15000"), otherIncome = m("100"), externalTransfersIn = m("400"),
            accountRefunds = m("50"), internalTransfersIn = m("3000"), externalTransfersOut = m("1200"), creditCardPayments = m("2500"),
            cashWithdrawals = m("300"), billPayments = m("450"), posPurchases = m("900"), fees = m("10"),
            internalTransfersOut = m("3000"), loan = m("1800"), prepaidCardTopUps = m("700"))
        val month = MoneyAtAGlance.monthFlow(flow, CreditFacilitiesOverview(emptyList(), emptyList(), Currency.SAR))!!
        assertEquals(m("15500"), month.inflow)
        assertEquals(m("4610"), month.outflow)
        assertEquals(BigDecimal("10890.00"), month.net.amount)
    }

    @Test fun unpaidLoanTakesTheSameDayNextMonthAfterItsLastInstallment() {
        val zone = ZoneId.of("Asia/Riyadh")
        val loan = LoanOverview(Bank("BANK_A"), LoanType.PERSONAL, "Loan", Money.of("5000", Currency.SAR), null,
            Money.of("900", Currency.SAR), Instant.parse("2026-09-27T06:00:00Z"), SignedMoneyAmount.zero(Currency.SAR), null)
        val period = FinancialPeriod(LocalDate.parse("2026-10-27"), LocalDate.parse("2026-11-27"))
        assertEquals(LocalDate.parse("2026-10-27"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan, period, zone))
        val later = FinancialPeriod(LocalDate.parse("2027-01-27"), LocalDate.parse("2027-02-27"))
        assertEquals(LocalDate.parse("2027-01-27"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan, later, zone))
        val endOfMonth = loan.copy(latestInstallmentAsOf = Instant.parse("2027-01-31T06:00:00Z"))
        assertEquals(LocalDate.parse("2027-02-28"), CommitmentsOverviewBuilder.nextLoanInstallmentDate(endOfMonth,
            FinancialPeriod(LocalDate.parse("2027-02-01"), LocalDate.parse("2027-03-01")), zone))
        assertNull(CommitmentsOverviewBuilder.nextLoanInstallmentDate(loan.copy(latestInstallmentAsOf = null), period, zone))
    }
}
