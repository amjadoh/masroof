package com.baraa.masroof.application.credit

import com.baraa.masroof.application.credit.CommitmentPaymentAlerts.Kind
import com.baraa.masroof.application.dashboard.AccountBalance
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Invented commitments and balances. */
class CommitmentPaymentAlertsTest {
    private val today = LocalDate.parse("2026-11-10")

    @Test
    fun fiveDaysBefore_alertsOnlyWhenTheAccountsDoNotCoverIt() {
        val rows = listOf(row("first", today.plusDays(2), amount = "600"), row("second", today.plusDays(5), amount = "600"),
            row("far", today.plusDays(6), amount = "5000"))
        // 1,000 covers the first payment but not both: only the second is short.
        val alerts = CommitmentPaymentAlerts.alerts(rows, listOf(balance("1111", "1000")), today)
        assertEquals(listOf("short:second:${today.plusDays(5)}"), alerts.map { it.key })
        assertEquals(Kind.SHORT_BALANCE, alerts.single().kind)
        assertEquals(0, BigDecimal("1000").compareTo(alerts.single().available!!))
        // Enough money: nothing. An overdrawn account adds nothing and takes nothing away.
        assertTrue(CommitmentPaymentAlerts.alerts(rows, listOf(balance("1111", "1200"), balance("2222", "-300")), today).isEmpty())
        // No known balance: nothing can be said.
        assertTrue(CommitmentPaymentAlerts.alerts(rows, emptyList(), today).isEmpty())
    }

    @Test
    fun aPaymentTiedToAnAccountLooksAtThatAccount() {
        val tied = row("schedule:x#2", today.plusDays(3), CommitmentDashboardSource.SCHEDULE, amount = "850", accountKey = "BANK_A:1111")
        val poor = listOf(balance("1111", "100"), balance("2222", "9000"))
        assertEquals(listOf(Kind.SHORT_BALANCE), CommitmentPaymentAlerts.alerts(listOf(tied), poor, today).map { it.kind })
        assertTrue(CommitmentPaymentAlerts.alerts(listOf(tied), listOf(balance("1111", "850")), today).isEmpty())
        // Its account has no known balance (the bank sends no messages): all accounts are looked at.
        val unknown = tied.copy(accountKey = "BANK_OTHER:7777")
        assertTrue(CommitmentPaymentAlerts.alerts(listOf(unknown), poor, today).isEmpty())
    }

    @Test
    fun severalShortPaymentsAreOneAlertThatSaysWhatIsMissingForAll() {
        val tied = row("schedule:x#1", today.plusDays(4), CommitmentDashboardSource.SCHEDULE, amount = "900", accountKey = "BANK_A:1111")
        val rows = listOf(row("first", today.plusDays(2), amount = "600"), tied, row("last", today.plusDays(5), amount = "100"))
        val alert = CommitmentPaymentAlerts.alerts(rows, listOf(balance("1111", "0"), balance("2222", "500")), today).single()
        assertEquals(listOf("name-first", "name-schedule:x#1", "name-last"), alert.payments.map { it.name })
        assertEquals("1100.00", alert.amount.toPlainString())
        assertEquals("500.00", alert.available!!.toPlainString())
        assertEquals(today.plusDays(2), alert.payBy)
        // Enough in all, not in the accounts the payments are taken from: what those two lack.
        val other = tied.copy(key = "schedule:y#1", accountKey = "BANK_A:3333")
        val split = CommitmentPaymentAlerts.alerts(listOf(tied, other), listOf(balance("1111", "100"), balance("3333", "0"), balance("2222", "9000")), today).single()
        assertEquals("1700.00", split.amount.toPlainString())
        // One is paid: the alert for the rest takes the place of the one on screen.
        val on = CommitmentPaymentAlerts.change(listOf(alert), emptySet(), postNew = true).active
        val next = CommitmentPaymentAlerts.change(CommitmentPaymentAlerts.alerts(rows.drop(1), listOf(balance("1111", "0"), balance("2222", "500")), today), on, postNew = true)
        assertEquals(on, next.cancel)
        assertEquals(1, next.active.size)
    }

    @Test
    fun afterItsDateWithNoDebit_asksWhetherItWasTaken_forTenDays() {
        val rows = listOf(row("yesterday", today.minusDays(1)), row("old", today.minusDays(11)), row("today", today),
            row("paid", today.minusDays(2), status = CommitmentPaymentStatus.PAID),
            // A card statement is paid by its owner, not taken.
            row("card", today.minusDays(1), CommitmentDashboardSource.CREDIT_CARD, amount = "999"))
        val alerts = CommitmentPaymentAlerts.alerts(rows, listOf(balance("1111", "99999")), today)
        assertEquals(listOf("ask:yesterday:${today.minusDays(1)}"), alerts.map { it.key })
        assertEquals(Kind.ASK_TAKEN, alerts.single().kind)
    }

    @Test
    fun theAlertIsShownOnceAndTakenDownWhenTheDebitArrives() {
        val late = row("yesterday", today.minusDays(1))
        val balances = listOf(balance("1111", "99999"))
        val first = CommitmentPaymentAlerts.change(CommitmentPaymentAlerts.alerts(listOf(late), balances, today), emptySet(), postNew = true)
        assertEquals(1, first.post.size)
        assertTrue(first.cancel.isEmpty())
        // The next morning it is already on screen: nothing is posted again.
        val again = CommitmentPaymentAlerts.change(CommitmentPaymentAlerts.alerts(listOf(late), balances, today), first.active, postNew = true)
        assertTrue(again.post.isEmpty() && again.cancel.isEmpty())
        assertEquals(first.active, again.active)
        // The debit message arrives: the row is paid, and the alert goes at once without posting anything new.
        val paid = late.copy(status = CommitmentPaymentStatus.PAID)
        val other = row("new", today.minusDays(1))
        val after = CommitmentPaymentAlerts.change(CommitmentPaymentAlerts.alerts(listOf(paid, other), balances, today), first.active, postNew = false)
        assertEquals(first.active, after.cancel)
        assertTrue(after.post.isEmpty())
        assertTrue(after.active.isEmpty())
    }

    @Test
    fun onlyPaymentsOfCardsOpenTheCards() {
        val card = "credit:BANK_A:4321:$today"
        assertEquals(CommitmentPaymentAlerts.PAGE_CARDS, CommitmentPaymentAlerts.pageOf(listOf(card, "credit:BANK_A:4321#$today:$today")))
        assertEquals(CommitmentPaymentAlerts.PAGE_OWED, CommitmentPaymentAlerts.pageOf(listOf(card, "user:gym:$today")))
        assertEquals("nothing is not a card", CommitmentPaymentAlerts.PAGE_OWED, CommitmentPaymentAlerts.pageOf(emptyList()))
    }

    private fun row(key: String, date: LocalDate, source: CommitmentDashboardSource = CommitmentDashboardSource.USER,
        status: CommitmentPaymentStatus = CommitmentPaymentStatus.UNPAID, amount: String = "250", accountKey: String? = null) =
        CommitmentDashboardRow(key, source, "name-$key", Money.of(amount, Currency.SAR), date, status, accountKey = accountKey)

    private fun balance(masked: String, amount: String) = AccountBalance(
        bank = Bank("BANK_A"), maskedNumber = masked,
        opening = SignedMoneyAmount(BigDecimal(amount).setScale(2), Currency.SAR), asOfDate = today.minusDays(1),
        movementSinceOpening = SignedMoneyAmount(BigDecimal("0.00"), Currency.SAR),
    )
}
