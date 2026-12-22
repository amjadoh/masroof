package com.baraa.masroof.application.commitment

import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDues
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CommitmentsOverviewBuilder
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.DueCertainty
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.dashboard.LoansOverview
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.schedule.PaymentScheduleStore
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.period.FinancialPeriod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * A financing whose bank sends no messages, typed in once as dated payments. Invented names, accounts and amounts.
 */
class PaymentSchedulesTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Riyadh")
    private val period = FinancialPeriod(LocalDate.parse("2026-07-27"), LocalDate.parse("2026-08-27"))
    private val account = "BANK_TESTFIN:6543"
    private val schedule = PaymentSchedules.manual("manual:test", " Test Financing ", sar("850.00"), LocalDate.parse("2026-06-28"), 4, account)

    @Test
    fun aManualScheduleIsOnePaymentAMonthOnTheSameDay() {
        assertEquals("Test Financing", schedule.name)
        assertEquals(listOf("2026-06-28", "2026-07-28", "2026-08-28", "2026-09-28"), schedule.payments.map { it.dueDate.toString() })
        assertEquals(listOf(1, 2, 3, 4), schedule.payments.map { it.number })
        assertTrue(schedule.payments.all { it.amount == sar("850.00") })
        // The month's last day when the month is shorter.
        val monthEnd = PaymentSchedules.manual("m", "x", sar("10.00"), LocalDate.parse("2026-01-31"), 3, null)
        assertEquals(listOf("2026-01-31", "2026-02-28", "2026-03-31"), monthEnd.payments.map { it.dueDate.toString() })
    }

    @Test
    fun aPaymentClosesOnItsOwnWhenTheMatchingDebitIsSeen() {
        val debits = listOf(
            // Taken from the linked account on the day.
            tx("june", "850.00", "2026-06-28", source = "account:$account"),
            // The owner moved the installment into the financing bank's account two days early.
            tx("july", "850.00", "2026-07-26", type = FinancialTransactionType.SELF_TRANSFER, destination = "account:$account"),
            // Another amount from the same account pays nothing, and the same amount from another account neither.
            tx("other-amount", "300.00", "2026-08-28", source = "account:$account"),
            tx("other-account", "850.00", "2026-08-28", source = "account:BANK_SNB:4321"),
        )
        val states = PaymentSchedules.states(listOf(schedule), debits, zone)
        assertEquals(listOf("june", "july", null, null), states.map { it.paidBy?.id })
        assertEquals(listOf(true, true, false, false), states.map { it.paid })
        assertEquals(LocalDate.parse("2026-07-26"), states[1].paidOn)
        assertTrue(states.all { it.remaining == sar("1700.00") && it.count == 4 })
    }

    @Test
    fun oneDebitPaysOnePaymentOnly_andAPaymentTheOwnerMarkedIsPaid() {
        // Two schedules with the same installment from the same account, due the same day: one debit closes one.
        val second = PaymentSchedules.manual("manual:zz", "Second", sar("850.00"), LocalDate.parse("2026-06-28"), 1, account)
        val states = PaymentSchedules.states(listOf(schedule, second), listOf(tx("june", "850.00", "2026-06-28", source = "account:$account")), zone)
        assertEquals(1, states.count { it.paidBy != null })
        // No message can show this one: the owner says it was taken.
        val marked = schedule.copy(payments = schedule.payments.map { if (it.number == 1) it.copy(markedPaidOn = LocalDate.parse("2026-06-29")) else it })
        val afterMark = PaymentSchedules.states(listOf(marked), emptyList(), zone)
        assertTrue(afterMark.first().paid)
        assertEquals(sar("2550.00"), afterMark.first().remaining)
    }

    @Test
    fun theScheduleShowsInTheDuesAndInWhatIsOwedThisMonth() {
        val debits = listOf(tx("june", "850.00", "2026-06-28", source = "account:$account"))
        val since = period.startDate.minusDays(PaymentScheduleBook.LOOKBACK_DAYS)
        val overview = build(PaymentSchedules.states(listOf(schedule), debits, zone, since))
        val rows = overview.rows
        // July is in the period and unpaid; June was paid before it; August and September belong to later periods.
        assertEquals(listOf("schedule:manual:test#2"), rows.map { it.key })
        val row = rows.single()
        assertEquals(CommitmentDashboardSource.SCHEDULE, row.source)
        assertEquals(CommitmentPaymentStatus.UNPAID, row.status)
        assertEquals(LocalDate.parse("2026-07-28"), row.expectedDate)
        assertEquals(2, row.installmentNumber)
        assertEquals(4, row.installmentCount)
        assertEquals(sar("2550.00"), row.scheduleRemaining)
        assertEquals(sar("850.00"), overview.remaining)

        val due = CommitmentDues.unique(rows, LocalDate.parse("2026-07-27")).single()
        assertEquals(DueState.UPCOMING, due.state)
        assertEquals(DueCertainty.CONFIRMED, due.certainty)
        assertEquals(sar("850.00"), due.amount)
        // After its date with no debit seen it is late, not gone, and the next period still carries it.
        assertEquals(DueState.OVERDUE, CommitmentDues.unique(rows, LocalDate.parse("2026-08-02")).single().state)
        val next = FinancialPeriod(LocalDate.parse("2026-08-27"), LocalDate.parse("2026-09-27"))
        val nextRows = CommitmentsOverviewBuilder.buildScheduleRows(PaymentSchedules.states(listOf(schedule), debits, zone, since), next, Currency.SAR)
        assertEquals(listOf("schedule:manual:test#2", "schedule:manual:test#3"), nextRows.map { it.key })
    }

    @Test
    fun whenTheDebitArrivesTheRowIsPaidAndNothingIsOwed() {
        val debits = listOf(tx("june", "850.00", "2026-06-28", source = "account:$account"),
            tx("july", "850.00", "2026-07-29", source = "account:$account"))
        val overview = build(PaymentSchedules.states(listOf(schedule), debits, zone))
        val row = overview.rows.single()
        assertEquals(CommitmentPaymentStatus.PAID, row.status)
        assertEquals("july", row.paymentTransactionId)
        assertEquals(sar("0.00"), overview.remaining)
        assertTrue(CommitmentDues.unique(overview.rows, LocalDate.parse("2026-07-30")).isEmpty())
    }

    @Test
    fun aPaymentOlderThanTheLookbackIsTakenAsSettled() {
        val since = LocalDate.parse("2026-07-10")
        val states = PaymentSchedules.states(listOf(schedule), emptyList(), zone, since)
        assertEquals(listOf(true, false, false, false), states.map { it.paid })
        assertEquals(sar("2550.00"), states.first().remaining)
    }

    @Test
    fun theStoreKeepsSchedulesAcrossRestarts_andADeletedOneDoesNotComeBackFromAMessage() {
        val file = File(folder.root, "schedules/payment-schedules.json")
        val store = PaymentScheduleStore(file)
        assertTrue(store.put(schedule))
        store.markPaid(schedule.id, 1, LocalDate.parse("2026-06-29"))
        val reopened = PaymentScheduleStore(file).all().single()
        assertEquals(schedule.copy(payments = schedule.payments.map {
            if (it.number == 1) it.copy(markedPaidOn = LocalDate.parse("2026-06-29")) else it
        }), reopened)
        // Only amounts and dates are written: the file holds no message text.
        assertFalse(file.readText().contains("body"))
        store.delete(schedule.id)
        assertTrue(store.all().isEmpty())
        assertFalse("a message read again must not bring it back", store.put(schedule))
        assertTrue(store.put(schedule, restore = true))
        assertNull(PaymentScheduleStore(file).all().single().total)
    }

    private fun build(states: List<ScheduledPaymentState>) = CommitmentsOverviewBuilder.build(
        salaryPeriod = period, commitments = emptyList(),
        creditFacilities = CreditFacilitiesOverview(facilities = emptyList(), debitCards = emptyList(), currency = Currency.SAR),
        loansOverview = LoansOverview(emptyList(), null, Currency.SAR),
        transactions = emptyList(), primaryCurrency = Currency.SAR, sarEquivalents = emptyMap(), zoneId = zone,
        scheduledPayments = states,
    )

    private fun sar(value: String) = Money.of(value, Currency.SAR)

    private fun tx(id: String, amount: String, day: String, type: FinancialTransactionType = FinancialTransactionType.LOAN_REPAYMENT,
        source: String? = null, destination: String? = null, merchant: String? = null) = FinancialTransaction(
        id = id, type = type, amount = sar(amount), occurredAt = LocalDate.parse(day).atTime(12, 0).atZone(zone).toInstant(),
        sourceContainerId = source, destinationContainerId = destination, merchant = merchant, counterparty = null,
        categoryId = null, linkedParsedEventIds = emptyList(),
    )

    @Test fun anOrderPaidAheadOfItsDatesIsNotLateLater() {
        val zone = java.time.ZoneId.of("Asia/Riyadh")
        fun order(id: String, vararg amounts: String) = PaymentSchedule(id, PaymentScheduleOrigin.TAMARA, "Store $id",
            PaymentSchedules.monthly(java.time.LocalDate.parse("2026-05-01"), amounts.map { com.baraa.masroof.core.money.Money.of(it, com.baraa.masroof.core.money.Currency.SAR) }))
        fun debit(id: String, on: String, amount: String, merchant: String = "TAMARA") = com.baraa.masroof.domain.model.FinancialTransaction(id = id,
            type = com.baraa.masroof.domain.model.FinancialTransactionType.LOAN_REPAYMENT,
            amount = com.baraa.masroof.core.money.Money.of(amount, com.baraa.masroof.core.money.Currency.SAR),
            occurredAt = java.time.LocalDate.parse(on).atTime(12, 0).atZone(zone).toInstant(), sourceContainerId = "card:BANK_TESTPAY:1234",
            destinationContainerId = null, merchant = merchant, counterparty = null, categoryId = null, linkedParsedEventIds = emptyList())
        val order = order("a", "150", "150", "150.03")
        val first = debit("d1", "2026-05-01", "150")
        fun paid(vararg debits: com.baraa.masroof.domain.model.FinancialTransaction, orders: List<PaymentSchedule> = listOf(order)) =
            PaymentSchedules.states(orders, debits.toList(), zone).filter { it.paid }.map { it.schedule.id + it.payment.number }
        // All that is left at once, days after the first payment; and the next one alone, long before its date.
        assertEquals(listOf("a1", "a2", "a3"), paid(first, debit("d2", "2026-05-04", "300.03")))
        assertEquals(listOf("a1", "a2"), paid(first, debit("d2", "2026-05-04", "150")))
        // A figure that is not exact, another merchant, or one that fits two orders proves nothing.
        assertEquals(listOf("a1"), paid(first, debit("d2", "2026-05-04", "299")))
        assertEquals(listOf("a1"), paid(first, debit("d2", "2026-05-04", "300.03", "OTHER SHOP")))
        val twin = order("b", "150", "150", "150.03")
        assertEquals(listOf("a1", "b1"), paid(first, debit("d3", "2026-05-01", "150"), debit("d2", "2026-05-04", "300.03"), orders = listOf(order, twin)))
    }
}
