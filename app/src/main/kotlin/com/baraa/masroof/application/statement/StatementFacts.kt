package com.baraa.masroof.application.statement

import com.baraa.masroof.application.transaction.OwnAccountFromHolder
import com.baraa.masroof.application.dashboard.SalaryIncomeHeuristics
import com.baraa.masroof.application.dashboard.TransactionSarEquivalentResolver
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.domain.rules.CardBalanceGaps
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the ledger, the registry and the owner's decisions say, as the planner needs it. Reads only. */
class StatementFacts(
    private val transactions: FinancialTransactionRepository,
    private val parsed: ParsedEventRepository,
    private val rawMessages: RawSmsRepository,
    private val reviews: ReviewRepository,
    private val corrections: UserCorrectionRepository,
    private val accounts: AccountRegistryRepository,
    private val cards: CardRegistryRepository,
    private val decisions: AutoDecisionStore,
    private val riyals: TransactionSarEquivalentResolver,
    private val ownerNames: suspend () -> Set<String>,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : PlannerFactsSource {
    override suspend fun load(from: LocalDate): PlannerFacts {
        val start = from.atStartOfDay(zone).toInstant()
        val rows = transactions.listOccurredBetween(start, FAR)
        val records = parsed.listByIds(rows.flatMap { it.linkedParsedEventIds }.distinct())
        val byEvent = records.associateBy { it.event.id }
        val raws = rawMessages.getByIds(records.map { it.event.rawSmsId }).associateBy { it.id }
        val inRiyals = riyals.resolve(rows, records, raws)
        val resolved = reviews.listAll().filter { it.resolutionKind in OWNERS }
        val decided = resolved.mapTo(hashSetOf()) { it.rawSmsId }
        records.map { it.event.rawSmsId }.chunked(BATCH).forEach { ids -> corrections.listForRawSmsIds(ids).mapTo(decided) { it.targetRawSmsId } }
        val ledger = rows.map { tx ->
            val events = tx.linkedParsedEventIds.mapNotNull(byEvent::get)
            LedgerFact(tx, inRiyals[tx.id]?.sarAmount?.amount, events.firstOrNull()?.event?.bank?.id, decided = events.any { it.event.rawSmsId in decided },
                inferred = tx.categoryId == CardBalanceGaps.CATEGORY || tx.categoryId == ExpectedMovements.CATEGORY,
                salary = SalaryIncomeHeuristics.isSalaryIncome(tx.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN), byEvent))
        }
        val registeredCards = cards.listAll().filter { it.ownership == OwnershipStatus.OWNED }
        val own = accounts.listAll().filter { it.ownership == OwnershipStatus.OWNED && it.maskedNumber.isNotBlank() }.map { QualifiedAccount(it.bank, it.maskedNumber.trim()) } +
            registeredCards.filter { it.cardType == CardType.CREDIT }.map { QualifiedAccount(it.bank, it.last4, card = true) }
        val cardAccounts = registeredCards.filter { it.cardType != CardType.CREDIT }.mapNotNull { card ->
            card.linkedAccount?.let(FinancialContainerIdFactory::accountId)?.let { FinancialContainerIdFactory.cardId(card.bank, card.last4) to it } }.toMap()
        // A card that was topped up from an account holds money of its own: what it spends is not the account's.
        val toppedUp = transactions.listAll().filter { it.sourceContainerId?.startsWith("account:") == true }.mapNotNullTo(hashSetOf()) { it.destinationContainerId }
        val unlinked = registeredCards.filter { it.cardType != CardType.CREDIT && it.linkedAccount == null }.map { QualifiedAccount(it.bank, it.last4, true) }
            .filter { it.containerId !in toppedUp }
        val sole = soleAccounts(unlinked, own)
        val unnamed = own.filter { !it.card && it.bank == OwnAccountFromHolder.OTHER_BANK }.associate { it.containerId to it.accountMasked.filter(Char::isDigit) }.filterValues { it.length >= 4 }
        val prepaid = registeredCards.filter { it.cardType == CardType.PREPAID }.mapTo(hashSetOf()) { FinancialContainerIdFactory.cardId(it.bank, it.last4) }
        return PlannerFacts(ledger, ignored(resolved.filter { it.resolutionKind == ReviewResolutionKind.USER_NON_FINANCIAL }.map { it.rawSmsId }, start) + doubtful(start),
            own, cardAccounts + sole, ownerNames(), unlinkedCards = unlinked.filterTo(linkedSetOf()) { it.containerId !in sole && it.containerId !in prepaid }, unnamedAccounts = unnamed)
    }

    /** A debit or wallet card no account was linked to spends from its bank's only account; with two accounts nothing is guessed. */
    private fun soleAccounts(unlinked: List<QualifiedAccount>, own: List<QualifiedAccount>): Map<String, String> = unlinked.mapNotNull { card ->
        own.filter { !it.card && it.bank == card.bank }.singleOrNull()?.let { card.containerId to it.containerId } }.toMap()

    private suspend fun ignored(rawSmsIds: List<String>, start: Instant): List<SetAsideFact> {
        val raws = rawMessages.getByIds(rawSmsIds).filter { it.receivedAt >= start }.associateBy { it.id }
        return parsed.listByRawSmsIds(raws.keys).mapNotNull { record ->
            val event = record.event
            val amount = event.amount ?: return@mapNotNull null
            val last4 = event.cardRef?.last4 ?: (event.sourceAccountRef ?: event.destinationAccountRef)?.maskedNumber
            SetAsideFact(event.rawSmsId, amount.amount, event.direction == MoneyDirection.INCOMING, event.bank.id, last4?.filter(Char::isDigit)?.takeIf { it.length >= 4 },
                event.occurredAt ?: raws.getValue(event.rawSmsId).receivedAt, ignoredByOwner = true)
        }
    }

    private fun doubtful(start: Instant): List<SetAsideFact> = decisions.load().records.filter { it.activeQuiet }.mapNotNull { record ->
        val at = Instant.ofEpochMilli(record.messageAtEpochMillis ?: record.atEpochMillis)
        SetAsideFact(record.rawSmsId ?: return@mapNotNull null, record.amount?.toBigDecimalOrNull() ?: return@mapNotNull null, record.incoming ?: return@mapNotNull null,
            record.bankId, record.accountLast4?.filter(Char::isDigit)?.takeIf { it.length >= 4 }, at, ignoredByOwner = false).takeIf { at >= start }
    }

    private companion object {
        const val BATCH = 400
        val FAR: Instant = Instant.parse("2100-01-01T00:00:00Z")
        val OWNERS = setOf(ReviewResolutionKind.USER_NON_FINANCIAL, ReviewResolutionKind.USER_FINANCIAL_TYPE, ReviewResolutionKind.USER_EXTERNAL_TRANSFER,
            ReviewResolutionKind.USER_SELF_TRANSFER_PAIR, ReviewResolutionKind.USER_CORRECTION)
    }
}
