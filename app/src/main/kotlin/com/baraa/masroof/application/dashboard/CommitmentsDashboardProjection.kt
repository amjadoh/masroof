package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.commitment.PaymentScheduleSource
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.application.commitment.ScheduledPaymentState
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.period.FinancialPeriodPolicy

data class CommitmentsDashboardSection(
    val loansOverview: LoansOverview,
    val transactionLoanInvolvement: Map<String, Set<String>>,
    val commitmentsOverview: CommitmentsOverview,
)

/**
 * Loans and recurring commitments (subscriptions, loan installments, statement dues).
 *
 * Owns this section's extra reads: commitments, their source transactions outside the
 * period, and credit-card payments that settle a statement due in the period — each with
 * evidence added through [evidenceSource].
 */
class CommitmentsDashboardProjection(
    private val financialTransactionRepository: FinancialTransactionRepository,
    private val commitmentRepository: CommitmentRepository,
    private val evidenceSource: DashboardEvidenceSource,
    private val sarEquivalentResolver: TransactionSarEquivalentResolver,
    private val paymentSchedules: PaymentScheduleSource = PaymentScheduleSource.NONE,
    private val loanMarks: LoanMarkStore = LoanMarkStore.NONE,
    /** Told of every loan as read, so an end the app found by itself is written in the decision log. */
    private val onLoansRead: (LoansOverview) -> Unit = {},
    private val names: DueNames = DueNames.PLAIN,
) {
    suspend fun build(
        context: DashboardProjectionContext,
        creditFacilities: CreditFacilitiesOverview,
        accountBalances: List<AccountBalance> = emptyList(),
    ): CommitmentsDashboardSection = with(context) {
        val commitments = commitmentRepository.listAll()
        val commitmentSourceTransactions = commitments.mapNotNull { commitment ->
            if (commitment.sourceTransactionId in transactionIds) {
                null
            } else {
                financialTransactionRepository.getById(commitment.sourceTransactionId)
            }
        }
        val loansOverview = LoanOverviewBuilder.build(
            salaryPeriod = period,
            loans = loans,
            transactions = transactions,
            parsedRecords = parsedRecords,
            rawSmsById = rawSmsById,
            primaryCurrency = primaryCurrency,
            sarEquivalents = sarEquivalents,
            zoneId = zoneId,
            displayLocale = displayLocale,
            repayments = if (loans.isEmpty()) emptyList() else
                financialTransactionRepository.listByTypes(listOf(FinancialTransactionType.LOAN_REPAYMENT, FinancialTransactionType.ADJUSTMENT)),
            marks = loanMarks.load(),
            today = today,
        )
        if (period == FinancialPeriodPolicy.periodContaining(today)) onLoansRead(loansOverview)
        val creditCardPaymentTransactions = creditFacilityPaymentTransactionsOutsidePeriod(context, creditFacilities)
        val paymentHistory = recurringPaymentHistory(context, commitments.any { it.recurrence != null })
        // A financing paid off by transfer, at any time: its commitment has nothing left to pay.
        val settlements = if (commitments.isEmpty()) emptyList() else
            financialTransactionRepository.listByTypes(listOf(FinancialTransactionType.LOAN_REPAYMENT))
                .filter(com.baraa.masroof.domain.rules.FinanceCompanyPolicy::isSettlement)
        val additional = (commitmentSourceTransactions + creditCardPaymentTransactions + paymentHistory + settlements).distinctBy { it.id }
        val expanded = evidenceSource.extend(context.evidence, additional)
        val additionalSarEquivalents = sarEquivalentResolver.resolve(additional, expanded.parsedRecords, expanded.rawSmsById, primaryCurrency).sarAmounts()
        val commitmentTransactions = buildList {
            addAll(transactions)
            addAll(commitmentSourceTransactions)
            addAll(creditCardPaymentTransactions)
        }.distinctBy { it.id }
        val recordsById = expanded.parsedRecords.associateBy { it.event.id }
        CommitmentsDashboardSection(
            loansOverview = loansOverview,
            transactionLoanInvolvement = LoanRepaymentAttribution.buildInvolvementIndex(
                transactions = transactions,
                parsedRecords = parsedRecords,
            ),
            commitmentsOverview = CommitmentsOverviewBuilder.build(
                salaryPeriod = period,
                commitments = commitments,
                creditFacilities = creditFacilities,
                loansOverview = loansOverview,
                transactions = commitmentTransactions,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents + additionalSarEquivalents,
                zoneId = zoneId,
                paymentIdentities = (commitmentTransactions + paymentHistory + settlements)
                    .associate { tx -> tx.id to CommitmentPaymentIdentity.from(tx, recordsById) },
                accountBalances = accountBalances,
                paymentHistory = paymentHistory,
                settlements = settlements,
                scheduledPayments = scheduledPayments(context),
                names = ownNames(context),
            ),
        )
    }

    /** The owner's own name for a card or an account wins over the bank's name and the digits. */
    private fun ownNames(context: DashboardProjectionContext): DueNames = object : DueNames by names {
        override fun card(bank: com.baraa.masroof.domain.model.Bank, last4: String): String =
            context.cardRegistry.firstOrNull { it.bank == bank && it.last4 == last4 }?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: names.card(bank, last4)
        override fun account(bank: com.baraa.masroof.domain.model.Bank, last4: String): String =
            context.ownedAccounts.firstOrNull { it.bank == bank && it.maskedNumber.endsWith(last4) }?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: names.account(bank, last4)
    }

    /**
     * The stored schedules against the movements around their dates. Movements are read from [SCHEDULE_LOOKBACK_DAYS]
     * before the period (a payment later than that is taken as settled), and from the purchase day of a pay-later
     * order whose number of payments is still to be told from its first debit.
     */
    private suspend fun scheduledPayments(context: DashboardProjectionContext): List<ScheduledPaymentState> {
        val schedules = runCatching { paymentSchedules.all() }
            .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }
        if (schedules.isEmpty()) return emptyList()
        val since = context.period.startDate.minusDays(SCHEDULE_LOOKBACK_DAYS)
        val live = schedules.filter { schedule -> schedule.payments.any { !it.dueDate.isBefore(since) } }
        if (live.isEmpty()) return emptyList()
        val firstUnresolved = live.filter { !it.confirmed }.mapNotNull { schedule -> schedule.payments.minOfOrNull { it.dueDate } }.minOrNull()
        val from = listOfNotNull(since, firstUnresolved).min().minusDays(PaymentSchedules.EARLY_DAYS)
        val until = maxOf(context.period.endDateExclusive, context.today.plusDays(1)).plusDays(PaymentSchedules.LATE_DAYS)
        val movements = financialTransactionRepository.listOccurredBetween(
            FinancialPeriodPolicy.toInclusiveStartInstant(from, context.zoneId),
            FinancialPeriodPolicy.toInclusiveStartInstant(until, context.zoneId),
        )
        return PaymentSchedules.states(live, movements, context.zoneId, since, context.today)
    }

    /** Charges in the [HISTORY_DAYS] before the period: a subscription expects what it last cost. */
    private suspend fun recurringPaymentHistory(context: DashboardProjectionContext, needed: Boolean): List<FinancialTransaction> {
        if (!needed) return emptyList()
        val start = FinancialPeriodPolicy.toInclusiveStartInstant(context.period.startDate, context.zoneId)
        return financialTransactionRepository.listByTypesOccurredBetween(
            listOf(FinancialTransactionType.EXPENSE, FinancialTransactionType.FEE, FinancialTransactionType.BILL_PAYMENT),
            start.minus(java.time.Duration.ofDays(HISTORY_DAYS)), start,
        ).filter { it.id !in context.transactionIds }
    }

    private companion object {
        const val HISTORY_DAYS = 70L
        const val SCHEDULE_LOOKBACK_DAYS = com.baraa.masroof.application.commitment.PaymentScheduleBook.LOOKBACK_DAYS
    }

    private suspend fun creditFacilityPaymentTransactionsOutsidePeriod(
        context: DashboardProjectionContext,
        creditFacilities: CreditFacilitiesOverview,
    ): List<FinancialTransaction> {
        val relevantFacilities = creditFacilities.facilities.filter { facility ->
            val due = facility.facilityDue ?: return@filter false
            CommitmentsOverviewBuilder.isStatementDueInPeriod(due, context.period, context.zoneId)
        }
        if (relevantFacilities.isEmpty()) return emptyList()

        val earliestDueUpdate = relevantFacilities.mapNotNull { it.facilityDue?.updatedAt }.min()
        val creditCardPayments = financialTransactionRepository.listByTypesOccurredSince(
            types = listOf(FinancialTransactionType.CREDIT_CARD_PAYMENT),
            startInclusive = earliestDueUpdate,
        )
        return relevantFacilities.flatMap { facility ->
            val due = facility.facilityDue ?: return@flatMap emptyList()
            creditCardPayments.filter { transaction ->
                transaction.id !in context.transactionIds && facility.isPaymentToward(due, transaction)
            }
        }.distinctBy { it.id }
    }
}
