package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.period.CreditCardStatementPolicy
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.parsing.model.isCreditCardSms
import com.baraa.masroof.parsing.model.isStatementSms
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Builds all credit-card rows with statement-cycle and salary-period spending per card.
 */
object CreditCardOverviewBuilder {
    private fun dayMonthFormatter(locale: Locale): DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMMM", locale)

    /**
     * The day from which card movements must be read: the oldest among the last statement of each card. Read from the newest
     * of them, a payment into one card made before another card's statement was never seen, and a paid statement stayed owed.
     * [build] still counts each card from its own statement.
     */
    fun resolveStatementSpendingStart(
        parsedRecords: List<ParsedEventRecord>,
        rawSmsById: Map<String, RawSms>,
        zoneId: ZoneId,
        periodEndExclusive: Instant,
    ): Instant {
        val floor = staleStatementFloor(zoneId, periodEndExclusive)
        val lastOfEachCard = parsedRecords.mapNotNull { record ->
            if (!record.details.isStatementSms()) return@mapNotNull null
            val card = record.event.cardRef?.let { FinancialContainerIdFactory.cardId(it) } ?: return@mapNotNull null
            val raw = rawSmsById[record.event.rawSmsId] ?: return@mapNotNull null
            val at = record.event.occurredAt ?: raw.receivedAt
            if (!at.isBefore(periodEndExclusive) || at.isBefore(floor)) null else card to at
        }.groupBy({ it.first }, { it.second }).values.map { it.max() }
        return lastOfEachCard.minOrNull() ?: resolveGlobalStatementStart(
            parsedRecords = parsedRecords,
            rawSmsById = rawSmsById,
            zoneId = zoneId,
            periodEndExclusive = periodEndExclusive,
        )
    }

    fun build(
        salaryPeriod: FinancialPeriod,
        cardTransactions: List<FinancialTransaction>,
        parsedRecords: List<ParsedEventRecord>,
        rawSmsById: Map<String, RawSms>,
        zoneId: ZoneId,
        primaryCurrency: Currency = Currency.SAR,
        sarEquivalents: Map<String, Money> = emptyMap(),
        displayLocale: Locale = Locale.forLanguageTag(AppLocale.TAG_AR),
    ): CreditCardsOverview {
        val dayMonth = dayMonthFormatter(displayLocale)
        val creditCardMeta = mutableMapOf<String, CardReference>()
        val snapshotCandidates = mutableListOf<SnapshotCandidate>()

        for (record in parsedRecords) {
            val event = record.event
            val cardRef = event.cardRef ?: continue
            val cardId = FinancialContainerIdFactory.cardId(cardRef) ?: continue
            val raw = rawSmsById[event.rawSmsId] ?: continue
            val details = record.details
            if (!details.isCreditCardSms()) continue

            creditCardMeta[cardId] = cardRef
            val at = event.occurredAt ?: raw.receivedAt
            val isStatement = details.isStatementSms()
            if (
                isStatement ||
                details.availableBalance != null ||
                details.negativeAvailableBalance != null ||
                details.outstandingBalance != null
            ) {
                snapshotCandidates += SnapshotCandidate(
                    cardId = cardId,
                    cardRef = cardRef,
                    updatedAt = at,
                    details = details,
                    isStatement = isStatement,
                    dueDate = details.paymentDueDate,
                )
            }
        }

        val periodEndExclusive = FinancialPeriodPolicy.toExclusiveEndInstant(
            salaryPeriod.endDateExclusive,
            zoneId,
        )
        val globalStatementStart = resolveGlobalStatementStart(
            parsedRecords = parsedRecords,
            rawSmsById = rawSmsById,
            zoneId = zoneId,
            periodEndExclusive = periodEndExclusive,
        )
        val staleFloor = staleStatementFloor(zoneId, periodEndExclusive)
        val salaryPeriodStart = FinancialPeriodPolicy.toInclusiveStartInstant(salaryPeriod.startDate, zoneId)
        val salaryPeriodLabel = dayMonth.format(salaryPeriod.startDate)

        val latestStatementByCard = snapshotCandidates
            .filter { it.isStatement && it.updatedAt.isBefore(periodEndExclusive) }
            .groupBy { it.cardId }
            .mapValues { (_, candidates) -> candidates.maxBy { it.updatedAt } }

        val latestAvailableByCard = snapshotCandidates
            .filter {
                !it.isStatement &&
                    (it.details.availableBalance != null || it.details.negativeAvailableBalance != null) &&
                    it.updatedAt.isBefore(periodEndExclusive)
            }
            .groupBy { it.cardId }
            .mapValues { (_, candidates) -> candidates.maxBy { it.updatedAt } }

        val cardIds = creditCardMeta.keys.toSet()

        val rows = cardIds.map { cardId ->
            val ref = creditCardMeta[cardId]
                ?: latestStatementByCard[cardId]?.cardRef
                ?: latestAvailableByCard[cardId]?.cardRef
                ?: parseCardId(cardId)
            val cardStatementStart = latestStatementByCard[cardId]?.updatedAt?.takeIf { !it.isBefore(staleFloor) }
                ?: globalStatementStart
            val statementLabel = dayMonth.format(cardStatementStart.atZone(zoneId).toLocalDate())

            val statementNet = netSpending(
                transactions = cardTransactions,
                cardId = cardId,
                startInclusive = cardStatementStart,
                endExclusive = periodEndExclusive,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents,
            )
            val salaryNet = netSpending(
                transactions = cardTransactions,
                cardId = cardId,
                startInclusive = salaryPeriodStart,
                endExclusive = periodEndExclusive,
                primaryCurrency = primaryCurrency,
                sarEquivalents = sarEquivalents,
            )

            CreditCardDashboardRow(
                bank = ref.bank,
                last4 = ref.last4.orEmpty(),
                statementSpendingNet = statementNet,
                salaryPeriodSpendingNet = salaryNet,
                statementPeriodLabel = statementLabel,
                snapshot = buildCardSnapshot(
                    latestAvailable = latestAvailableByCard[cardId],
                    latestStatement = latestStatementByCard[cardId],
                ),
                paymentsSinceStatement = paymentsInto(
                    transactions = cardTransactions,
                    cardId = cardId,
                    startInclusive = cardStatementStart,
                    endExclusive = periodEndExclusive,
                    primaryCurrency = primaryCurrency,
                    sarEquivalents = sarEquivalents,
                ),
            )
        }.sortedBy { it.last4 }

        val latestStatement = snapshotCandidates
            .filter { it.isStatement && it.updatedAt.isBefore(periodEndExclusive) && !it.updatedAt.isBefore(staleFloor) }
            .maxByOrNull { it.updatedAt }

        val aggregateStatementLabel = latestStatement?.updatedAt?.let {
            dayMonth.format(it.atZone(zoneId).toLocalDate())
        } ?: dayMonth.format(globalStatementStart.atZone(zoneId).toLocalDate())

        return CreditCardsOverview(
            cards = rows,
            aggregateStatementPeriodLabel = aggregateStatementLabel,
            salaryPeriodLabel = salaryPeriodLabel,
            currency = primaryCurrency,
        )
    }

    /** Statements this many cycles before the current one are stale (a closed or replaced card). (Upstream 5645f4320.) */
    private const val STALE_STATEMENT_CYCLES = 3L

    /** A statement issued before this instant no longer starts a card's statement window. */
    private fun staleStatementFloor(zoneId: ZoneId, periodEndExclusive: Instant): Instant =
        CreditCardStatementPolicy.statementCycleStartOnOrBefore(periodEndExclusive.atZone(zoneId).toLocalDate().minusDays(1))
            .minusMonths(STALE_STATEMENT_CYCLES).atStartOfDay(zoneId).toInstant()

    private fun resolveGlobalStatementStart(
        parsedRecords: List<ParsedEventRecord>,
        rawSmsById: Map<String, RawSms>,
        zoneId: ZoneId,
        periodEndExclusive: Instant,
    ): Instant {
        val floor = staleStatementFloor(zoneId, periodEndExclusive)
        val latestStatement = parsedRecords.mapNotNull { record ->
            if (!record.details.isStatementSms()) return@mapNotNull null
            val raw = rawSmsById[record.event.rawSmsId] ?: return@mapNotNull null
            val at = record.event.occurredAt ?: raw.receivedAt
            if (!at.isBefore(periodEndExclusive) || at.isBefore(floor)) return@mapNotNull null
            at
        }.maxOrNull()
        if (latestStatement != null) return latestStatement

        val anchor = periodEndExclusive.atZone(zoneId).toLocalDate().minusDays(1)
        val cycleStart = CreditCardStatementPolicy.statementCycleStartOnOrBefore(anchor)
        return cycleStart.atStartOfDay(zoneId).toInstant()
    }

    internal fun netSpending(
        transactions: List<FinancialTransaction>,
        cardId: String,
        startInclusive: Instant,
        endExclusive: Instant,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
    ): SignedMoneyAmount {
        var gross = Money.zero(primaryCurrency)
        var refund = Money.zero(primaryCurrency)
        for (tx in transactions) {
            if (tx.occurredAt.isBefore(startInclusive)) continue
            if (!tx.occurredAt.isBefore(endExclusive)) continue
            val amount = when {
                tx.amount.currency == primaryCurrency -> tx.amount
                else -> sarEquivalents[tx.id] ?: continue
            }
            when (tx.type) {
                FinancialTransactionType.EXPENSE,
                FinancialTransactionType.BILL_PAYMENT,
                FinancialTransactionType.FEE,
                // A financing installment charged to the card is card spending: the account flow leaves it out
                // because its source is not an account, so this is the only place it is counted.
                FinancialTransactionType.LOAN_REPAYMENT,
                // The owner's wallet filled from the card: his own money to the month, but the card owes it.
                FinancialTransactionType.SELF_TRANSFER,
                -> {
                    if (tx.sourceContainerId != cardId) continue
                    gross += amount
                }

                FinancialTransactionType.REFUND -> {
                    if (tx.destinationContainerId != cardId) continue
                    refund += amount
                }

                else -> Unit
            }
        }
        return SignedMoneyAmount.difference(gross, refund)
    }

    /** Posted card payments (سداد) whose destination is this card. Foreign rows need a SAR equivalent. */
    private fun paymentsInto(
        transactions: List<FinancialTransaction>,
        cardId: String,
        startInclusive: Instant,
        endExclusive: Instant,
        primaryCurrency: Currency,
        sarEquivalents: Map<String, Money>,
    ): Money {
        var total = Money.zero(primaryCurrency)
        for (tx in transactions) {
            if (tx.type != FinancialTransactionType.CREDIT_CARD_PAYMENT) continue
            if (tx.destinationContainerId != cardId) continue
            if (tx.occurredAt.isBefore(startInclusive) || !tx.occurredAt.isBefore(endExclusive)) continue
            val amount = if (tx.amount.currency == primaryCurrency) tx.amount else sarEquivalents[tx.id] ?: continue
            total += amount
        }
        return total
    }

    private fun buildCardSnapshot(
        latestAvailable: SnapshotCandidate?,
        latestStatement: SnapshotCandidate?,
    ): CreditCardBalanceSnapshot? {
        if (latestAvailable == null && latestStatement == null) return null

        val updatedAt = listOfNotNull(
            latestAvailable?.updatedAt,
            latestStatement?.updatedAt,
        ).maxOrNull() ?: return null

        return CreditCardBalanceSnapshot(
            availableBalance = latestAvailable?.details?.availableBalance,
            negativeAvailableBalance = latestAvailable?.details?.negativeAvailableBalance,
            // Statement SMS only — purchase/refund "إجمالي المبلغ المستحق" is account-level
            // and repeats across linked cards on the same credit facility.
            dueAmount = latestStatement?.details?.outstandingBalance,
            dueDate = latestStatement?.dueDate,
            statementIssuedAt = latestStatement?.updatedAt,
            updatedAt = updatedAt,
            availableUpdatedAt = latestAvailable?.updatedAt,
        )
    }

    private fun parseCardId(cardId: String): CardReference {
        val parts = cardId.split(":")
        val last4 = parts.getOrNull(2).orEmpty()
        val bankId = parts.getOrNull(1).orEmpty()
        val bank = Bank.fromId(bankId)
        return CardReference(bank = bank, last4 = last4)
    }

    private data class SnapshotCandidate(
        val cardId: String,
        val cardRef: CardReference,
        val updatedAt: Instant,
        val details: ParsedEventDetails,
        val isStatement: Boolean,
        val dueDate: LocalDate?,
    )
}
