package com.baraa.masroof.application.credit

import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** Invented commitments. */
class CommitmentDueRemindersTest {
    private val today = LocalDate.parse("2026-11-10")
    private fun row(key: String, date: LocalDate?, source: CommitmentDashboardSource = CommitmentDashboardSource.USER,
        status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID, amount: String = "250") =
        CommitmentDashboardRow(key, source, "name-$key", Money.of(amount, Currency.SAR), date, status)

    @Test fun remindsTheDayBeforeAndOnTheDayForEveryKindWithADate() {
        val reminders = CommitmentDueReminders.due(listOf(
            row("sub", today.plusDays(1)),
            row("card", today, CommitmentDashboardSource.CREDIT_CARD),
            row("loan", today.plusDays(1), CommitmentDashboardSource.LOAN),
            row("far", today.plusDays(3)),
            row("late", today.minusDays(1)),
            row("paid", today, status = CommitmentPaymentStatus.PAID),
            row("undated", null, CommitmentDashboardSource.ACCOUNT_OVERDRAFT),
            row("zero", today, amount = "0"),
        ), today)
        assertEquals(listOf("sub", "card", "loan"), reminders.map { it.key.substringBefore(':') })
        assertEquals(listOf(false, true, false), reminders.map { it.today })
        // The eve and the day are two different reminders for the same commitment.
        val eve = CommitmentDueReminders.due(listOf(row("sub", today.plusDays(1))), today).single().key
        val day = CommitmentDueReminders.due(listOf(row("sub", today.plusDays(1))), today.plusDays(1)).single().key
        org.junit.Assert.assertTrue(eve != day)
    }

    @Test fun duplicateRowsFromTwoPeriodsRemindOnce() {
        val rows = listOf(row("sub", today.plusDays(1)), row("sub", today.plusDays(1)))
        assertEquals(1, CommitmentDueReminders.due(rows, today).size)
    }
}
