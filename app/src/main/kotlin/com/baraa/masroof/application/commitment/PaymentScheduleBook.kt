package com.baraa.masroof.application.commitment

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * What the screens and the reminders do with payment schedules: list them with what the movements show, add one by
 * hand, delete one, and mark a payment as paid when no bank message can say so.
 */
class PaymentScheduleBook(
    private val all: () -> List<PaymentSchedule>,
    private val put: (PaymentSchedule) -> Unit,
    private val remove: (String) -> Unit,
    private val mark: (String, Int, LocalDate?) -> Unit,
    private val movementsBetween: suspend (Instant, Instant) -> List<FinancialTransaction>,
    private val zoneId: ZoneId,
    private val onChanged: () -> Unit = {},
) {
    fun schedules(): List<PaymentSchedule> = all()

    /** Every payment of every live schedule as of [today]; see [PaymentSchedules.states]. */
    suspend fun states(today: LocalDate): List<ScheduledPaymentState> {
        val since = today.minusDays(LOOKBACK_DAYS)
        val live = all().filter { schedule -> schedule.payments.any { !it.dueDate.isBefore(since) } }
        if (live.isEmpty()) return emptyList()
        val firstUnresolved = live.filter { !it.confirmed }.mapNotNull { schedule -> schedule.payments.minOfOrNull { it.dueDate } }.minOrNull()
        val from = listOfNotNull(since, firstUnresolved).min().minusDays(PaymentSchedules.EARLY_DAYS)
        val movements = movementsBetween(
            FinancialPeriodPolicy.toInclusiveStartInstant(from, zoneId),
            FinancialPeriodPolicy.toInclusiveStartInstant(today.plusDays(PaymentSchedules.LATE_DAYS + 1), zoneId),
        )
        return PaymentSchedules.states(live, movements, zoneId, since)
    }

    /** [count] monthly payments of [amount] from [firstDue]. Returns the new schedule's id. */
    fun addManual(name: String, amount: Money, firstDue: LocalDate, count: Int, accountKey: String?): String {
        val schedule = PaymentSchedules.manual("manual:${UUID.randomUUID()}", name, amount, firstDue, count, accountKey)
        put(schedule)
        onChanged()
        return schedule.id
    }

    fun delete(id: String) {
        remove(id)
        onChanged()
    }

    fun markPaid(id: String, number: Int, day: LocalDate) {
        mark(id, number, day)
        onChanged()
    }

    companion object {
        /** An unpaid payment older than this is taken as settled long ago. */
        const val LOOKBACK_DAYS = 60L
    }
}
