package com.baraa.masroof.application.transaction

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.rules.CardBalanceEffect
import com.baraa.masroof.domain.rules.CardBalanceGap
import com.baraa.masroof.domain.rules.CardBalanceGaps
import com.baraa.masroof.domain.rules.CardBalanceReading
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.math.BigDecimal
import java.time.Instant

/**
 * Spending on a credit card that no message told of, read from the balance the bank wrote after the operations around it
 * ([CardBalanceGaps]). Each is one movement with no message, in the decision log. It is worked out again on every run:
 * once the real message arrives, or the sums no longer show it, it goes away by itself.
 */
class UnseenCardMovements(
    private val parsed: ParsedEventRepository,
    private val rawMessages: RawSmsRepository,
    private val transactions: FinancialTransactionRepository,
    private val cards: CardRegistryRepository,
    private val decisions: AutoDecisionStore,
    private val now: () -> Instant = Instant::now,
) {
    /** How many movements were posted or taken off. */
    suspend fun run(): Int {
        val owned = cards.listAll().filter { it.ownership == OwnershipStatus.OWNED && it.cardType == CardType.CREDIT }
        if (owned.isEmpty()) return 0
        val until = now()
        val records = parsed.listReceivedBetween(Instant.EPOCH, until.plusMillis(1))
        val all = transactions.listAll()
        val posted = all.filter { it.categoryId == CardBalanceGaps.CATEGORY }.associateBy { it.id }
        val found = linkedMapOf<String, Pair<CardReference, CardBalanceGap>>()
        for (card in owned) {
            val reference = CardReference(card.bank, card.last4)
            val cardId = FinancialContainerIdFactory.cardId(reference)
            // A notice (a repayment's confirmation) keeps no card of its own, but its words name this one and its balance.
            val ofCard = records.filter { it.event.cardRef == reference ||
                it.event.cardRef == null && it.event.bank == card.bank && it.event.messageFamily == MessageFamily.NON_FINANCIAL }
            val raws = rawMessages.getByIds(ofCard.map { it.event.rawSmsId }).associateBy { it.id }
            val named = Regex("(?<!\\d)${Regex.escape(card.last4)}(?!\\d)")
            val stated = ofCard.mapNotNull { record ->
                val raw = raws[record.event.rawSmsId] ?: return@mapNotNull null
                if (record.event.cardRef == null && !named.containsMatchIn(raw.body)) return@mapNotNull null
                val balance = record.details.availableBalance?.takeIf { it.currency == Currency.SAR }?.amount ?: balanceLine(raw.body)
                balance?.let { record.event.id to CardBalanceReading(raw.receivedAt, it) }
            }
            val arrivedByEvent = stated.associate { (event, reading) -> event to reading.at }
            val readings = stated.map { it.second }
            val effects = all.filter { it.categoryId != CardBalanceGaps.CATEGORY && (it.sourceContainerId == cardId || it.destinationContainerId == cardId) }.map { tx ->
                val amount = tx.amount.takeIf { it.currency == Currency.SAR }?.amount
                // The movement belongs to the step its own balance message closes, whatever minute it carries.
                CardBalanceEffect(tx.linkedParsedEventIds.firstNotNullOfOrNull(arrivedByEvent::get) ?: tx.occurredAt,
                    if (tx.sourceContainerId == cardId) amount?.negate() else amount)
            }
            CardBalanceGaps.find(readings, effects, until).forEach { gap -> found[id(cardId, gap)] = reference to gap }
        }
        val refused = decisions.load().blockedPatterns
        var changed = 0
        for (gone in posted.keys - found.keys) {
            if (!transactions.deleteWithoutSms(gone)) continue
            decisions.update { log -> log.copy(records = log.records.map { if (it.isOpenLineOf(gone)) it.copy(settledAtEpochMillis = until.toEpochMilli()) else it }) }
            changed++
        }
        for ((id, value) in found) if (id !in posted && REFUSED_PREFIX + id !in refused && post(id, value.first, value.second, until)) changed++
        return changed
    }

    /** Takes one back for good. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val id = record.patternId ?: return false
        if (!transactions.deleteWithoutSms(id)) return false
        decisions.update { it.copy(blockedPatterns = it.blockedPatterns + (REFUSED_PREFIX + id)) }
        return true
    }

    private suspend fun post(id: String, card: CardReference, gap: CardBalanceGap, at: Instant): Boolean {
        val amount = Money.of(gap.amount.setScale(Money.SCALE), Currency.SAR)
        val line = AutoDecisionRecord(id = "unseen-line:$id:${at.toEpochMilli()}", kind = AutoDecisionRecord.KIND_UNSEEN_MOVEMENT, atEpochMillis = at.toEpochMilli(),
            bankId = card.bank.id, reason = AutoDecisionRecord.REASON_CARD_BALANCE, patternId = id, accountLast4 = card.last4, postedCount = 1,
            amount = amount.amount.toPlainString(), currency = Currency.SAR.name, messageAtEpochMillis = gap.after.toEpochMilli())
        // The line that undoes it is written first, so no movement is without one.
        decisions.update { log -> log.copy(records = log.records.filterNot { it.isOpenLineOf(id) } + line) }
        val saved = transactions.saveWithoutSms(FinancialTransaction(id = id, type = FinancialTransactionType.EXPENSE, amount = amount,
            // Right after the last message before it: the earliest it can have been.
            occurredAt = gap.after.plusSeconds(60), sourceContainerId = FinancialContainerIdFactory.cardId(card), destinationContainerId = null,
            merchant = null, counterparty = null, categoryId = CardBalanceGaps.CATEGORY, linkedParsedEventIds = emptyList(),
            occurredAtZone = TransactionTiming.zoneFor(card.bank).id))
        if (saved is FinancialTransactionSaveResult.Saved) return true
        decisions.update { log -> log.copy(records = log.records.filterNot { it.id == line.id }) }
        return false
    }

    private fun AutoDecisionRecord.isOpenLineOf(id: String) = kind == AutoDecisionRecord.KIND_UNSEEN_MOVEMENT && patternId == id &&
        undoneAtEpochMillis == null && settledAtEpochMillis == null

    private fun id(cardId: String?, gap: CardBalanceGap) =
        "unseen:$cardId:${gap.after.toEpochMilli()}:${gap.amount.stripTrailingZeros().toPlainString()}"

    companion object {
        private const val REFUSED_PREFIX = "unseen-refused:"
        private val BALANCE_LINE = Regex("(?m)^ *(?:الصرف المتبقي|الرصيد(?: المتبقي| المتاح)?) *:? *(?:sar|sr|ريال)? *(-?) *(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?) *(?:sar|sr|ريال)? *$")

        /** The balance on a line of its own, for messages (a repayment's confirmation) whose reading keeps none. */
        internal fun balanceLine(body: String): BigDecimal? =
            BALANCE_LINE.find(com.baraa.masroof.parsing.normalizer.MessageNormalizer().normalize(body).comparisonBody)
                ?.let { (it.groupValues[1] + it.groupValues[2].replace(",", "")).toBigDecimalOrNull() }
    }
}
