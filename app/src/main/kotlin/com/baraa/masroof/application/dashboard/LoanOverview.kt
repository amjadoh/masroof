package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import java.time.Instant

data class LoanOverview(
    val bank: Bank,
    val loanType: LoanType,
    val displayLabel: String,
    val remainingBalance: Money?,
    val remainingBalanceAsOf: Instant?,
    val latestInstallmentAmount: Money? = null,
    val latestInstallmentAsOf: Instant? = null,
    val salaryPeriodPayment: SignedMoneyAmount,
    val salaryPeriodLabel: String?,
    /**
     * What the bank's messages granted, minus the payments read since, for a bank that never states a remaining balance.
     * It leaves out the profit no message mentions, so it is never shown or added up as the bank's own balance.
     */
    val principalLeft: Money? = null,
    /** Set once the loan is over; null while it runs. */
    val end: LoanEnd? = null,
    /** Payments to it among the recorded movements: what the app saw, not what the bank was paid in all. */
    val recordedPaid: Money? = null,
)

data class LoansOverview(
    val loans: List<LoanOverview>,
    val salaryPeriodLabel: String?,
    val currency: Currency,
    /** Loans that ended before this period, newest first. No total, due or reminder reads them. */
    val finished: List<LoanOverview> = emptyList(),
) {
    val hasContent: Boolean get() = loans.isNotEmpty() || finished.isNotEmpty()
}

fun LoansOverview.aggregateRemainingBalance(): Money? {
    if (loans.any { it.remainingBalance == null }) return null
    val balances = loans.mapNotNull { it.remainingBalance }
    if (balances.isEmpty()) return null
    if (balances.any { it.currency != balances.first().currency }) return null
    return balances.reduce { acc, balance -> acc + balance }
}
