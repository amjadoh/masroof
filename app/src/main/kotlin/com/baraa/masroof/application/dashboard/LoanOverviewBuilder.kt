package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.LoanRegistryEntry
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.domain.rules.LiabilityFundingLedger
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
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
        /** Every recorded payment to a loan, from any time, and the debits inside one that an earlier payment covered. */
        repayments: List<FinancialTransaction> = emptyList(),
        /** What the owner said about his loans. */
        marks: List<LoanMark> = emptyList(),
        /** Late is judged on this day, or on the period's last day when it is over. */
        today: LocalDate = salaryPeriod.endDateExclusive.minusDays(1),
    ): LoansOverview {
        val ownedLoans = loans.filter { it.ownership == OwnershipStatus.OWNED }
        if (ownedLoans.isEmpty()) {
            return LoansOverview(
                loans = emptyList(),
                salaryPeriodLabel = null,
                currency = primaryCurrency,
            )
        }

        val scope = Scope(salaryPeriod, primaryCurrency, sarEquivalents, zoneId, parsedRecords, rawSmsById,
            asOf = minOf(today, salaryPeriod.endDateExclusive.minusDays(1)),
            label = DateTimeFormatter.ofPattern("d MMMM", displayLocale).format(salaryPeriod.startDate))
        val allPayments = (repayments + transactions).distinctBy { it.id }.filter { it.occurredAt.isBefore(scope.end) }
        val current = mutableListOf<LoanOverview>()
        val finished = mutableListOf<LoanOverview>()
        for (loan in ownedLoans) {
            val said = marks.filter { it.bankId == loan.bank.id && it.loanType == loan.loanType && it.at.isBefore(scope.end) }
            val moments = scope.moments(loan, allPayments, onlyLoan = ownedLoans.count { it.bank.id == loan.bank.id } == 1) +
                said.filter { it.kind == LoanMark.Kind.BALANCE && it.amount != null }.map { LoanMoment(it.at, stated = it.amount, byOwner = true) }
            val lives = LoanLifecycle.read(moments, said.filter { it.kind == LoanMark.Kind.PAID_OFF }.map { it.at },
                said.filter { it.kind == LoanMark.Kind.KEPT_OPEN }.mapTo(hashSetOf()) { it.at }) { it.atZone(zoneId).toLocalDate() }
            lives.last().let { life -> LoanSilence.since(life, today, stillPaid = { last -> allPayments.any { it.occurredAt.isAfter(last) && ofBank(it, loan.bank) } }) { it.atZone(zoneId).toLocalDate() }?.let { last ->
                // He said it goes on: what he said is about this very silence.
                if (said.none { it.kind == LoanMark.Kind.KEPT_OPEN && it.at == last }) life.end = LoanEnd(last, last.atZone(zoneId).toLocalDate(), LoanEndReason.WENT_SILENT)
            } }
            val paidDays = said.filter { it.kind == LoanMark.Kind.INSTALLMENT_PAID }.mapTo(hashSetOf()) { it.at.atZone(zoneId).toLocalDate() }
            val rows = lives.map { life -> scope.overview(loan, life, paidDays) }
            val stopped = said.filter { it.kind == LoanMark.Kind.STOPPED }.maxByOrNull { it.at }
            val last = rows.last()
            // One running loan per bank and type, with the one that ended this period only while no newer one runs.
            val shown = when {
                last.end == null && stopped != null -> null
                last.end == null || !last.end.at.isBefore(scope.start) -> last
                else -> null
            }
            if (shown != null) current += shown
            finished += rows.filter { it !== shown && it.end != null }
            if (last.end == null && stopped != null) finished += last.copy(dues = emptyList(),
                end = LoanEnd(stopped.at, stopped.at.atZone(zoneId).toLocalDate(), LoanEndReason.OWNER_STOPPED))
        }
        return LoansOverview(
            loans = current.sortedBy { it.displayLabel },
            salaryPeriodLabel = scope.label,
            currency = primaryCurrency,
            finished = finished.sortedByDescending { it.end!!.at },
        )
    }

    /** An installment at [bank], whether it names its financing or not: a statement's line does not. */
    private fun ofBank(tx: FinancialTransaction, bank: com.baraa.masroof.domain.model.Bank): Boolean =
        (tx.type == com.baraa.masroof.domain.model.FinancialTransactionType.LOAN_REPAYMENT || FinanceCompanyPolicy.insideOriginalType(tx) != null) &&
            listOf(tx.sourceContainerId, tx.destinationContainerId).any { it?.contains(":${bank.id}:") == true }

    private class Scope(val period: FinancialPeriod, val currency: Currency, val sarEquivalents: Map<String, Money>, val zoneId: ZoneId,
        val parsedRecords: List<ParsedEventRecord>, val rawSmsById: Map<String, RawSms>, val asOf: LocalDate, val label: String) {
        val start: Instant = FinancialPeriodPolicy.toInclusiveStartInstant(period.startDate, zoneId)
        val end: Instant = FinancialPeriodPolicy.toExclusiveEndInstant(period.endDateExclusive, zoneId)
        private val recordsById = parsedRecords.associateBy { it.event.id }

        private fun amount(tx: FinancialTransaction): BigDecimal? =
            TransactionAmountResolver.effectiveAmount(tx = tx, primaryCurrency = currency, sarEquivalents = sarEquivalents)?.amount

        private class Fact(val at: Instant, val record: ParsedEventRecord, val closes: Boolean) {
            val installment: Boolean get() = record.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT
        }

        /** Everything known to have happened to [loan], each payment once, by its own date: a message read late is about its own day. */
        fun moments(loan: LoanRegistryEntry, payments: List<FinancialTransaction>, onlyLoan: Boolean): List<LoanMoment> {
            val facts = parsedRecords.mapNotNull { record ->
                if (record.event.bank.id != loan.bank.id) return@mapNotNull null
                val raw = rawSmsById[record.event.rawSmsId] ?: return@mapNotNull null
                val named = record.details.loanType == loan.loanType
                val about = named && (record.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT ||
                    record.event.messageFamily == MessageFamily.NON_FINANCIAL && record.details.outstandingBalance != null)
                // A closing message may not say which financing: the bank must have only this one.
                val closes = (named || record.details.loanType == null && onlyLoan) && LoanClosingWords.closes(raw.body)
                if (!about && !closes) null else Fact(TransactionTiming.effectiveOccurredAt(event = record.event,
                    occurredAtLocal = record.details.occurredAtLocal, receivedAt = raw.receivedAt, zoneId = zoneId), record, closes)
            }.filter { it.at.isBefore(end) }
                // Banks write the time to the minute: within one, the message that arrived later is the newer word.
                .sortedWith(compareBy({ it.at }, { rawSmsById.getValue(it.record.event.rawSmsId).receivedAt }))
            val factIds = facts.filter { it.installment }.mapTo(hashSetOf()) { it.record.event.id }
            val inside = payments.filter { FinanceCompanyPolicy.insideOriginalType(it) != null }.flatMapTo(hashSetOf()) { it.linkedParsedEventIds }
            val toLoan = payments.filter { LoanRepaymentAttribution.matchesLoan(it, recordsById, loan.bank, loan.loanType) || pays(it, loan) }
            val byFact = toLoan.flatMap { tx -> tx.linkedParsedEventIds.filter { it in factIds }.map { it to tx } }.toMap()
            // The bank's own word about each installment, with the movement it became.
            val used = hashSetOf<String>()
            val lender = facts.map { fact ->
                val tx = byFact[fact.record.event.id]?.takeIf { used.add(it.id) }
                val read = fact.record.event.parseStatus == ParseStatus.SUCCESS || byFact[fact.record.event.id] != null
                val stated = fact.record.details.outstandingBalance?.takeIf { it.currency == currency }?.amount
                LoanMoment(
                    at = fact.at,
                    granted = stated.takeIf { !fact.installment && !fact.closes },
                    paid = if (!fact.installment || fact.record.event.id in inside) null else tx?.let(::amount)
                        ?: fact.record.event.amount?.takeIf { read && it.currency == currency && fact.record.event.id !in byFact }?.amount,
                    // A zero that was not read completely is not taken as the end.
                    stated = stated.takeIf { fact.installment && (read || it?.signum() != 0) },
                    saidClosed = fact.closes,
                    transactionId = tx?.id,
                )
            }
            // The side the money left from tells of the same payment again: it counts once.
            val told = lender.filter { it.paid != null }.toMutableList()
            val outside = toLoan.filter { tx -> tx.linkedParsedEventIds.none { it in factIds } }.sortedBy { it.occurredAt }.mapNotNull { tx ->
                val paid = amount(tx) ?: return@mapNotNull null
                val same = told.firstOrNull { it.paid!!.subtract(paid).abs() <= HALALA && Duration.between(it.at, tx.occurredAt).abs() <= SAME_PAYMENT }
                if (same != null) { told.remove(same); null }
                // To the minute, as the banks write it.
                else LoanMoment(tx.occurredAt.truncatedTo(java.time.temporal.ChronoUnit.MINUTES), paid = paid, transactionId = tx.id)
            }
            return withoutCoveredParts(lender, outside, loan, payments)
        }

        /**
         * Money paid in from another bank already took the balance down. An installment the lender then takes from it
         * takes down only what that money did not cover: a wholly covered one is marked by the ledger
         * ([FinanceCompanyPolicy.markInside]) and has no amount here, a partly covered one keeps its other part.
         */
        private fun withoutCoveredParts(lender: List<LoanMoment>, outside: List<LoanMoment>, loan: LoanRegistryEntry,
            payments: List<FinancialTransaction>): List<LoanMoment> {
            val byId = payments.associateBy { it.id }
            fun day(at: Instant) = at.atZone(zoneId).toLocalDate()
            val fed = outside.mapNotNull { moment ->
                val tx = byId[moment.transactionId]?.takeIf { it.destinationContainerId?.startsWith("loan:${loan.bank.id}:") == true } ?: return@mapNotNull null
                val from = tx.sourceContainerId?.split(':')?.getOrNull(1)
                if (from == null || from.equals(loan.bank.id, ignoreCase = true)) null else day(moment.at) to moment.paid.orZero()
            }
            if (fed.isEmpty()) return lender + outside
            // What wholly covered debits (installments and fees) took of that money.
            val taken = payments.filter { FinanceCompanyPolicy.insideOriginalType(it) != null && it.sourceContainerId?.contains(":${loan.bank.id}:") == true }
                .map { day(it.occurredAt) to amount(it).orZero() }
            var pool = BigDecimal.ZERO
            var fedOn: LocalDate? = null
            var nextFed = 0
            var nextTaken = 0
            val feeds = fed.sortedBy { it.first }
            val takes = taken.sortedBy { it.first }
            fun advanceTo(on: LocalDate) {
                while (true) {
                    val feed = feeds.getOrNull(nextFed)?.takeIf { !it.first.isAfter(on) }
                    val take = takes.getOrNull(nextTaken)?.takeIf { !it.first.isAfter(on) }
                    if (feed != null && (take == null || !feed.first.isAfter(take.first))) {
                        if (fedOn?.plusDays(LiabilityFundingLedger.POOL_DAYS)?.isBefore(feed.first) == true) pool = BigDecimal.ZERO
                        pool += feed.second
                        fedOn = feed.first
                        nextFed++
                    } else if (take != null) {
                        pool = (pool - take.second).max(BigDecimal.ZERO)
                        nextTaken++
                    } else break
                }
                if (fedOn?.plusDays(LiabilityFundingLedger.POOL_DAYS)?.isBefore(on) == true) pool = BigDecimal.ZERO
            }
            val rest = lender.sortedBy { it.at }.map { moment ->
                val paid = moment.paid ?: return@map moment
                advanceTo(day(moment.at))
                val covered = pool.min(paid)
                if (covered.signum() == 0) return@map moment
                pool -= covered
                moment.copy(paid = (paid - covered).takeIf { it.signum() > 0 })
            }
            return rest + outside
        }

        /** A transfer to the lender by name, when the lender is this loan's own. */
        private fun pays(tx: FinancialTransaction, loan: LoanRegistryEntry): Boolean {
            if (!FinanceCompanyPolicy.isSettlement(tx) || tx.destinationContainerId != null) return false
            val name = " " + listOfNotNull(tx.counterparty, tx.merchant).joinToString(" ").lowercase() + " "
            return listOfNotNull(loan.displayName?.trim()?.lowercase(), loan.bank.id.removePrefix("BANK_").replace('_', ' ').lowercase())
                .any { it.length >= MIN_NAME && " $it " in name }
        }

        fun overview(loan: LoanRegistryEntry, life: LoanLife, paidDays: Set<LocalDate>): LoanOverview {
            fun money(value: BigDecimal) = Money.of(value.setScale(Money.SCALE, java.math.RoundingMode.HALF_EVEN), currency)
            fun sum(moments: List<LoanMoment>) = money(moments.filter { it.transactionId != null }.fold(BigDecimal.ZERO) { sum, it -> sum + it.paid.orZero() })
            val paid = life.moments.filter { it.paid != null }.sortedBy { it.at }
            val ended = life.end
            val left = if (ended != null) BigDecimal.ZERO else life.left
            val plan = LoanRhythm.plan(paid.map { it.at.atZone(zoneId).toLocalDate() to it.paid!! })
            return LoanOverview(
                bank = loan.bank,
                loanType = loan.loanType,
                displayLabel = loan.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: RegistryDisplayLabels.loanLabel(loan),
                remainingBalance = left?.let(::money),
                remainingBalanceAsOf = ended?.at ?: life.leftAsOf,
                latestInstallmentAmount = (plan?.amount ?: paid.lastOrNull()?.paid)?.let(::money),
                latestInstallmentAsOf = paid.lastOrNull()?.at,
                salaryPeriodPayment = SignedMoneyAmount.of(sum(paid.filter { !it.at.isBefore(start) })),
                salaryPeriodLabel = label,
                principalLeft = if (left != null) null else life.principal?.let(::money),
                end = ended,
                recordedPaid = sum(paid),
                dues = if (ended != null) emptyList() else plan?.let { dues(it, paidDays, ::money) },
                asOf = asOf,
            )
        }

        /** The unpaid dates: late ones, and those inside the period. A loan silent for longer than a late one is asked for nothing. */
        private fun dues(plan: LoanPlan, paidDays: Set<LocalDate>, money: (BigDecimal) -> Money): List<LoanDueDate> {
            val dates = generateSequence(0L) { it + 1 }.map { plan.nextDue.plusMonths(it) }.takeWhile { it.isBefore(period.endDateExclusive) }
                .map { LoanDueDate(it, money(plan.amount), late = it.plusDays(LoanRhythm.GRACE_DAYS) <= asOf && it !in paidDays, markedPaid = it in paidDays) }
                .toList()
            if (dates.count { it.late } > LoanRhythm.MAX_LATE) return emptyList()
            return dates.filter { it.late || !it.on.isBefore(period.startDate) || !it.markedPaid && it.on <= asOf }
        }
    }

    private fun BigDecimal?.orZero(): BigDecimal = this ?: BigDecimal.ZERO

    private val HALALA = BigDecimal("0.01")
    /** Both sides of one payment are written within this long of each other. */
    private val SAME_PAYMENT: Duration = Duration.ofDays(2)
    private const val MIN_NAME = 4
}
