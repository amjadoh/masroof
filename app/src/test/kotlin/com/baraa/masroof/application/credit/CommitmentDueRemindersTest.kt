package com.baraa.masroof.application.credit

import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Invented commitments. */
class CommitmentDueRemindersTest {
    private val today = LocalDate.parse("2026-11-10")
    private fun row(key: String, date: LocalDate?, source: CommitmentDashboardSource = CommitmentDashboardSource.USER,
        status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID, amount: String = "250") =
        CommitmentDashboardRow(key, source, "name-$key", Money.of(amount, Currency.SAR), date, status,
            loanKey = if (source == CommitmentDashboardSource.LOAN) "BANK_A:PERSONAL" else null)

    @Test fun remindsInTheThreeDaysBeforeAndOnTheDay() {
        val reminders = CommitmentDueReminders.due(listOf(
            row("in-three", today.plusDays(3)),
            row("loan", today, CommitmentDashboardSource.LOAN, amount = "1291"),
            row("tomorrow", today.plusDays(1)),
            row("far", today.plusDays(4)),
            row("late", today.minusDays(1)),
            row("paid", today, status = CommitmentPaymentStatus.PAID),
            row("undated", null),
            row("zero", today, amount = "0"),
            // Card statements have their own reminder.
            row("card", today.plusDays(1), CommitmentDashboardSource.CREDIT_CARD, amount = "1800"),
        ), today)
        assertEquals(listOf("loan", "tomorrow", "in-three"), reminders.map { it.key.substringBefore(':') })
        assertEquals(listOf(0L, 1L, 3L), reminders.map { it.daysLeft })
        // "Soon" and "on the day" are two reminders for the same commitment; "soon" is one key for all three days.
        val early = CommitmentDueReminders.due(listOf(row("sub", today.plusDays(3))), today).single().key
        val later = CommitmentDueReminders.due(listOf(row("sub", today.plusDays(3))), today.plusDays(2)).single().key
        val day = CommitmentDueReminders.due(listOf(row("sub", today.plusDays(3))), today.plusDays(3)).single().key
        assertEquals(early, later)
        assertTrue(early != day)
    }

    @Test fun theSameDebtFromTwoSourcesOrTwoPeriodsIsRemindedOnce() {
        val loan = row("loan", today.plusDays(1), CommitmentDashboardSource.LOAN, amount = "1291")
        val bill = row("bill", today.plusDays(2), amount = "1291")
        assertEquals(1, CommitmentDueReminders.due(listOf(loan, bill, loan), today).size)
    }
}
