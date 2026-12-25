package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import java.math.RoundingMode
import java.time.LocalDate

/** What one loan asks for by the day of its heading. */
data class LoanAsk(
    /** The sum of [installments]; null when none of them stands in the period. */
    val amount: Money?,
    /** The installments the heading counts for this loan, the oldest first. */
    val installments: List<CommitmentDue>,
    /** How many of all the loan's installments are late. */
    val late: Int,
    /** Counted as part of an overdrawn account of the same bank ([CommitmentDue.mergedKeys]), so it is not asked for here again. */
    val insideAccount: Boolean = false,
)

/** [dues] are the installments the app expects of the loan with [loanKey], the nearest first. */
fun loanAsk(glance: MoneyAtAGlance?, dues: List<CommitmentDue>, loanKey: String, today: LocalDate): LoanAsk {
    val counted = glance?.owedIn(OwedGroup.LOANS, today).orEmpty().mapTo(hashSetOf()) { it.key }
    val asked = dues.filter { it.key in counted }
    return LoanAsk(
        amount = asked.map { it.amount }.reduceOrNull { total, amount -> total + amount },
        installments = asked,
        late = dues.count { it.state == DueState.OVERDUE },
        insideAccount = glance?.upcoming.orEmpty().any { due ->
            due.source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT && due.mergedKeys.any { it == "loan:$loanKey" || it.startsWith("loan:$loanKey#") }
        },
    )
}

/** About how many installments of [installment] are left; a last smaller one counts. Null when the bank does not say what is left. */
fun LoanOverview.installmentsLeft(installment: Money?): Int? {
    val left = remainingBalance?.takeIf { end == null && it.amount.signum() > 0 } ?: return null
    val one = installment?.takeIf { it.currency == left.currency && it.amount.signum() > 0 } ?: return null
    return left.amount.divide(one.amount, 0, RoundingMode.CEILING).toInt()
}

/** What was paid in a period, each payment once. */
data class PaidInPeriod(val rows: List<CommitmentDashboardRow>, val total: Money)

/**
 * The paid rows of [rows], with one payment never twice: an order with a schedule and the owner's own entry for the same debt both
 * point at the movement that paid it. Two installments paid by one movement stay two rows.
 */
fun paidInPeriod(rows: List<CommitmentDashboardRow>): PaidInPeriod {
    val paid = rows.filter { it.status == CommitmentPaymentStatus.PAID }
    val taken = paid.filter { it.source != CommitmentDashboardSource.USER }.mapNotNullTo(hashSetOf()) { it.paymentTransactionId }
    val once = paid.filterNot { it.source == CommitmentDashboardSource.USER && it.paymentTransactionId in taken }
    return PaidInPeriod(once, once.filter { it.amount.currency == Currency.SAR }.fold(Money.zero(Currency.SAR)) { total, row -> total + row.amount })
}
