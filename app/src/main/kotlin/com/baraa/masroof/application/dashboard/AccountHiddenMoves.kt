package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import java.math.BigDecimal
import java.time.Duration

/**
 * Money that moves an account although no screen counts it as in or out. A financing's bank keeps an account of the
 * owner's: what he pays the financing from elsewhere lands there, and the bank takes its installment from there. The
 * payment is counted once, where it left, so the installment stands as an adjustment; the account still went up and down.
 */
object AccountHiddenMoves {
    private val SAME_PAYMENT: Duration = Duration.ofDays(3)
    /** The debit's own message may come a little before the payment's, and a payment waits for its day at most this long. */
    private val EARLY: Duration = Duration.ofDays(-1)
    private val LATEST: Duration = Duration.ofDays(35)

    /** The accounts a financing takes its installments from, by the financing's container. */
    fun payingAccounts(transactions: List<FinancialTransaction>): Map<String, String> = transactions.filter { FinanceCompanyPolicy.insideOriginalType(it) != null }
        .mapNotNull { tx -> tx.destinationContainerId?.takeIf { it.startsWith("loan:") }?.let { loan -> tx.sourceContainerId?.takeIf { it.startsWith("account:") }?.let { loan to it } } }
        .groupBy({ it.first }, { it.second }).mapNotNull { (loan, accounts) -> accounts.distinct().singleOrNull()?.let { loan to it } }.toMap()

    /** What [transactions] moved on [account] beside what its in and out show. [paying] comes from the whole ledger. */
    fun of(account: String, transactions: List<FinancialTransaction>, paying: Map<String, String>): BigDecimal =
        adjustments(account, transactions) + arrivals(account, transactions, paying)

    private fun adjustments(account: String, transactions: List<FinancialTransaction>): BigDecimal = transactions
        .filter { it.type == FinancialTransactionType.ADJUSTMENT && it.amount.currency == Currency.SAR }
        .fold(BigDecimal.ZERO) { sum, tx ->
            val out = tx.sourceContainerId == account
            val into = tx.destinationContainerId == account
            if (out == into) sum else if (out) sum - tx.amount.amount else sum + tx.amount.amount
        }

    /** Payments of a financing made from elsewhere, as they reach the account it takes them from. */
    fun arrivals(account: String, transactions: List<FinancialTransaction>, paying: Map<String, String>): BigDecimal {
        val loans = paying.filterValues { it == account }.keys
        if (loans.isEmpty()) return BigDecimal.ZERO
        val paid = transactions.filter { tx -> tx.type == FinancialTransactionType.LOAN_REPAYMENT && tx.destinationContainerId in loans && tx.sourceContainerId != account &&
            FinancialContainerIdParser.accountBankId(account) != null && tx.amount.currency == Currency.SAR &&
            // The account's own statement, or a message of its bank, may have told of the very same arrival.
            transactions.none { other -> other.id != tx.id && other.destinationContainerId == account && other.amount == tx.amount &&
                Duration.between(tx.occurredAt, other.occurredAt).abs() <= SAME_PAYMENT }
        }.sortedBy { it.occurredAt }
        // A payment may go to the financing straight, never through the account. What the bank then took from the account is
        // the proof that it came: each such debit answers for payments before it, once.
        val taken = transactions.filter { FinanceCompanyPolicy.insideOriginalType(it) != null && it.sourceContainerId == account && it.amount.currency == Currency.SAR }
            .sortedBy { it.occurredAt }.map { it.occurredAt to it.amount.amount }.toMutableList()
        return paid.fold(BigDecimal.ZERO) { sum, tx ->
            var left = tx.amount.amount
            for (i in taken.indices) {
                val (at, amount) = taken[i]
                if (left.signum() == 0 || amount.signum() == 0 || Duration.between(tx.occurredAt, at) !in EARLY..LATEST) continue
                val part = left.min(amount)
                taken[i] = at to amount - part
                left -= part
            }
            sum + (tx.amount.amount - left)
        }
    }
}
