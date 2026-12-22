package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** The same debt seen from two sources is owed once. Invented banks, names and amounts. */
class CommitmentDuesTest {
    private val today = LocalDate.parse("2026-11-12")
    private val monthEnd = LocalDate.parse("2026-11-26")

    private fun row(key: String, source: CommitmentDashboardSource, amount: String, date: LocalDate?,
        status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID, loanKey: String? = null, accountKey: String? = null) =
        CommitmentDashboardRow(key, source, "name-$key", Money.of(amount, Currency.SAR), date, status, loanKey = loanKey, accountKey = accountKey)

    private fun overdraft(bank: String, amount: String, referenceAgeDays: Long = 5) =
        row("overdraft:$bank:1234", CommitmentDashboardSource.ACCOUNT_OVERDRAFT, amount, null, accountKey = "$bank:1234")
            .copy(referenceAsOf = today.minusDays(referenceAgeDays))

    /** Regression: a shortfall worked out from an old balance showed as a confirmed debt and was added to "owed this month". */
    @Test fun aShortfallIsDoubtfulAndIsOwedThisMonthOnlyWhileItsReferenceBalanceIsRecent() {
        val fresh = listOf(overdraft("BANK_A", "800", referenceAgeDays = 30))
        assertEquals(DueCertainty.DOUBTFUL, CommitmentDues.unique(fresh, today).single().certainty)
        assertEquals(Money.of("800", Currency.SAR), owed(fresh))
        val stale = listOf(overdraft("BANK_A", "800", referenceAgeDays = 31))
        // Still listed, still marked doubtful, but not part of what is owed.
        assertEquals(DueCertainty.DOUBTFUL, CommitmentDues.unique(stale, today).single().certainty)
        assertEquals(Money.of("0", Currency.SAR), owed(stale))
        // A stale shortfall never hides the real installment behind it.
        val withLoan = stale + loan("BANK_A", "1291", today.minusDays(1))
        assertEquals(setOf(CommitmentDashboardSource.ACCOUNT_OVERDRAFT, CommitmentDashboardSource.LOAN),
            CommitmentDues.unique(withLoan, today).map { it.source }.toSet())
        assertEquals(Money.of("1291", Currency.SAR), owed(withLoan))
    }

    private fun loan(bank: String, amount: String, date: LocalDate?, status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID) =
        row("loan:$bank:PERSONAL", CommitmentDashboardSource.LOAN, amount, date, status, loanKey = "$bank:PERSONAL")

    private fun owed(rows: List<CommitmentDashboardRow>) =
        MoneyAtAGlance.from(emptyList(), emptyList(), null, rows, today, monthEnd).owedThisMonth

    @Test fun overdrawnAccountAndTheDueInstallmentThatCausedItAreOneDebt() {
        val rows = listOf(overdraft("BANK_A", "800"), loan("BANK_A", "1291", today.minusDays(1)))
        val dues = CommitmentDues.unique(rows, today)
        val single = dues.single()
        assertEquals(CommitmentDashboardSource.ACCOUNT_OVERDRAFT, single.source)
        assertEquals(DueState.OVERDUE, single.state)
        assertEquals("name-loan:BANK_A:PERSONAL", single.causedBy)
        assertEquals(listOf("loan:BANK_A:PERSONAL"), single.mergedKeys)
        assertEquals(Money.of("800", Currency.SAR), owed(rows))
    }

    @Test fun overdrawnAccountAfterTheInstallmentMessageIsTheOnlyDebtLeft() {
        val rows = listOf(overdraft("BANK_A", "800"), loan("BANK_A", "1291", null, CommitmentPaymentStatus.PAID))
        assertEquals("name-loan:BANK_A:PERSONAL", CommitmentDues.unique(rows, today).single().causedBy)
        assertEquals(Money.of("800", Currency.SAR), owed(rows))
    }

    @Test fun anInstallmentDueTodayOrAheadOrUndatedOrOfAnotherBankIsNotTheOverdraft() {
        // Due today keeps its own row so its morning reminder still fires.
        val today1 = listOf(overdraft("BANK_A", "800"), loan("BANK_A", "1291", today))
        assertEquals(2, CommitmentDues.unique(today1, today).size)
        val rows = listOf(overdraft("BANK_A", "800"), loan("BANK_A", "1291", today.plusDays(10)), loan("BANK_B", "900", today))
        assertEquals(3, CommitmentDues.unique(rows, today).size)
        assertEquals(Money.of("2991", Currency.SAR), owed(rows))
        assertEquals(2, CommitmentDues.unique(listOf(overdraft("BANK_A", "800"), loan("BANK_A", "1291", null)), today).size)
    }

    @Test fun aLoanAndACardStatementWithTheSameAmountAreTwoDebts() {
        val rows = listOf(loan("BANK_E", "2150", today.plusDays(2)),
            row("credit:BANK_C:4321", CommitmentDashboardSource.CREDIT_CARD, "2140", today.plusDays(5)))
        assertEquals(2, CommitmentDues.unique(rows, today).size)
        assertEquals(Money.of("4290", Currency.SAR), owed(rows))
    }

    @Test fun thePaidCopyFromThisPeriodNeverHidesTheUnpaidOneFromTheNext() {
        val paid = loan("BANK_A", "1291", null, CommitmentPaymentStatus.PAID)
        val next = loan("BANK_A", "1291", today.plusDays(2))
        assertEquals(Money.of("1291", Currency.SAR), owed(listOf(paid, next)))
    }

    @Test fun payLaterInstallmentTakenFromACardCountsOnlyOnTheCardStatement() {
        val rows = listOf(
            row("user:tabby:1", CommitmentDashboardSource.USER, "250", today.minusDays(3), CommitmentPaymentStatus.PAID),
            row("credit:BANK_C:4321", CommitmentDashboardSource.CREDIT_CARD, "1750", today.plusDays(8)),
        )
        assertEquals(listOf("credit:BANK_C:4321"), CommitmentDues.unique(rows, today).map { it.key })
        assertEquals(Money.of("1750", Currency.SAR), owed(rows))
    }

    @Test fun aRepaidCardStatementIsNotOwedAndTheSameRowFromTwoPeriodsCountsOnce() {
        val repaid = row("credit:BANK_C:4321", CommitmentDashboardSource.CREDIT_CARD, "1750", today.plusDays(8), CommitmentPaymentStatus.PAID)
        assertEquals(Money.of("0", Currency.SAR), owed(listOf(repaid)))
        val due = repaid.copy(status = CommitmentPaymentStatus.UNPAID)
        assertEquals(Money.of("1750", Currency.SAR), owed(listOf(due, due)))
    }

    @Test fun aLoanMessageAndAnotherBanksBillForTheSameInstallmentAreOneDebt() {
        val rows = listOf(
            loan("BANK_E", "1291", today.plusDays(2)),
            row("user:bill-e", CommitmentDashboardSource.USER, "1291.00", today.plusDays(4)),
        )
        val single = CommitmentDues.unique(rows, today).single()
        assertEquals(CommitmentDashboardSource.LOAN, single.source)
        assertEquals(listOf("user:bill-e"), single.mergedKeys)
        assertEquals(Money.of("1291", Currency.SAR), owed(rows))
    }

    @Test fun differentDebtsThatOnlyLookAlikeStaySeparate() {
        val rows = listOf(
            // Same amount, three weeks apart.
            loan("BANK_E", "1291", today.plusDays(1)),
            row("user:far", CommitmentDashboardSource.USER, "1291", today.plusDays(13)),
            // Same amount and day, same source: two subscriptions.
            row("user:sub-1", CommitmentDashboardSource.USER, "49", today.plusDays(3)),
            row("user:sub-2", CommitmentDashboardSource.USER, "49", today.plusDays(3)),
        )
        assertEquals(4, CommitmentDues.unique(rows, today).size)
        assertEquals(Money.of("2680", Currency.SAR), owed(rows))
    }
}
