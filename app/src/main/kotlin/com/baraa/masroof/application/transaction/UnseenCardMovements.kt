package com.baraa.masroof.application.transaction

import com.baraa.masroof.application.review.auto.AutoReviewPolicy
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
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.rules.CardBalanceEffect
import com.baraa.masroof.domain.rules.CardBalanceGap
import com.baraa.masroof.domain.rules.CardBalanceGaps
import com.baraa.masroof.domain.rules.CardBalanceReading
import com.baraa.masroof.parsing.model.CardSmsChannel
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.math.BigDecimal
import java.time.Instant

/**
 * Spending on a credit card that no message told of, read from the balance the bank wrote after the operations around it
 * ([CardBalanceGaps]). Each is one movement with no message, in the decision log. It is worked out again on every run:
 * once the real message arrives, or the sums no longer show it, it goes away by itself. Whatever else may have moved the
 * balance in those hours leaves it unproven, and nothing is recorded or asked.
 */
class UnseenCardMovements(
    private val parsed: ParsedEventRepository,
    private val rawMessages: RawSmsRepository,
    private val transactions: FinancialTransactionRepository,
    private val cards: CardRegistryRepository,
    private val decisions: AutoDecisionStore,
    private val now: () -> Instant = Instant::now,
    /** True on days a statement of the card already told whole: nothing is left to work out there. */
    private val coveredByStatement: (String, Instant) -> Boolean = { _, _ -> false },
) {
    /** How many movements were posted or taken off. */
    suspend fun run(): Int {
        val known = cards.listAll()
        val owned = known.filter { it.ownership == OwnershipStatus.OWNED && it.cardType == CardType.CREDIT }
        if (owned.isEmpty()) return 0
        val until = now()
        val records = parsed.listReceivedBetween(Instant.EPOCH, until.plusMillis(1))
        val all = transactions.listAll()
        val posted = all.filter { it.categoryId == CardBalanceGaps.CATEGORY }.associateBy { it.id }
        val found = linkedMapOf<String, Pair<CardReference, CardBalanceGap>>()
        val log = decisions.load()
        val linkedEvents = all.flatMapTo(hashSetOf()) { it.linkedParsedEventIds }
        val read = records.mapTo(hashSetOf()) { it.event.rawSmsId }
        val unread = rawMessages.getByIds(rawMessages.listIdsByReceivedAt().filterNot(read::contains))
        val ofBanks = owned.map { it.bank }.distinct().associateWith { bank -> bankMessages(records.filter { it.event.bank == bank }, unread) }
        // A card paid straight from an account has no limit to share.
        val withoutLimit = known.filter { it.cardType == CardType.DEBIT || it.cardType == CardType.PREPAID }.mapTo(hashSetOf()) { CardReference(it.bank, it.last4) }
        for (card in owned) {
            val reference = CardReference(card.bank, card.last4)
            val cardId = FinancialContainerIdFactory.cardId(reference)
            // A notice (a repayment's confirmation) keeps no card of its own, but its words name this one and its balance.
            val ofCard = records.filter { it.event.cardRef == reference ||
                it.event.cardRef == null && it.event.bank == card.bank && it.event.messageFamily == MessageFamily.NON_FINANCIAL }
            val messages = ofBanks.getValue(card.bank)
            val raws = messages.raws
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
                    if (tx.sourceContainerId == cardId) amount?.negate() else amount, tx.occurredAt)
            }
            val doubtful = log.records.filter { it.activeQuiet && it.incoming != null }.mapNotNullTo(hashSetOf()) { it.rawSmsId }
            val unsettled = messages.unsettled(reference, withoutLimit, linkedEvents, doubtful)
            CardBalanceGaps.find(readings, effects, until, unsettled).forEach { gap ->
                if (cardId == null || !coveredByStatement(cardId, gap.after)) found[id(cardId, gap)] = reference to gap
            }
        }
        val refused = log.blockedPatterns
        var changed = 0
        for (gone in posted.keys - found.keys) {
            if (!transactions.deleteWithoutSms(gone)) continue
            decisions.update { log -> log.copy(records = log.records.map { if (it.isOpenLineOf(gone)) it.copy(settledAtEpochMillis = until.toEpochMilli()) else it }) }
            changed++
        }
        for ((id, value) in found) if (id !in posted && REFUSED_PREFIX + id !in refused && post(id, value.first, value.second, until)) changed++
        return changed
    }

    /** One bank's messages: what was read of each, and those nothing was read of at all. */
    private class BankMessages(val records: List<ParsedEventRecord>, val raws: Map<String, RawSms>, val unread: List<RawSms>) {
        /**
         * When something of this bank may have moved [card]'s balance without a movement on it: a message that names
         * money and became no movement (waiting, doubtful, or set aside by the owner), another card that may share the
         * limit, or words about the limit. Both the arrival and the stated time count, because a message may come late.
         * A one-time code moves nothing by itself.
         */
        fun unsettled(card: CardReference, withoutLimit: Set<CardReference>, linkedEvents: Set<String>, doubtful: Set<String>): List<Instant> = buildList {
            for (raw in unread) if (AutoReviewPolicy.movementAmountIn(AutoReviewPolicy.fold(raw.body)) != null) add(raw.receivedAt)
            for (record in records) {
                val event = record.event
                if (event.messageFamily == MessageFamily.OTP) continue
                val raw = raws[event.rawSmsId] ?: continue
                val other = event.cardRef?.takeIf { it != card && it !in withoutLimit && record.details.cardSmsChannel != CardSmsChannel.DEBIT }
                val open = event.id !in linkedEvents && (event.messageFamily !in NOTICES || raw.id in doubtful) &&
                    (event.amount != null || AutoReviewPolicy.movementAmountIn(AutoReviewPolicy.fold(raw.body)) != null)
                val limit = event.messageFamily in NOTICES && speaksOfLimit(raw.body)
                if (other == null && !open && !limit) continue
                add(raw.receivedAt)
                add(TransactionTiming.effectiveOccurredAt(event, record.details.occurredAtLocal, raw.receivedAt))
            }
        }
    }

    private suspend fun bankMessages(records: List<ParsedEventRecord>, unread: List<RawSms>): BankMessages {
        val raws = rawMessages.getByIds(records.map { it.event.rawSmsId }).associateBy { it.id }
        val senders = raws.values.mapTo(hashSetOf()) { it.sender }
        return BankMessages(records, raws, unread.filter { it.sender in senders })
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
        private val NOTICES = setOf(MessageFamily.NON_FINANCIAL, MessageFamily.BALANCE_NOTICE)
        private val LIMIT_CHANGE = Regex("(?:تخفيض|خفض|تعديل|تغيير|تحديث|زياده|رفع|reduc|decreas|lower|chang|increas|updat).{0,40}(?:حد|limit)|(?:حد|limit).{0,40}(?:تخفيض|خفض|تعديل|تغيير|تحديث|زياده|رفع|reduc|decreas|lower|chang|increas|updat)")

        internal fun speaksOfLimit(body: String): Boolean = AutoReviewPolicy.fold(body).lineSequence().any(LIMIT_CHANGE::containsMatchIn)

        private const val REFUSED_PREFIX = "unseen-refused:"
        private val BALANCE_LINE = Regex("(?m)^ *(?:الصرف المتبقي|الرصيد(?: المتبقي| المتاح)?) *:? *(?:sar|sr|ريال)? *(-?) *(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?) *(?:sar|sr|ريال)? *$")

        /** The balance on a line of its own, for messages (a repayment's confirmation) whose reading keeps none. */
        internal fun balanceLine(body: String): BigDecimal? =
            BALANCE_LINE.find(com.baraa.masroof.parsing.normalizer.MessageNormalizer().normalize(body).comparisonBody)
                ?.let { (it.groupValues[1] + it.groupValues[2].replace(",", "")).toBigDecimalOrNull() }
    }
}
