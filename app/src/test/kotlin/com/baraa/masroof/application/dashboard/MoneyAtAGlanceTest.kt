package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        source: CommitmentDashboardSource = CommitmentDashboardSource.USER) =
        CommitmentDashboardRow(key, source, key, Money.of("100", Currency.SAR), date, status)

    @Test fun cashIsSummedPerBankAndAcrossBanksInRiyalsOnly() {
        val glance = MoneyAtAGlance.from(
            balances = listOf(balance("BANK_A", "1111", "1000", "-250.50"), balance("BANK_A", "2222", "300", "0"),
                balance("BANK_B", "3333", "-40", "0"), balance("BANK_C", "4444", "500", "0", Currency.USD)),
            owned = listOf(Bank("BANK_A") to "1111", Bank("BANK_B") to "5555", Bank("BANK_D") to "6666"),
            inflow = Money.of("9000", Currency.SAR), outflow = Money.of("4000", Currency.SAR),
            commitments = emptyList(), today = today)
        assertEquals(signed("1009.50"), glance.cashTotal)
        val a = glance.banks.single { it.bank.id == "BANK_A" }
        assertEquals(signed("1049.50"), a.total)
        assertEquals(listOf("1111", "2222"), a.accounts.map { it.maskedNumber })
        assertEquals(listOf("5555"), glance.banks.single { it.bank.id == "BANK_B" }.accountsWithoutBalance)
        // A foreign account is listed with its bank and never added to riyals.
        assertNull(glance.banks.single { it.bank.id == "BANK_C" }.total)
        assertEquals(listOf("6666"), glance.banks.single { it.bank.id == "BANK_D" }.accountsWithoutBalance)
        assertEquals("BANK_A", glance.banks.first().bank.id)
        assertEquals(Money.of("9000", Currency.SAR), glance.inflow)
    }

    @Test fun upcomingListsUnpaidNearestFirstWithDaysLeft() {
        val glance = MoneyAtAGlance.from(emptyList(), emptyList(), null, null, listOf(
            row("paid", today.plusDays(1), CommitmentPaymentStatus.PAID), row("undated", null),
            row("later", today.plusDays(9)), row("tomorrow", today.plusDays(1), source = CommitmentDashboardSource.CREDIT_CARD)), today)
        assertEquals(listOf("tomorrow", "later", "undated"), glance.upcoming.map { it.key })
        assertEquals(1L, glance.nextDue?.daysUntil)
        assertNull(glance.cashTotal)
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
