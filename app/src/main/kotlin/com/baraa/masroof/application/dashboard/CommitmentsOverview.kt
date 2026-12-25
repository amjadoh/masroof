package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.commitment.CommitmentPauseTransitions
import com.baraa.masroof.application.commitment.ScheduledPaymentState
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Commitment
import com.baraa.masroof.domain.model.CommitmentRecurrence
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth

enum class CommitmentPaymentStatus {
    PAID,
    UNPAID,
    /** Its date passed and no message says it was paid or that it is late ([ScheduledPaymentState.unseen]): shown, never owed. */
    UNSEEN,
}

enum class CommitmentDashboardSource {
    USER,
    CREDIT_CARD,
    LOAN,
    /** A bank account with a negative balance: the shortfall to pay back. */
    ACCOUNT_OVERDRAFT,
    /** One dated payment of a payment schedule: a financing typed in by hand, or a pay-later order. */
    SCHEDULE,
}

data class CommitmentDashboardRow(
    val key: String,
    val source: CommitmentDashboardSource,
    val displayName: String,
    val amount: Money,
    val expectedDate: LocalDate?,
    val status: CommitmentPaymentStatus,
    val userCommitmentId: String? = null,
    val creditFacilityKey: String? = null,
    val loanKey: String? = null,
    val paymentTransactionId: String? = null,
    val paymentMatchIssue: CommitmentMatchIssue? = null,
    /** `bankId:maskedNumber` for [CommitmentDashboardSource.ACCOUNT_OVERDRAFT]. */
    val accountKey: String? = null,
    /** A subscription whose last charge moved by at least [PRICE_CHANGE_SHARE] from the one before: that earlier amount. */
    val previousAmount: Money? = null,
    /** For [CommitmentDashboardSource.ACCOUNT_OVERDRAFT]: the day of the reference balance the shortfall was worked out from. */
    val referenceAsOf: LocalDate? = null,
    /** For [CommitmentDashboardSource.SCHEDULE]: the schedule, this payment's number, how many it has, and what is left of it. */
    val scheduleId: String? = null,
    val installmentNumber: Int? = null,
    val installmentCount: Int? = null,
    val scheduleRemaining: Money? = null,
    /** False while the amount or the number of payments is worked out, not stated. */
    val scheduleConfirmed: Boolean = true,
    /** Card spending no statement asks for yet: an estimate until the bank's statement says it. */
    val beforeStatement: Boolean = false,
    /** The loan or the whole schedule ended with this payment. */
    val paidOff: Boolean = false,
) {
    /** Calendar days from [today] to the expected date: 0 today, 1 tomorrow, negative when late; null without a date. */
    fun daysUntil(today: LocalDate): Long? = expectedDate?.let { java.time.temporal.ChronoUnit.DAYS.between(today, it) }
}

/** What is still to pay comes first, nearest date first; undated rows and paid rows follow. Ties keep name order. */
internal val DISPLAY_ORDER = compareBy<CommitmentDashboardRow> { listOf(CommitmentPaymentStatus.UNPAID, CommitmentPaymentStatus.UNSEEN, CommitmentPaymentStatus.PAID).indexOf(it.status) }
    .thenBy { it.expectedDate == null }.thenBy { it.expectedDate }.thenBy { it.displayName.lowercase() }

/** A transfer to the lender ends the financing only when it is more than this many installments. */
internal val PAYOFF_INSTALLMENTS = BigDecimal("2")

/** A recurring charge that moves by less than this share (exchange rate noise) is not a price change. */
internal val PRICE_CHANGE_SHARE = BigDecimal("0.10")

data class CommitmentsOverview(
    val rows: List<CommitmentDashboardRow>,
    val total: Money,
    val paid: Money,
    val remaining: Money,
    val currency: Currency,
) {
    val hasContent: Boolean get() = rows.isNotEmpty()

    companion object {
        fun empty(currency: Currency = Currency.SAR): CommitmentsOverview {
            val zero = Money.zero(currency)
            return CommitmentsOverview(
                rows = emptyList(),
                total = zero,
                paid = zero,
                remaining = zero,
                currency = currency,
            )
        }
    }
}

object CommitmentsOverviewBuilder {
    fun build(
        salaryPeriod: FinancialPeriod,
        commitments: List<Commitment>,
        creditFacilities: CreditFacilitiesOverview,
        loansOverview: LoansOverview,
        transactions: List<FinancialTransaction>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        zoneId: ZoneId,
        paymentIdentities: Map<String, CommitmentPaymentIdentity> = emptyMap(),
        accountBalances: List<AccountBalance> = emptyList(),
        /** Charges before the period, so a subscription expects what it last cost (bank fees included). */
        paymentHistory: List<FinancialTransaction> = emptyList(),
        /** Transfers that paid a financing off ([FinanceCompanyPolicy.SETTLEMENT]), from any time: they close its commitment. */
        settlements: List<FinancialTransaction> = emptyList(),
        /** Every payment of the stored payment schedules, with what the movements show about it. */
        scheduledPayments: List<ScheduledPaymentState> = emptyList(),
        names: DueNames = DueNames.PLAIN,
        /** When given, the period that holds it also carries a card's due that is late from an earlier one. */
        today: LocalDate? = null,
    ): CommitmentsOverview {
        val sources = transactions.associateBy { it.id }
        val start = FinancialPeriodPolicy.toInclusiveStartInstant(salaryPeriod.startDate, zoneId)
        val visibleCommitments = commitments.filter { isCommitmentVisibleInPeriod(it, salaryPeriod, zoneId) }
            .filter { occurrencesInPeriod(it, salaryPeriod).isNotEmpty() }
            // A financing paid off before this period has nothing left to pay.
            .filterNot { commitment ->
                settlements.any { paidOff ->
                    // A transfer of one installment's size is that month's installment, and one of up to two
                    // installments is a late month caught up or an installment with its fee: only more than that
                    // ends the financing. A transfer from before the commitment was written closed an older one.
                    paidOff.occurredAt < start && FinanceCompanyPolicy.isSettlement(paidOff) &&
                        paidOff.occurredAt >= FinancialPeriodPolicy.toInclusiveStartInstant(commitment.transactionDate, zoneId) &&
                        paidOff.amount.currency == commitment.amount.currency &&
                        paidOff.amount.amount > commitment.amount.amount.multiply(PAYOFF_INSTALLMENTS) &&
                        matchesCommitmentPayment(paidOff, commitment, primaryCurrency, sarEquivalents,
                            source = sources[commitment.sourceTransactionId], identities = paymentIdentities)
                }
            }.sortedBy { it.id }
        val end = FinancialPeriodPolicy.toExclusiveEndInstant(salaryPeriod.endDateExclusive, zoneId)
        val owners = transactions.filter { it.occurredAt >= start && it.occurredAt < end }.associate { tx ->
            val matching = visibleCommitments.filter { c -> matchesCommitmentPayment(tx, c, primaryCurrency, sarEquivalents,
                source = sources[c.sourceTransactionId], identities = paymentIdentities) }
            val exact = matching.filter { it.sourceTransactionId == tx.id }
            tx.id to exact.ifEmpty { matching }
        }
        val rows = buildList {
            visibleCommitments.forEach { commitment ->
                val allowed = owners.filterValues { it.size == 1 && it.single().id == commitment.id }.keys
                val ambiguous = owners.values.any { it.size > 1 && it.any { c -> c.id == commitment.id } }
                val charges = if (commitment.recurrence == null) emptyList() else
                    recentCharges(commitment, paymentHistory + transactions, end, primaryCurrency, sarEquivalents,
                        sources[commitment.sourceTransactionId], paymentIdentities)
                addAll(buildUserRows(commitment, salaryPeriod, transactions, primaryCurrency, sarEquivalents, zoneId,
                    allowed, ambiguous, commitment.sourceTransactionId in sources, charges))
            }
            addAll(
                buildCreditCardRows(
                    creditFacilities = creditFacilities,
                    salaryPeriod = salaryPeriod,
                    transactions = transactions,
                    primaryCurrency = primaryCurrency,
                    sarEquivalents = sarEquivalents,
                    zoneId = zoneId,
                    names = names,
                    today = today,
                ),
            )
            addAll(buildLoanRows(loansOverview, salaryPeriod, zoneId, names))
            addAll(buildOverdraftRows(accountBalances, primaryCurrency, names))
            addAll(buildScheduleRows(scheduledPayments, salaryPeriod, primaryCurrency))
        }.sortedWith(DISPLAY_ORDER)

        if (rows.isEmpty()) {
            return CommitmentsOverview.empty(primaryCurrency)
        }

        var total = BigDecimal.ZERO.setScale(Money.SCALE, RoundingMode.HALF_EVEN)
        var paid = BigDecimal.ZERO.setScale(Money.SCALE, RoundingMode.HALF_EVEN)
        rows.filter { it.status != CommitmentPaymentStatus.UNSEEN }.forEach { row ->
            total = total.add(row.amount.amount)
            if (row.status == CommitmentPaymentStatus.PAID) {
                paid = paid.add(row.amount.amount)
            }
        }
        val remaining = total.subtract(paid).setScale(Money.SCALE, RoundingMode.HALF_EVEN)
        val totalMoney = Money(total, primaryCurrency)
        val paidMoney = Money(paid, primaryCurrency)
        return CommitmentsOverview(
            rows = rows,
            total = totalMoney,
            paid = paidMoney,
            remaining = Money(remaining, primaryCurrency),
            currency = primaryCurrency,
        )
    }

    /**
     * A schedule's payments that fall in the period, and the unpaid ones before it (they are late, not gone).
     * A paid payment shows what was actually taken. One with no sign either way shows in its own period only.
     */
    internal fun buildScheduleRows(states: List<ScheduledPaymentState>, salaryPeriod: FinancialPeriod,
        primaryCurrency: Currency): List<CommitmentDashboardRow> =
        states.filter { it.amount.currency == primaryCurrency && it.payment.dueDate.isBefore(salaryPeriod.endDateExclusive) }
            .filter { state -> if (state.paid || state.unseen) !state.payment.dueDate.isBefore(salaryPeriod.startDate) else true }
            .map { state ->
                CommitmentDashboardRow(
                    key = "schedule:${state.schedule.id}#${state.payment.number}",
                    source = CommitmentDashboardSource.SCHEDULE,
                    displayName = state.schedule.name,
                    amount = state.amount,
                    expectedDate = state.payment.dueDate,
                    status = when {
                        state.paid -> CommitmentPaymentStatus.PAID
                        state.unseen -> CommitmentPaymentStatus.UNSEEN
                        else -> CommitmentPaymentStatus.UNPAID
                    },
                    paymentTransactionId = state.paidBy?.id,
                    accountKey = state.schedule.accountKey,
                    scheduleId = state.schedule.id,
                    installmentNumber = state.payment.number,
                    installmentCount = state.count,
                    scheduleRemaining = state.remaining,
                    scheduleConfirmed = state.schedule.confirmed,
                    paidOff = state.paid && state.remaining.amount.signum() == 0 && states.none { it.unseen && it.schedule.id == state.schedule.id },
                )
            }

    /** Each overdrawn account is a commitment for its shortfall until its balance is back to zero. */
    internal fun buildOverdraftRows(balances: List<AccountBalance>, primaryCurrency: Currency, names: DueNames = DueNames.PLAIN): List<CommitmentDashboardRow> =
        balances.filter { it.balance.amount.signum() < 0 && it.balance.currency == primaryCurrency }.map { balance ->
            CommitmentDashboardRow(
                key = "overdraft:${balance.bank.id}:${balance.maskedNumber}",
                source = CommitmentDashboardSource.ACCOUNT_OVERDRAFT,
                displayName = names.account(balance.bank, balance.maskedNumber.takeLast(4)),
                amount = Money(balance.balance.amount.negate().setScale(Money.SCALE, RoundingMode.HALF_EVEN), primaryCurrency),
                expectedDate = null,
                status = CommitmentPaymentStatus.UNPAID,
                accountKey = "${balance.bank.id}:${balance.maskedNumber}",
                referenceAsOf = balance.asOfDate,
            )
        }

    private fun buildUserRows(
        commitment: Commitment,
        salaryPeriod: FinancialPeriod,
        transactions: List<FinancialTransaction>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        zoneId: ZoneId,
        allowedPaymentIds: Set<String>,
        ambiguous: Boolean,
        hasSource: Boolean,
        charges: List<Pair<Instant, Money>> = emptyList(),
    ): List<CommitmentDashboardRow> {
        val occurrences = occurrencesInPeriod(commitment, salaryPeriod)
        if (occurrences.isEmpty()) return emptyList()
        // A subscription expects what it last cost, fees included, so a changed plan or rate needs no edit.
        // An amount the user saved after the last charge wins until the next charge arrives.
        val lastCharge = charges.lastOrNull()?.takeIf { (at, _) -> at > commitment.updatedAt }?.second
        val previousAmount = charges.takeLast(2).takeIf { it.size == 2 }?.let { (before, last) ->
            before.second.takeIf { priceChanged(it, last.second) }
        }
        val expectedAmount = lastCharge ?: resolveMoney(
            amount = commitment.amount,
            primaryCurrency = primaryCurrency,
            sarEquivalents = sarEquivalents,
            sourceTransactionId = commitment.sourceTransactionId,
            transactions = transactions,
        ) ?: return emptyList()
        val matchedPayments = collectMatchingPayments(
            salaryPeriod = salaryPeriod,
            transactions = transactions,
            primaryCurrency = primaryCurrency,
            sarEquivalents = sarEquivalents,
            zoneId = zoneId,
            allowedPaymentIds = allowedPaymentIds,
        )
        val paidOccurrenceCount = matchedPayments.size
        // Recurring payments may exceed the scheduled occurrences within one salary period.
        val rowCount = if (commitment.recurrence == null) {
            occurrences.size
        } else {
            maxOf(occurrences.size, matchedPayments.size)
        }
        val dueDateRowIndex = recurringDueDateRowIndex(commitment, occurrences, paidOccurrenceCount, salaryPeriod)
        return List(rowCount) { index ->
            val occurrence = occurrences.getOrNull(index)
            val isPaid = index < paidOccurrenceCount
            val matchedPayment = matchedPayments.getOrNull(index)
            val rowAmount = if (isPaid && matchedPayment != null) {
                matchedPayment.amount
            } else {
                expectedAmount
            }
            val rowDate = if (isPaid && matchedPayment != null) {
                matchedPayment.occurredAt.atZone(zoneId).toLocalDate()
            } else {
                // dueDate is one fixed calendar date; a recurring commitment shows it once, on the unpaid
                // occurrence whose cycle holds it.
                commitment.dueDate?.takeIf { commitment.recurrence == null || index == dueDateRowIndex }
                    ?: occurrence
            }
            CommitmentDashboardRow(
                key = if (matchedPayment != null) {
                    "user:${commitment.id}:payment:${matchedPayment.transactionId}"
                } else {
                    "user:${commitment.id}:$occurrence"
                },
                source = CommitmentDashboardSource.USER,
                displayName = commitment.name,
                amount = rowAmount,
                expectedDate = rowDate,
                status = if (isPaid) {
                    CommitmentPaymentStatus.PAID
                } else {
                    CommitmentPaymentStatus.UNPAID
                },
                userCommitmentId = commitment.id,
                paymentTransactionId = matchedPayment?.transactionId,
                previousAmount = previousAmount,
                paymentMatchIssue = when {
                    isPaid -> null
                    ambiguous -> CommitmentMatchIssue.AMBIGUOUS_PAYMENT
                    !hasSource -> CommitmentMatchIssue.MISSING_SOURCE
                    else -> null
                },
            )
        }
    }

    /** Charges of [commitment] that happened before [before], oldest first, in the primary currency. */
    private fun recentCharges(
        commitment: Commitment,
        transactions: List<FinancialTransaction>,
        before: Instant,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        source: FinancialTransaction?,
        identities: Map<String, CommitmentPaymentIdentity>,
    ): List<Pair<Instant, Money>> = transactions.asSequence()
        .filter { it.occurredAt < before }
        .distinctBy { it.id }
        .filter { matchesCommitmentPayment(it, commitment, primaryCurrency, sarEquivalents, source, identities) }
        .sortedBy { it.occurredAt }
        .mapNotNull { tx -> TransactionAmountResolver.effectiveAmount(tx, primaryCurrency, sarEquivalents)?.let { tx.occurredAt to it } }
        .filter { it.second.currency == primaryCurrency }
        .toList()

    internal fun priceChanged(before: Money, after: Money): Boolean {
        if (before.currency != after.currency || before.amount.signum() <= 0) return false
        val change = after.amount.subtract(before.amount).abs()
        return change >= before.amount.multiply(PRICE_CHANGE_SHARE)
    }

    private fun buildCreditCardRows(
        creditFacilities: CreditFacilitiesOverview,
        salaryPeriod: FinancialPeriod,
        transactions: List<FinancialTransaction>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        zoneId: ZoneId,
        names: DueNames,
        today: LocalDate?,
    ): List<CommitmentDashboardRow> =
        creditFacilities.facilities.mapNotNull { facility ->
            val due = facility.beforeClose?.takeIf { isStatementDueInPeriod(it, salaryPeriod, zoneId) } ?: return@mapNotNull null
            CommitmentDashboardRow(
                key = facility.dueKey(closing = due.dueDate),
                source = CommitmentDashboardSource.CREDIT_CARD,
                displayName = names.afterStatement(names.card(facility.bank, facility.primaryLast4)),
                amount = due.amount,
                expectedDate = due.dueDate,
                status = CommitmentPaymentStatus.UNPAID,
                creditFacilityKey = "${facility.bank.id}:${facility.primaryLast4}",
                beforeStatement = true,
            )
        } + creditFacilities.facilities.mapNotNull { facility ->
            val due = facility.facilityDue ?: return@mapNotNull null
            if (!isAskedForIn(facility, salaryPeriod, zoneId, today)) return@mapNotNull null
            // What is left of a statement in another currency was worked out in that currency; a rate of the day must not call it paid.
            val left = facility.statementLeft
            val paid = left?.amount?.signum() == 0 || (left == null || left.currency == primaryCurrency) && hasSatisfiedFacilityDue(
                facility = facility,
                due = due,
                transactions = transactions,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents,
            )
            CommitmentDashboardRow(
                key = facility.dueKey(),
                source = CommitmentDashboardSource.CREDIT_CARD,
                displayName = names.card(facility.bank, facility.primaryLast4),
                // Part of it paid: only the rest is still to pay, and what came after the statement stands in its own row.
                amount = if (paid) due.amount else facility.statementLeft?.takeIf { it.amount.signum() > 0 } ?: due.amount,
                expectedDate = due.dueDate,
                status = if (paid) CommitmentPaymentStatus.PAID else CommitmentPaymentStatus.UNPAID,
                creditFacilityKey = "${facility.bank.id}:${facility.primaryLast4}",
            )
        }

    /**
     * Whether the due of [facility] stands in [salaryPeriod]: its date is in it, or the date passed before it while
     * something is still to pay. Such a late due keeps its own old date, in the period that holds [today] only.
     */
    internal fun isAskedForIn(
        facility: CreditFacilityOverview,
        salaryPeriod: FinancialPeriod,
        zoneId: ZoneId,
        today: LocalDate?,
    ): Boolean {
        val due = facility.facilityDue ?: return false
        if (isStatementDueInPeriod(due, salaryPeriod, zoneId)) return true
        return today != null && isDateInPeriod(today, salaryPeriod) && due.dueDate?.isBefore(salaryPeriod.startDate) == true &&
            (facility.statementLeft ?: due.amount).amount.signum() > 0
    }

    private fun isStatementDueInPeriod(
        due: StatementDueSnapshot,
        salaryPeriod: FinancialPeriod,
        zoneId: ZoneId,
    ): Boolean {
        val dueDate = due.dueDate ?: due.updatedAt.atZone(zoneId).toLocalDate()
        return isDateInPeriod(dueDate, salaryPeriod)
    }

    private fun hasSatisfiedFacilityDue(
        facility: CreditFacilityOverview,
        due: StatementDueSnapshot,
        transactions: List<FinancialTransaction>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
    ): Boolean {
        val paid = transactions.fold(Money.zero(primaryCurrency)) { total, transaction ->
            if (!facility.isPaymentToward(due, transaction)) {
                total
            } else {
                val amount = TransactionAmountResolver.effectiveAmount(
                    tx = transaction,
                    primaryCurrency = primaryCurrency,
                    sarEquivalents = sarEquivalents,
                )
                if (amount == null) total else total + amount
            }
        }
        return paid.covers(due.amount)
    }

    private fun buildLoanRows(
        loansOverview: LoansOverview,
        salaryPeriod: FinancialPeriod,
        zoneId: ZoneId,
        names: DueNames,
    ): List<CommitmentDashboardRow> =
        loansOverview.loans.flatMap { loan -> loanRows(loan, salaryPeriod, zoneId, names) }

    private fun loanRows(loan: LoanOverview, salaryPeriod: FinancialPeriod, zoneId: ZoneId, names: DueNames): List<CommitmentDashboardRow> {
        val key = "loan:${loan.bank.id}:${loan.loanType.name}"
        val name = if (loan.displayLabel == RegistryDisplayLabels.loanTypeLabel(loan.loanType)) names.loan(loan.bank, loan.loanType) else loan.displayLabel
        fun row(key: String, amount: Money, on: LocalDate?, paid: Boolean) = CommitmentDashboardRow(
            key = key, source = CommitmentDashboardSource.LOAN, displayName = name, amount = amount, expectedDate = on,
            status = if (paid) CommitmentPaymentStatus.PAID else CommitmentPaymentStatus.UNPAID,
            loanKey = "${loan.bank.id}:${loan.loanType.name}", paidOff = paid && loan.end != null,
        )
        val paid = loan.salaryPeriodPayment.amount.takeIf { it.signum() > 0 }
            ?.let { row(key, Money(it, loan.salaryPeriodPayment.currency), null, paid = true) }
        // Over: what was paid this period still shows, and nothing is left to pay.
        if (loan.end != null || loan.remainingBalance?.amount?.signum() == 0) return listOfNotNull(paid)
        val dues = loan.dues
        if (dues != null) {
            // The first date ahead keeps the loan's own key; every other one has its day in its key, a date that passed
            // days ago and is not late yet and those of a period still to come included, so no two are ever the same row.
            val ahead = if (loan.asOf?.isBefore(salaryPeriod.startDate) == true) null else dues.firstOrNull { !it.late && !it.markedPaid && (loan.asOf == null || !it.on.isBefore(loan.asOf)) }
            return listOfNotNull(paid) + dues.map { due -> row(if (due !== ahead || paid != null) "$key#${due.on}" else key, due.amount, due.on, due.markedPaid) }
        }
        if (paid != null) return listOf(paid)
        if (looksQuiet(loan, salaryPeriod, zoneId)) return emptyList()
        val amount = loan.latestInstallmentAmount ?: return emptyList()
        // One installment alone is a guess at the next date: once it passes with nothing seen, no date is claimed.
        val next = nextLoanInstallmentDate(loan, salaryPeriod, zoneId)
            ?.takeUnless { loan.asOf != null && it.plusDays(LoanRhythm.GRACE_DAYS) <= loan.asOf }
        return listOf(row(key, amount, next, paid = false))
    }

    /**
     * A loan installment falls on the same day each month: the first monthly date after the latest installment
     * that is not before this period's start. Null without an installment date. Card and pay-later dues are not
     * loans; their dates come from each statement.
     */
    internal fun nextLoanInstallmentDate(loan: LoanOverview, salaryPeriod: FinancialPeriod, zoneId: ZoneId): LocalDate? {
        val last = loan.latestInstallmentAsOf?.atZone(zoneId)?.toLocalDate() ?: return null
        var months = 1L
        var next = last.plusMonths(months)
        while (next.isBefore(salaryPeriod.startDate)) { months++; next = last.plusMonths(months) }
        return next
    }

    /**
     * A loan with no known installment day that took nothing for [QUIET_AFTER_MONTHS] months before this period has no
     * date to show. It stays among the loans, and is never called late or over for its silence.
     */
    internal fun looksQuiet(loan: LoanOverview, salaryPeriod: FinancialPeriod, zoneId: ZoneId): Boolean {
        val last = loan.latestInstallmentAsOf?.atZone(zoneId)?.toLocalDate() ?: return false
        return last.plusMonths(QUIET_AFTER_MONTHS).isBefore(salaryPeriod.startDate)
    }

    /** Two missed monthly installments and a few days of slack. */
    private const val QUIET_AFTER_MONTHS = 3L

    internal fun isCommitmentVisibleInPeriod(
        commitment: Commitment,
        salaryPeriod: FinancialPeriod,
        zoneId: ZoneId,
    ): Boolean = CommitmentPauseTransitions.isVisibleInSalaryPeriod(commitment, salaryPeriod, zoneId)

    /**
     * The unpaid row a recurring commitment's fixed [Commitment.dueDate] replaces: the latest unpaid
     * occurrence on or before it, else the first unpaid occurrence. Null when the due date falls outside
     * [salaryPeriod] or no unpaid occurrence is left.
     */
    private fun recurringDueDateRowIndex(
        commitment: Commitment,
        occurrences: List<LocalDate>,
        paidOccurrenceCount: Int,
        salaryPeriod: FinancialPeriod,
    ): Int? {
        val dueDate = commitment.dueDate ?: return null
        if (commitment.recurrence == null || !isDateInPeriod(dueDate, salaryPeriod)) return null
        val unpaid = occurrences.indices.filter { it >= paidOccurrenceCount }
        if (unpaid.isEmpty()) return null
        return unpaid.lastOrNull { !occurrences[it].isAfter(dueDate) } ?: unpaid.first()
    }

    internal fun occurrencesInPeriod(
        commitment: Commitment,
        salaryPeriod: FinancialPeriod,
    ): List<LocalDate> {
        val anchor = commitment.transactionDate
        return when (commitment.recurrence) {
            null -> listOf(anchor).filter { isDateInPeriod(it, salaryPeriod) }
            CommitmentRecurrence.WEEKLY -> buildList {
                var occurrence = anchor
                while (occurrence.isBefore(salaryPeriod.startDate)) {
                    occurrence = occurrence.plusWeeks(1)
                }
                while (isDateInPeriod(occurrence, salaryPeriod)) {
                    add(occurrence)
                    occurrence = occurrence.plusWeeks(1)
                }
            }
            CommitmentRecurrence.MONTHLY -> occurrencesForMonths(
                anchor = anchor,
                start = salaryPeriod.startDate,
                endExclusive = salaryPeriod.endDateExclusive,
                monthStep = 1,
            )
            CommitmentRecurrence.YEARLY -> occurrencesForMonths(
                anchor = anchor,
                start = salaryPeriod.startDate,
                endExclusive = salaryPeriod.endDateExclusive,
                monthStep = 12,
            )
        }
    }

    private fun occurrencesForMonths(
        anchor: LocalDate,
        start: LocalDate,
        endExclusive: LocalDate,
        monthStep: Long,
    ): List<LocalDate> = buildList {
        var month = YearMonth.from(start)
        val endMonth = YearMonth.from(endExclusive.minusDays(1))
        while (!month.isAfter(endMonth)) {
            val monthOffset = (month.year - anchor.year) * 12L + month.monthValue - anchor.monthValue
            if (monthOffset >= 0 && monthOffset % monthStep == 0L) {
                val occurrence = month.atDay(minOf(anchor.dayOfMonth, month.lengthOfMonth()))
                if (isDateInPeriod(occurrence, FinancialPeriod(start, endExclusive))) {
                    add(occurrence)
                }
            }
            month = month.plusMonths(1)
        }
    }

    private fun isDateInPeriod(
        date: LocalDate,
        salaryPeriod: FinancialPeriod,
    ): Boolean {
        val anchorDate = date
        return !anchorDate.isBefore(salaryPeriod.startDate) &&
            anchorDate.isBefore(salaryPeriod.endDateExclusive)
    }

    private data class MatchedCommitmentPayment(
        val transactionId: String,
        val occurredAt: Instant,
        val amount: Money,
    )

    private fun collectMatchingPayments(
        salaryPeriod: FinancialPeriod,
        transactions: List<FinancialTransaction>,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        zoneId: ZoneId,
        allowedPaymentIds: Set<String>,
    ): List<MatchedCommitmentPayment> {
        val periodStart = FinancialPeriodPolicy.toInclusiveStartInstant(salaryPeriod.startDate, zoneId)
        val periodEnd = FinancialPeriodPolicy.toExclusiveEndInstant(salaryPeriod.endDateExclusive, zoneId)
        val matched = mutableListOf<MatchedCommitmentPayment>()
        transactions.forEach { tx ->
            if (tx.occurredAt < periodStart || tx.occurredAt >= periodEnd) return@forEach
            if (tx.id !in allowedPaymentIds) return@forEach
            val paymentAmount = TransactionAmountResolver.effectiveAmount(
                tx = tx,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents,
            ) ?: return@forEach
            matched.add(MatchedCommitmentPayment(transactionId = tx.id, occurredAt = tx.occurredAt, amount = paymentAmount))
        }
        return matched.sortedBy { it.occurredAt }
    }

    internal fun matchesCommitmentPayment(
        transaction: FinancialTransaction,
        commitment: Commitment,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        source: FinancialTransaction? = null,
        identities: Map<String, CommitmentPaymentIdentity> = emptyMap(),
    ): Boolean {
        if (!CommitmentPaymentIdentity.supports(transaction)) return false
        val txAmount = TransactionAmountResolver.effectiveAmount(
            tx = transaction,
            primaryCurrency = primaryCurrency,
            sarEquivalents = sarEquivalents,
        ) ?: return false
        if (txAmount.amount.signum() <= 0) return false
        if (transaction.id == commitment.sourceTransactionId) return true
        val expected = identities[commitment.sourceTransactionId]
            ?: source?.let(CommitmentPaymentIdentity::from)
            ?: CommitmentPaymentIdentity(setOf(CommitmentPaymentIdentity.normalize(commitment.name)).filter(String::isNotEmpty).toSet())
        val actual = identities[transaction.id] ?: CommitmentPaymentIdentity.from(transaction)
        return expected.matches(actual)
    }

    private fun resolveMoney(
        amount: Money,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
        sourceTransactionId: String,
        transactions: List<FinancialTransaction>,
    ): Money? {
        if (amount.currency == primaryCurrency) {
            return amount
        }
        val sourceTx = transactions.find { it.id == sourceTransactionId }
        if (sourceTx != null) {
            if (sourceTx.amount.currency != amount.currency) return null
            val sourceSar = TransactionAmountResolver.effectiveAmount(
                tx = sourceTx,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents,
            ) ?: return null
            if (sourceTx.amount.amount.signum() == 0) return null
            // One rounding at the end; a rounded ratio skews the result (20/30 of 112.50 gave 75.38).
            return Money(
                sourceSar.amount.multiply(amount.amount)
                    .divide(sourceTx.amount.amount, Money.SCALE, RoundingMode.HALF_EVEN),
                primaryCurrency,
            )
        }
        return sarEquivalents[sourceTransactionId]
    }
}
