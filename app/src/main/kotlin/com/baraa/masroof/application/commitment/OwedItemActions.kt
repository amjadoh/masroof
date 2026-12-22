package com.baraa.masroof.application.commitment

import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanMark
import com.baraa.masroof.application.dashboard.LoanMarkStore
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Commitment
import com.baraa.masroof.domain.repository.CommitmentRepository
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Takes one choice back, exactly as things were before it. */
typealias UndoChoice = suspend () -> Unit

/** What the three-dots menu of a loan, a schedule or a commitment does. Each choice applies at once and hands back its undo. */
class OwedItemActions(
    private val marks: LoanMarkStore,
    private val schedules: PaymentScheduleBook?,
    private val commitments: CommitmentRepository?,
    private val zoneId: ZoneId,
    private val now: () -> Instant = Instant::now,
    private val onChanged: () -> Unit = {},
) {
    private fun mark(loan: LoanOverview, kind: LoanMark.Kind, at: Instant = moment(), amount: BigDecimal? = null): UndoChoice {
        val mark = LoanMark(loan.bank.id, loan.loanType, kind, at, amount)
        marks.add(mark)
        onChanged()
        return { marks.remove(mark); onChanged() }
    }

    /** Stored to the millisecond, so the mark read back is the one written. */
    private fun moment(): Instant = Instant.ofEpochMilli(now().toEpochMilli())

    fun loanPaidOff(loan: LoanOverview): UndoChoice = mark(loan, LoanMark.Kind.PAID_OFF)

    fun loanInstallmentPaid(loan: LoanOverview, due: LocalDate): UndoChoice =
        mark(loan, LoanMark.Kind.INSTALLMENT_PAID, due.atStartOfDay(zoneId).toInstant())

    fun loanBalance(loan: LoanOverview, amount: Money): UndoChoice = mark(loan, LoanMark.Kind.BALANCE, amount = amount.amount)

    fun stopLoan(loan: LoanOverview): UndoChoice = mark(loan, LoanMark.Kind.STOPPED)

    /** Back among the running loans: the owner's own word is removed, and an end the app found never ends it again. */
    fun reopenLoan(loan: LoanOverview): UndoChoice? {
        val end = loan.end ?: return null
        val own = when (end.reason) {
            LoanEndReason.OWNER_SAID -> LoanMark.Kind.PAID_OFF
            LoanEndReason.OWNER_STOPPED -> LoanMark.Kind.STOPPED
            else -> return mark(loan, LoanMark.Kind.KEPT_OPEN, end.proof)
        }
        val removed = marks.load().filter { it.bankId == loan.bank.id && it.loanType == loan.loanType && it.kind == own &&
            (own == LoanMark.Kind.STOPPED || it.at == end.proof) }
        removed.forEach(marks::remove)
        onChanged()
        return { removed.forEach(marks::add); onChanged() }
    }

    /** Changes a stored schedule; the undo puts the old one back whole. */
    private fun change(id: String, change: (PaymentSchedule) -> PaymentSchedule): UndoChoice? {
        val book = schedules ?: return null
        val before = book.schedules().firstOrNull { it.id == id } ?: return null
        book.save(change(before))
        return { book.save(before) }
    }

    /** Every payment that nothing shows as paid is marked paid on [today]. */
    suspend fun schedulePaidOff(id: String, today: LocalDate): UndoChoice? {
        val unpaid = schedules?.states(today).orEmpty().filter { it.schedule.id == id && !it.paid }.mapTo(hashSetOf()) { it.payment.number }
        return if (unpaid.isEmpty()) null else markPaid(id, unpaid, today)
    }

    fun schedulePaymentPaid(id: String, number: Int, today: LocalDate): UndoChoice? = markPaid(id, setOf(number), today)

    private fun markPaid(id: String, numbers: Set<Int>, today: LocalDate) = change(id) { schedule ->
        schedule.copy(payments = schedule.payments.map { if (it.number in numbers) it.copy(markedPaidOn = today) else it })
    }

    /** The payments from [from] on get a new amount or dates; the ones before it stay as they were. */
    fun editSchedule(id: String, name: String, amount: Money, from: Int, firstDue: LocalDate, count: Int, accountKey: String?): UndoChoice? = change(id) { schedule ->
        val kept = schedule.payments.filter { it.number < from }
        schedule.copy(name = name.trim(), accountKey = accountKey, payments = kept +
            PaymentSchedules.monthly(firstDue, List(count) { amount }).map { it.copy(number = it.number + from - 1) })
    }

    /** Takes off the owner's own marks of the last day, when they are what ended it. */
    fun reopenSchedule(id: String, endedOn: LocalDate): UndoChoice? = change(id) { schedule ->
        schedule.copy(payments = schedule.payments.map { if (it.markedPaidOn == endedOn) it.copy(markedPaidOn = null) else it })
    }

    fun stopSchedule(id: String): UndoChoice? {
        val book = schedules ?: return null
        val before = book.schedules().firstOrNull { it.id == id } ?: return null
        book.delete(id)
        return { book.save(before) }
    }

    suspend fun stopCommitment(id: String): UndoChoice? {
        val repository = commitments ?: return null
        val before: Commitment = repository.get(id)?.takeIf { it.active } ?: return null
        repository.update(CommitmentPauseTransitions.pause(before, moment()))
        onChanged()
        return { repository.update(before); onChanged() }
    }
}
