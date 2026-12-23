package com.baraa.masroof.application.commitment

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** Where a schedule came from: typed in by the user, or read from a pay-later service's own messages. */
enum class PaymentScheduleOrigin { MANUAL, TAMARA, TABBY }

/** One dated payment of a commitment. [markedPaidOn] is set when a message or the user says it was paid. */
data class ScheduledPayment(
    val number: Int,
    val dueDate: LocalDate,
    val amount: Money,
    val markedPaidOn: LocalDate? = null,
    /** Set when the pay-later service itself wrote, after the date, that this payment is late or still due. */
    val saidLateOn: LocalDate? = null,
)

/**
 * A commitment as its list of dated payments: a financing whose bank sends no messages (typed in once: amount,
 * first date, number of payments), or one pay-later order.
 */
data class PaymentSchedule(
    val id: String,
    val origin: PaymentScheduleOrigin,
    /** The lender, or the store of a pay-later order. */
    val name: String,
    val payments: List<ScheduledPayment>,
    /** `bankId:maskedNumber` of the account the payments are taken from; null when not tied to one. */
    val accountKey: String? = null,
    /** The whole order, when the message stated it. */
    val total: Money? = null,
    /** False while the number of payments or their amount is worked out rather than stated ("متوقع"). */
    val confirmed: Boolean = true,
)

/** One payment with what the recorded movements show about it. */
data class ScheduledPaymentState(
    val schedule: PaymentSchedule,
    val payment: ScheduledPayment,
    /** What is expected, or what was actually taken once paid. */
    val amount: Money,
    val paidBy: FinancialTransaction?,
    val paidOn: LocalDate?,
    /** Everything of this schedule still to pay, this payment included when it is unpaid. */
    val remaining: Money,
    /**
     * A pay-later payment whose date passed with no debit message, while its service never said it is late. The service
     * takes it from the card by itself, so a missing message proves nothing: it is neither paid nor owed, nor asked about.
     */
    val unseen: Boolean = false,
) {
    val paid: Boolean get() = paidOn != null
    val count: Int get() = schedule.payments.size
}

/** Read-only source of the stored schedules. */
fun interface PaymentScheduleSource {
    suspend fun all(): List<PaymentSchedule>

    companion object {
        val NONE = PaymentScheduleSource { emptyList() }
    }
}

object PaymentSchedules {
    /** A debit this many days before its date still pays it (an early payment). */
    const val EARLY_DAYS = 10L
    /** A debit this many days after its date still pays it (a late payment). */
    const val LATE_DAYS = 15L
    const val MAX_PAYMENTS = 120

    private val EXACT = BigDecimal("0.01")
    private val STATED_SHARE = BigDecimal("0.01")
    /** A pay-later plan's real installment can carry a fee the plan message does not state. */
    private val EXPECTED_SHARE = BigDecimal("0.20")
    private const val FIRST_DEBIT_DAYS = 2L
    /** Another order's debit on the same days can divide the total too; four payments is the usual split. */
    private const val USUAL_PARTS = 4
    private val PAYING_TYPES = setOf(
        FinancialTransactionType.EXPENSE, FinancialTransactionType.BILL_PAYMENT,
        FinancialTransactionType.LOAN_REPAYMENT, FinancialTransactionType.EXTERNAL_TRANSFER_OUT,
    )

    private val ACCOUNT_PAYING_TYPES = PAYING_TYPES - FinancialTransactionType.EXPENSE

    /** [count] monthly payments of [amount] from [firstDue], on the same day each month. */
    fun manual(id: String, name: String, amount: Money, firstDue: LocalDate, count: Int, accountKey: String?): PaymentSchedule {
        require(count in 1..MAX_PAYMENTS) { "A schedule has 1 to $MAX_PAYMENTS payments" }
        require(amount.amount.signum() > 0) { "A payment is above zero" }
        return PaymentSchedule(id, PaymentScheduleOrigin.MANUAL, name.trim(), monthly(firstDue, List(count) { amount }), accountKey)
    }

    /** The payments a statement file defines, taken from its own account. */
    fun of(id: String, defined: com.baraa.masroof.domain.statement.StatementInstallments): PaymentSchedule =
        PaymentSchedule(id, PaymentScheduleOrigin.MANUAL, defined.name.trim(), monthly(defined.firstDue, defined.amounts), "${defined.account.bank.id}:${defined.account.accountMasked}")

    /** Payment n falls n-1 months after [firstDue], kept on the same day (the month's last day when it is shorter). */
    fun monthly(firstDue: LocalDate, amounts: List<Money>): List<ScheduledPayment> =
        amounts.mapIndexed { index, amount -> ScheduledPayment(index + 1, firstDue.plusMonths(index.toLong()), amount) }

    /** [total] in [count] equal parts to the halala; the last part takes what rounding left. */
    fun split(total: Money, count: Int): List<Money> {
        require(count >= 1)
        val part = total.amount.divide(BigDecimal(count), Money.SCALE, RoundingMode.HALF_UP)
        val last = total.amount.subtract(part.multiply(BigDecimal(count - 1)))
        return List(count) { index -> Money.of(if (index == count - 1) last else part, total.currency) }
    }

    /**
     * Each payment of [schedules] with the recorded movement that paid it. A movement pays one payment only. Exact
     * amounts are matched first, then near ones, so two payments due the same day take their own debits. A schedule
     * whose amounts are only expected takes the amount of its last real debit for what is left.
     *
     * A payment due before [since] with no movement and no mark is taken as settled long ago: its movements are no
     * longer looked at, and it is neither asked about nor counted in what remains.
     *
     * With [today], a pay-later payment whose date passed with no sign either way is [ScheduledPaymentState.unseen]
     * and stays so: it is not counted in what remains, and age alone never makes it paid.
     */
    fun states(schedules: List<PaymentSchedule>, transactions: List<FinancialTransaction>, zoneId: ZoneId,
        since: LocalDate? = null, today: LocalDate? = null): List<ScheduledPaymentState> {
        val resolved = schedules.map { withCountFromFirstDebit(it, transactions, zoneId) }
        val used = hashSetOf<String>()
        val paidBy = hashMapOf<String, FinancialTransaction>()
        val candidates = resolved.flatMap { schedule -> schedule.payments.map { schedule to it } }
            .sortedWith(compareBy<Pair<PaymentSchedule, ScheduledPayment>>({ it.second.dueDate }, { it.first.id }, { it.second.number }))
        for (exactOnly in listOf(true, false)) {
            for ((schedule, payment) in candidates) {
                val key = key(schedule, payment)
                if (key in paidBy) continue
                val tolerance = if (exactOnly) EXACT else
                    payment.amount.amount.multiply(if (schedule.confirmed) STATED_SHARE else EXPECTED_SHARE).max(EXACT)
                val best = transactions.asSequence()
                    .filter { it.id !in used && it.amount.currency == payment.amount.currency && pays(schedule, it) }
                    .filter { daysFrom(payment.dueDate, it, zoneId) in -EARLY_DAYS..LATE_DAYS }
                    .filter { it.amount.amount.subtract(payment.amount.amount).abs() <= tolerance }
                    .minWithOrNull(compareBy<FinancialTransaction>({ it.amount.amount.subtract(payment.amount.amount).abs() },
                        { abs(daysFrom(payment.dueDate, it, zoneId)) }, { it.id })) ?: continue
                used += best.id
                paidBy[key] = best
            }
        }
        settledAhead(resolved, transactions, used, zoneId, { schedule, payment -> key(schedule, payment) in paidBy || payment.markedPaidOn != null }) {
            schedule, payment, debit -> paidBy[key(schedule, payment)] = debit }
        return resolved.flatMap { schedule ->
            var lastTaken: Money? = null
            val rows = schedule.payments.sortedBy { it.number }.map { payment ->
                val debit = paidBy[key(schedule, payment)]
                if (debit != null) lastTaken = debit.amount
                val unseen = today != null && schedule.origin != PaymentScheduleOrigin.MANUAL && debit == null && payment.markedPaidOn == null &&
                    payment.saidLateOn == null && payment.dueDate.isBefore(today)
                val settled = !unseen && (debit != null || payment.markedPaidOn != null || since != null && payment.dueDate.isBefore(since))
                // One debit may have paid several payments: each shows its own amount.
                val shared = debit != null && schedule.payments.count { paidBy[key(schedule, it)]?.id == debit.id } > 1
                val amount = (if (shared) payment.amount else debit?.amount) ?: lastTaken?.takeIf { !schedule.confirmed && !settled } ?: payment.amount
                PaymentRow(payment, debit, amount, settled, unseen)
            }
            val remaining = rows.filterNot { it.settled || it.unseen }.fold(Money.zero(currencyOf(schedule))) { sum, row -> sum + row.amount }
            rows.map { row ->
                ScheduledPaymentState(
                    schedule = schedule, payment = row.payment, amount = row.amount, paidBy = row.debit,
                    paidOn = row.debit?.occurredAt?.atZone(zoneId)?.toLocalDate() ?: row.payment.markedPaidOn
                        ?: row.payment.dueDate.takeIf { row.settled },
                    remaining = remaining,
                    unseen = row.unseen,
                )
            }
        }
    }

    /**
     * A pay-later order can be paid well before its dates: its next payment, or all that is left of it at once. Only a debit
     * to that service that nothing else took, of exactly that amount to the halala, and that fits one order alone.
     */
    private fun settledAhead(schedules: List<PaymentSchedule>, transactions: List<FinancialTransaction>, used: MutableSet<String>, zoneId: ZoneId,
        paid: (PaymentSchedule, ScheduledPayment) -> Boolean, onPaid: (PaymentSchedule, ScheduledPayment, FinancialTransaction) -> Unit) {
        val orders = schedules.filter { it.origin != PaymentScheduleOrigin.MANUAL && it.confirmed }
        for (debit in transactions.filter { it.id !in used }.sortedBy { it.occurredAt }) {
            val on = debit.occurredAt.atZone(zoneId).toLocalDate()
            val fits = orders.mapNotNull { order ->
                if (!pays(order, debit) || on.isBefore(order.payments.minOf { it.dueDate })) return@mapNotNull null
                // Only dates still ahead of the debit: it does not settle a payment that was already missed.
                val left = order.payments.filterNot { paid(order, it) }.sortedBy { it.number }
                if (left.isEmpty() || left.first().dueDate.isBefore(on) || left.first().amount.currency != debit.amount.currency) return@mapNotNull null
                val whole = left.fold(BigDecimal.ZERO) { sum, it -> sum + it.amount.amount }
                when {
                    whole.subtract(debit.amount.amount).abs() <= EXACT -> order to left
                    left.first().amount.amount.subtract(debit.amount.amount).abs() <= EXACT -> order to left.take(1)
                    else -> null
                }
            }
            val (order, payments) = fits.singleOrNull() ?: continue
            used += debit.id
            payments.forEach { onPaid(order, it, debit) }
        }
    }

    private class PaymentRow(val payment: ScheduledPayment, val debit: FinancialTransaction?, val amount: Money, val settled: Boolean, val unseen: Boolean)

    private fun currencyOf(schedule: PaymentSchedule) =
        schedule.payments.firstOrNull()?.amount?.currency ?: schedule.total?.currency ?: com.baraa.masroof.core.money.Currency.SAR

    /** Whether [transaction] is money leaving toward [schedule]: its service by name, or its account. */
    fun pays(schedule: PaymentSchedule, transaction: FinancialTransaction): Boolean {
        val names = listOfNotNull(transaction.merchant, transaction.counterparty).map(::fold)
        fun named(vararg words: String) = transaction.type in PAYING_TYPES && names.any { name -> words.any { it in name } }
        return when (schedule.origin) {
            PaymentScheduleOrigin.TAMARA -> named("tamara", "تمارا")
            PaymentScheduleOrigin.TABBY -> named("tabby", "تابي")
            PaymentScheduleOrigin.MANUAL -> {
                val account = schedule.accountKey?.let { "account:$it" }
                val byAccount = account != null && (
                    // An ordinary purchase of the same amount from that account is not the installment.
                    transaction.type in ACCOUNT_PAYING_TYPES && transaction.sourceContainerId == account ||
                        // Money moved into the financing bank's own account is what it takes the payment from.
                        transaction.type == FinancialTransactionType.SELF_TRANSFER && transaction.destinationContainerId == account
                    )
                val lender = fold(schedule.name)
                byAccount || lender.length >= MIN_NAME && named(lender)
            }
        }
    }

    /**
     * Tabby's confirmation states the order's total but not into how many payments it is split. The first payment is
     * taken at the purchase, so its debit tells: total ÷ first debit. Until that debit is seen the schedule stays expected.
     */
    private fun withCountFromFirstDebit(schedule: PaymentSchedule, transactions: List<FinancialTransaction>, zoneId: ZoneId): PaymentSchedule {
        val total = schedule.total ?: return schedule
        if (schedule.origin != PaymentScheduleOrigin.TABBY || schedule.confirmed) return schedule
        val first = schedule.payments.minByOrNull { it.number } ?: return schedule
        val count = transactions.asSequence()
            .filter { it.amount.currency == total.currency && it.amount.amount.signum() > 0 && pays(schedule, it) }
            .filter { abs(daysFrom(first.dueDate, it, zoneId)) <= FIRST_DEBIT_DAYS }
            .mapNotNull { debit ->
                val parts = total.amount.divide(debit.amount.amount, 0, RoundingMode.HALF_UP).toInt()
                val gap = total.amount.subtract(debit.amount.amount.multiply(BigDecimal(parts))).abs()
                parts.takeIf { it in 2..12 && gap <= EXACT.multiply(BigDecimal(parts)) }
            }.toList().let { counts -> counts.firstOrNull { it == USUAL_PARTS } ?: counts.firstOrNull() } ?: return schedule
        val payments = monthly(first.dueDate, split(total, count)).map { payment ->
            if (payment.number == 1) payment.copy(markedPaidOn = first.markedPaidOn)
            else payment.copy(saidLateOn = schedule.payments.firstOrNull { it.dueDate == payment.dueDate }?.saidLateOn)
        }
        return schedule.copy(payments = payments, confirmed = true)
    }

    private fun key(schedule: PaymentSchedule, payment: ScheduledPayment) = "${schedule.id}#${payment.number}"

    private fun daysFrom(due: LocalDate, transaction: FinancialTransaction, zoneId: ZoneId): Long =
        ChronoUnit.DAYS.between(due, transaction.occurredAt.atZone(zoneId).toLocalDate())

    private const val MIN_NAME = 3

    internal fun fold(value: String): String = value.lowercase()
        .replace('إ', 'ا').replace('أ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي').trim()
}
