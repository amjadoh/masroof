package com.baraa.masroof.application.statement

import com.baraa.masroof.application.commitment.PayLaterSmsReader
import com.baraa.masroof.application.commitment.PaymentSchedule
import com.baraa.masroof.application.commitment.PaymentScheduleOrigin
import com.baraa.masroof.application.commitment.ScheduledPayment
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.statement.ActualOrder
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.abs

/** What a service's whole list makes of the schedules here: [put] replaces or adds, [over] are no longer on it. */
internal class PayLaterChange(val put: List<PaymentSchedule>, val over: List<PaymentSchedule>)

/** Brings the orders of one pay-later service to the list its own app shows on [day]. */
internal object PayLaterList {
    fun compare(service: PaymentScheduleOrigin, orders: List<ActualOrder>, stored: List<PaymentSchedule>, day: LocalDate): PayLaterChange {
        val here = stored.filter { it.origin == service }
        // An order whose every payment is long past or marked paid is history, not something still owed.
        val running = here.filter { schedule -> schedule.payments.any { it.markedPaidOn == null && it.dueDate.isAfter(day.minusDays(OPEN_DAYS)) } }.toMutableList()
        // An order made that day or later is not on a list read that day: the list says nothing about it.
        fun begun(schedule: PaymentSchedule) = schedule.payments.minOf { it.dueDate }.isBefore(day)
        fun take(order: ActualOrder, fits: (PaymentSchedule) -> Boolean): PaymentSchedule? =
            running.filter { fits(it) && (begun(it) || order.next == 1 && apart(it.payments.minBy { first -> first.dueDate }, order) <= SAME_DUE_DAYS) }.minByOrNull { schedule -> schedule.payments.minOf { apart(it, order) } }?.also(running::remove)
        val byName = orders.map { order -> order to take(order) { sameStore(it.name, order.store) } }
        val put = byName.map { (order, known) ->
            schedule(service, day, order, known ?: take(order) { schedule -> schedule.payments.any { it.amount.currency == order.amount.currency &&
                (it.amount.amount - order.amount.amount).abs() <= ROUNDING && apart(it, order) <= SAME_DUE_DAYS } })
        }
        return PayLaterChange(put.filter { it !in here }, running.filter(::begun))
    }

    private fun apart(payment: ScheduledPayment, order: ActualOrder): Long = abs(ChronoUnit.DAYS.between(payment.dueDate, order.nextDue))

    private fun sameStore(a: String, b: String): Boolean {
        val one = PayLaterSmsReader.storeKey(a)
        val other = PayLaterSmsReader.storeKey(b)
        return one.length >= MIN_NAME && other.length >= MIN_NAME && (one in other || other in one)
    }

    private fun schedule(service: PaymentScheduleOrigin, day: LocalDate, order: ActualOrder, known: PaymentSchedule?): PaymentSchedule {
        val left = order.count - order.next
        val payments = (1..order.count).map { number ->
            val due = order.nextDue.plusMonths((number - order.next).toLong())
            val amount = if (number == order.count) Money.of(order.remaining.amount - order.amount.amount * BigDecimal(left), order.amount.currency) else order.amount
            val before = known?.payments?.firstOrNull { abs(ChronoUnit.DAYS.between(it.dueDate, due)) <= SAME_DUE_DAYS } ?: known?.payments?.firstOrNull { it.number == number }
            // Paid or said late since the list was read: that is newer than the list.
            ScheduledPayment(number, due, amount, markedPaidOn = before?.markedPaidOn.let { paid -> if (number < order.next) paid ?: due else paid?.takeUnless { it.isBefore(day) } },
                saidLateOn = before?.saidLateOn?.takeUnless { it.isBefore(day) })
        }
        // Its messages go on finding it by the store's own name, so a name already here stays.
        return PaymentSchedule(known?.id ?: (ID_PREFIX + UUID.nameUUIDFromBytes("$service|${order.store}|${order.count}|${order.nextDue.minusMonths((order.next - 1).toLong())}".toByteArray())),
            service, known?.name ?: order.store, payments, known?.accountKey, payments.fold(Money.zero(order.amount.currency)) { sum, it -> sum + it.amount }, confirmed = true)
    }

    private const val OPEN_DAYS = 120L
    private const val SAME_DUE_DAYS = 6L
    private const val MIN_NAME = 3
    /** What splitting a total leaves on one payment. */
    private val ROUNDING = BigDecimal("0.05")
    private const val ID_PREFIX = "statement:"
}
