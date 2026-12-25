package com.baraa.masroof.application.commitment

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** A schedule that is over: when its last payment was made, and what the recorded movements paid of it. */
data class FinishedSchedule(val schedule: PaymentSchedule, val endedOn: LocalDate, val paid: Money,
    /** The owner's own mark is what ended it, so he can take it back. */
    val byOwner: Boolean = false)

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
        return PaymentSchedules.states(live, movements, zoneId, since, today)
    }

    /** How many schedules still have something to pay, as the commitments page lists them. */
    suspend fun activeCount(today: LocalDate): Int = states(today).filter { !it.paid && !it.unseen }.distinctBy { it.schedule.id }.size

    /**
     * Schedules whose every payment is proven paid (a recorded movement, or the user's «انخصمت») and that ended before
     * [before], newest first. A payment only taken as settled because it is old proves nothing, so it keeps its schedule out.
     */
    suspend fun finished(today: LocalDate, before: LocalDate): List<FinishedSchedule> {
        val old = all().filter { it.payments.isNotEmpty() }
        if (old.isEmpty()) return emptyList()
        val from = old.minOf { schedule -> schedule.payments.minOf { it.dueDate } }.minusDays(PaymentSchedules.EARLY_DAYS)
        val movements = movementsBetween(FinancialPeriodPolicy.toInclusiveStartInstant(from, zoneId),
            FinancialPeriodPolicy.toInclusiveStartInstant(today.plusDays(PaymentSchedules.LATE_DAYS + 1), zoneId))
        return PaymentSchedules.states(old, movements, zoneId).groupBy { it.schedule.id }.values
            .filter { payments -> payments.all { it.paidBy != null || it.payment.markedPaidOn != null } }
            .map { payments -> FinishedSchedule(payments.first().schedule, payments.mapNotNull { it.paidOn }.max(),
                payments.mapNotNull { it.paidBy }.distinctBy { it.id }.fold(Money.zero(payments.first().amount.currency)) { sum, it -> sum + it.amount },
                byOwner = payments.filter { it.paidBy == null }.mapNotNull { it.payment.markedPaidOn }.maxOrNull()?.let { last -> last == payments.mapNotNull { it.paidOn }.max() } == true) }
            .filter { it.endedOn.isBefore(before) }.sortedByDescending { it.endedOn }
    }

    /** [count] monthly payments of [amount] from [firstDue]. Returns the new schedule's id. */
    fun addManual(name: String, amount: Money, firstDue: LocalDate, count: Int, accountKey: String?): String {
        val schedule = PaymentSchedules.manual("manual:${UUID.randomUUID()}", name, amount, firstDue, count, accountKey)
        put(schedule)
        onChanged()
        return schedule.id
    }

    /** Stores [schedule] in place of the one with its id, a deleted one included. */
    fun save(schedule: PaymentSchedule) {
        put(schedule)
        onChanged()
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
