package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Cash in one owned account, known only when the user set its opening balance. */
data class AccountCash(val maskedNumber: String, val balance: SignedMoneyAmount, val asOf: LocalDate)

/** One bank: the sum of its accounts with a known balance, and the accounts whose balance is still unknown. */
data class BankCash(val bank: Bank, val total: SignedMoneyAmount?, val accounts: List<AccountCash>,
    val accountsWithoutBalance: List<String>)

/** One commitment still to pay, with its next date (null when the app has none) and amount. */
data class CommitmentDue(val key: String, val name: String, val source: CommitmentDashboardSource, val amount: Money,
    val dueDate: LocalDate?, val daysUntil: Long?)

/**
 * The four answers of the main screen, computed once from a loaded [DashboardOverview]:
 * what came in, what went out, how much cash there is (all banks and each bank), and what is due next.
 * Display values only; nothing here reads storage or writes.
 */
data class MoneyAtAGlance(
    val inflow: Money?,
    val outflow: Money?,
    /** Sum of every SAR account with a known balance; null when no balance is known yet. */
    val cashTotal: SignedMoneyAmount?,
    val banks: List<BankCash>,
    /** Unpaid commitments, nearest date first, undated last. */
    val upcoming: List<CommitmentDue>,
) {
    val nextDue: CommitmentDue? get() = upcoming.firstOrNull { it.dueDate != null }

    companion object {
        fun from(overview: DashboardOverview, today: LocalDate): MoneyAtAGlance = from(
            balances = overview.accountBalances,
            owned = overview.ownedAccountPeriodSummaries.map { it.bank to it.maskedNumber },
            inflow = overview.accountsFleet?.totalInflow,
            outflow = overview.accountsFleet?.totalOutflow,
            commitments = overview.commitmentsOverview.rows,
            today = today,
        )

        fun from(balances: List<AccountBalance>, owned: List<Pair<Bank, String>>, inflow: Money?, outflow: Money?,
            commitments: List<CommitmentDashboardRow>, today: LocalDate): MoneyAtAGlance {
            val known = balances.map { it.bank.id to it.maskedNumber }.toSet()
            val bankIds = (balances.map { it.bank } + owned.map { it.first }).distinctBy { it.id }
            val banks = bankIds.map { bank ->
                val accounts = balances.filter { it.bank.id == bank.id }
                    .map { AccountCash(it.maskedNumber, it.balance, it.asOfDate) }.sortedBy { it.maskedNumber }
                BankCash(bank, sum(accounts.map { it.balance }), accounts,
                    owned.filter { it.first.id == bank.id && (bank.id to it.second) !in known }.map { it.second }.distinct().sorted())
            }.sortedByDescending { it.total?.amount ?: BigDecimal.ZERO }
            val upcoming = commitments
                .filter { it.status == CommitmentPaymentStatus.UNPAID }
                .sortedWith(compareBy<CommitmentDashboardRow> { it.expectedDate == null }.thenBy { it.expectedDate }.thenBy { it.displayName })
                .map { row ->
                    CommitmentDue(row.key, row.displayName, row.source, row.amount, row.expectedDate,
                        row.expectedDate?.let { ChronoUnit.DAYS.between(today, it) })
                }
            return MoneyAtAGlance(
                inflow = inflow,
                outflow = outflow,
                cashTotal = sum(balances.map { it.balance }),
                banks = banks,
                upcoming = upcoming,
            )
        }

        /** SAR only: a foreign-currency account is listed with its bank but never added to the riyal total. */
        private fun sum(values: List<SignedMoneyAmount>): SignedMoneyAmount? {
            val sar = values.filter { it.currency == Currency.SAR }
            if (sar.isEmpty()) return null
            return SignedMoneyAmount(sar.fold(BigDecimal.ZERO.setScale(Money.SCALE)) { total, it -> total + it.amount }, Currency.SAR)
        }
    }
}
