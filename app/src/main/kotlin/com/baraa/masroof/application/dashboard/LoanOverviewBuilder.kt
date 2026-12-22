package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.LoanRegistryEntry
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object LoanOverviewBuilder {
    fun build(
        salaryPeriod: FinancialPeriod,
        loans: List<LoanRegistryEntry>,
        transactions: List<FinancialTransaction>,
        parsedRecords: List<ParsedEventRecord>,
        rawSmsById: Map<String, RawSms>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        zoneId: ZoneId,
        displayLocale: Locale = Locale.forLanguageTag(AppLocale.TAG_AR),
        /** Every recorded payment to a loan, from any time: what a finished loan shows as paid. */
        repayments: List<FinancialTransaction> = emptyList(),
        /** The owner's own «سددته كامل». */
        closures: List<LoanClosure> = emptyList(),
    ): LoansOverview {
        val ownedLoans = loans.filter { it.ownership == OwnershipStatus.OWNED }
        if (ownedLoans.isEmpty()) {
            return LoansOverview(
                loans = emptyList(),
                salaryPeriodLabel = null,
                currency = primaryCurrency,
            )
        }

        val periodStart = FinancialPeriodPolicy.toInclusiveStartInstant(salaryPeriod.startDate, zoneId)
        val periodEnd = FinancialPeriodPolicy.toExclusiveEndInstant(salaryPeriod.endDateExclusive, zoneId)
        val periodLabel = DateTimeFormatter.ofPattern("d MMMM", displayLocale).format(salaryPeriod.startDate)
        val parsedRecordsById = parsedRecords.associateBy { it.event.id }

        val current = mutableListOf<LoanOverview>()
        val finished = mutableListOf<LoanOverview>()
        for (loan in ownedLoans) {
            val facts = facts(loan, parsedRecords, rawSmsById, zoneId).filter { it.at.isBefore(periodEnd) }
            fun isPayment(tx: FinancialTransaction) = LoanRepaymentAttribution.matchesLoan(tx, parsedRecordsById, loan.bank, loan.loanType)
            val payments = (repayments + transactions).distinctBy { it.id }.filter { it.occurredAt.isBefore(periodEnd) && isPayment(it) }
            val ends = facts.filter { it.installment && it.record.details.outstandingBalance?.amount?.signum() == 0 }
                .map { LoanEnd(it.at, it.at.atZone(zoneId).toLocalDate(), LoanEndReason.BANK_SAID_ZERO) } +
                closures.filter { it.bankId == loan.bank.id && it.loanType == loan.loanType && it.at.isBefore(periodEnd) }
                    .map { closure -> LoanEnd(lastPaymentAround(closure.at, facts, payments), closure.at.atZone(zoneId).toLocalDate(), LoanEndReason.OWNER_SAID, closure) }
            for (span in LoanLifecycle.spans(facts.map { it.at } + payments.map { it.occurredAt }, ends)) {
                val overview = overview(loan, span, facts.filter { span.holds(it.at) }, payments.filter { span.holds(it.occurredAt) },
                    periodStart, primaryCurrency, sarEquivalents, periodLabel)
                // The period a loan ends in still shows it, as paid off. From the next one it is only in the archive.
                if (span.end != null && span.end.at.isBefore(periodStart)) finished += overview else current += overview
            }
        }
        return LoansOverview(
            // One running loan per bank and type: a life that ended this period gives way to the one opened after it.
            loans = current.groupBy { it.bank to it.loanType }.values.map { lives -> lives.firstOrNull { it.end == null } ?: lives.maxBy { it.end!!.at } }
                .sortedBy { it.displayLabel },
            salaryPeriodLabel = periodLabel,
            currency = primaryCurrency,
            finished = (finished + current.groupBy { it.bank to it.loanType }.values.filter { lives -> lives.size > 1 }
                .flatMap { lives -> val shown = lives.firstOrNull { it.end == null } ?: lives.maxBy { it.end!!.at }; lives - shown })
                .sortedByDescending { it.end!!.at },
        )
    }

    private class LoanFact(val at: Instant, val record: ParsedEventRecord) {
        val installment: Boolean get() = record.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT
    }

    /**
     * The owner pays the last installment, presses «سددته كامل», and the bank's message about it arrives minutes later:
     * it belongs to the loan he just closed. A financing granted in those hours is a new one, and stops the wait.
     */
    private fun lastPaymentAround(closed: Instant, facts: List<LoanFact>, payments: List<FinancialTransaction>): Instant {
        val granted = facts.firstOrNull { !it.installment && it.at.isAfter(closed) }?.at
        val until = closed.plus(LATE_MESSAGE)
        return (facts.filter { it.installment }.map { it.at } + payments.map { it.occurredAt })
            .filter { it.isAfter(closed) && !it.isAfter(until) && (granted == null || it.isBefore(granted)) }.maxOrNull() ?: closed
    }

    private val LATE_MESSAGE: java.time.Duration = java.time.Duration.ofDays(1)

    /** Installments and grants of [loan] by their own dates: a message read late is still about its own day. */
    private fun facts(loan: LoanRegistryEntry, parsedRecords: List<ParsedEventRecord>, rawSmsById: Map<String, RawSms>, zoneId: ZoneId): List<LoanFact> =
        parsedRecords.filter { it.event.bank.id == loan.bank.id && it.details.loanType == loan.loanType &&
            (it.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT ||
                it.event.messageFamily == MessageFamily.NON_FINANCIAL && it.details.outstandingBalance != null) }
            .mapNotNull { record -> rawSmsById[record.event.rawSmsId]?.let { raw ->
                LoanFact(TransactionTiming.effectiveOccurredAt(event = record.event, occurredAtLocal = record.details.occurredAtLocal,
                    receivedAt = raw.receivedAt, zoneId = zoneId), record)
            } }.sortedBy { it.at }

    private fun overview(loan: LoanRegistryEntry, span: LoanSpan, facts: List<LoanFact>, payments: List<FinancialTransaction>,
        periodStart: Instant, currency: Currency, sarEquivalents: Map<String, Money>, periodLabel: String): LoanOverview {
        fun paid(rows: List<FinancialTransaction>) = rows.mapNotNull { tx ->
            TransactionAmountResolver.effectiveAmount(tx = tx, primaryCurrency = currency, sarEquivalents = sarEquivalents) }
            .fold(Money.zero(currency)) { sum, amount -> sum + amount }
        val stated = facts.lastOrNull { it.installment && it.record.details.outstandingBalance != null }
        val installment = facts.lastOrNull { it.installment && it.record.event.amount != null }
        return LoanOverview(
            bank = loan.bank,
            loanType = loan.loanType,
            displayLabel = loan.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: RegistryDisplayLabels.loanLabel(loan),
            // Nothing is left of a loan that is over, whatever its last message said.
            remainingBalance = if (span.end != null) Money.zero(currency) else stated?.record?.details?.outstandingBalance,
            remainingBalanceAsOf = span.end?.at ?: stated?.at,
            latestInstallmentAmount = installment?.record?.event?.amount,
            latestInstallmentAsOf = installment?.at,
            salaryPeriodPayment = SignedMoneyAmount.of(paid(payments.filter { !it.occurredAt.isBefore(periodStart) })),
            salaryPeriodLabel = periodLabel,
            principalLeft = if (span.end != null || stated != null) null else principalLeft(facts, currency),
            end = span.end,
            recordedPaid = paid(payments.filter { it.type == FinancialTransactionType.LOAN_REPAYMENT }),
        )
    }

    private fun principalLeft(facts: List<LoanFact>, currency: Currency): Money? {
        if (facts.none { !it.installment && it.record.details.outstandingBalance?.currency == currency }) return null
        // In time order: what is paid beyond the borrowed sum is that financing's profit, and never lowers a later one.
        var left = BigDecimal.ZERO
        for (fact in facts) {
            val change = if (!fact.installment) fact.record.details.outstandingBalance?.takeIf { it.currency == currency }?.amount
                else fact.record.event.amount?.takeIf { it.currency == currency && fact.record.event.parseStatus == ParseStatus.SUCCESS }?.amount?.negate()
            if (change != null) left = (left + change).max(BigDecimal.ZERO)
        }
        return Money.of(left.toPlainString(), currency)
    }
}
