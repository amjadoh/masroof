package com.baraa.masroof.application.transaction

import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.application.review.auto.AutoReviewPolicy
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.text.ArabicTextFolding
import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.rules.CardLimitProof
import com.baraa.masroof.domain.rules.CardLimitReading
import com.baraa.masroof.parsing.normalizer.MessageNormalizer
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Posts a credit card repayment the bank only sent the one-time code for, when the card's own remaining limit proves
 * it ([CardLimitProof]). It leaves the account the owner set up to receive that bank's messages that name no account;
 * without one nothing is posted. Every posting is in the decision log and can be undone.
 */
class ProvenCardPayments(
    private val parsed: ParsedEventRepository,
    private val rawMessages: RawSmsRepository,
    private val transactions: FinancialTransactionRepository,
    private val reviews: ReviewRepository,
    private val cards: CardRegistryRepository,
    private val decisions: AutoDecisionStore,
    /** The account chosen on the bank's set-up screen; null when the owner chose none. */
    private val bankAccount: suspend (bankId: String) -> AccountReference?,
    private val now: () -> Instant = Instant::now,
) {
    @Volatile private var historyChecked = false

    /**
     * Returns how many movements changed: repayments posted, and earlier ones taken off because the bank's own message
     * for them arrived. The whole history once per process, then only the recent days.
     */
    suspend fun run(): Int {
        val until = now()
        val from = if (historyChecked) until.minus(RECENT) else Instant.EPOCH
        val records = parsed.listReceivedBetween(from, until.plusMillis(1))
        val creditCards = cards.listAll().filter { it.ownership == OwnershipStatus.OWNED && it.cardType == CardType.CREDIT }
            .groupBy { it.bank }
        var changed = 0
        for ((bank, owned) in creditCards) {
            val ofBank = records.filter { it.event.bank == bank }
            val codes = ofBank.filter { it.event.messageFamily == MessageFamily.OTP }
            if (codes.isEmpty()) continue
            val account = bankAccount(bank.id) ?: continue
            val raws = rawMessages.getByIds(ofBank.map { it.event.rawSmsId }).associateBy { it.id }
            val readings = owned.associate { card -> CardReference(card.bank, card.last4).let { reference ->
                reference to ofBank.filter { it.event.cardRef == reference }.mapNotNull { record ->
                    raws[record.event.rawSmsId]?.let { reading(record, it.body, it.receivedAt) }
                }
            } }
            // Every message in which the bank itself speaks of a card repayment, read completely or not.
            val confirmations = ofBank.mapNotNull { record -> raws[record.event.rawSmsId]?.let { confirmation(record, it.body, it.receivedAt) } }
            // Repeated codes of one amount between two card messages are one operation: only the last can have gone through.
            val repayments = codes.mapNotNull { record ->
                val raw = raws[record.event.rawSmsId] ?: return@mapNotNull null
                val operation = UnconfirmedOtpFinder.operation(raw.body)?.takeIf { it.type == FinancialTransactionType.CREDIT_CARD_PAYMENT }
                    ?: return@mapNotNull null
                Code(record, raw.receivedAt, operation.amount.amount)
            }.sortedBy { it.at }
            for ((index, code) in repayments.withIndex()) {
                // What came right before it may be outside what was read: nothing is decided from half of the evidence.
                if (historyChecked && code.at.isBefore(from.plus(EDGE))) continue
                val posted = transactions.findByRawSmsId(code.record.event.rawSmsId)
                val proven = posted?.categoryId == CardLimitProof.CATEGORY
                if (proven && confirmations.any { confirms(it, code, repayments, readings.values.flatten()) }) {
                    if (takeOff(code)) changed++
                    continue
                }
                if (posted != null) continue
                val card = readings.filterValues { CardLimitProof.provesRepayment(code.amount, code.at, it) }.keys.singleOrNull() ?: continue
                val ofCard = readings.getValue(card)
                val before = ofCard.filter { !it.at.isAfter(code.at) }.maxOf { it.at }
                val next = ofCard.filter { it.at.isAfter(code.at) }.minOf { it.at }
                if (repayments.drop(index + 1).any { it.amount.compareTo(code.amount) == 0 && it.at.isBefore(next) }) continue
                if (confirmations.any { confirms(it, code, repayments, ofCard) }) continue
                if (paidAnotherWay(code, account, before, next, records)) continue
                if (post(code, card, account)) changed++
            }
        }
        historyChecked = true
        return changed
    }

    /** Takes a proven repayment back; the log keeps its message from being posted again. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val rawId = record.rawSmsId ?: return false
        if (transactions.findByRawSmsId(rawId)?.categoryId != CardLimitProof.CATEGORY) return false
        return transactions.deleteIfExclusiveRawSmsLink(rawId)
    }

    private data class Code(val record: ParsedEventRecord, val at: Instant, val amount: BigDecimal)

    /** The bank's own message of a card repayment. [limitBefore] is the limit it leaves once its amount is taken out again. */
    private data class Confirmation(val at: Instant, val amount: BigDecimal, val limitBefore: BigDecimal?)

    private fun confirmation(record: ParsedEventRecord, body: String, at: Instant): Confirmation? {
        val folded = MessageNormalizer().normalize(body).comparisonBody
        val family = record.event.messageFamily
        val speaksOfOne = family == MessageFamily.CARD_PAYMENT ||
            family != MessageFamily.OTP && REPAYMENT_WORDS.any { folded.lineSequence().firstOrNull { line -> line.isNotBlank() }.orEmpty().contains(it) }
        if (!speaksOfOne) return null
        val amount = (record.event.amount ?: AutoReviewPolicy.movementAmountIn(folded))?.takeIf { it.currency == Currency.SAR }?.amount ?: return null
        return Confirmation(at, amount, remainingLimit(body)?.minus(amount))
    }

    /**
     * Whether [message] is the bank's message for [code]. One that states the limit says so itself: without its amount
     * the limit is one from before the code. A later repayment of the same amount starts from a later limit. One that
     * states no limit is taken as this code's when it is near, unless a newer code of the same amount came right before
     * it: that one asked for it. Posting twice is worse than waiting.
     */
    private fun confirms(message: Confirmation, code: Code, codes: List<Code>, readings: List<CardLimitReading>): Boolean {
        if (message.amount.compareTo(code.amount) != 0) return false
        if (message.at.isBefore(code.at.minus(NEARBY)) || message.at.isAfter(code.at.plus(LATE_CONFIRMATION))) return false
        val ofNewerCode = codes.any { it.amount.compareTo(code.amount) == 0 && it.at.isAfter(code.at) && !it.at.isAfter(message.at) &&
            !it.at.isBefore(message.at.minus(NEARBY)) }
        val limit = message.limitBefore ?: return !ofNewerCode
        val from = readings.filter { !it.at.isAfter(code.at) }.maxOfOrNull { it.at } ?: return true
        val later = readings.filter { it.at.isAfter(code.at) && it.at.isBefore(message.at) }
        val startsBefore = readings.any { !it.at.isAfter(code.at) && !it.at.isBefore(from.minus(NEARBY)) && it.remaining.compareTo(limit) == 0 }
        return startsBefore || !ofNewerCode && later.none { it.remaining.compareTo(limit) == 0 }
    }

    /**
     * The same sum left a place of the owner's between the two card messages, [account] included: he may have paid the
     * card that way (a transfer, a bill) after this code failed. Then that movement already counts. A repayment another
     * code proved is not it: its own limits prove it.
     */
    private suspend fun paidAnotherWay(code: Code, account: AccountReference, before: Instant, next: Instant,
        records: List<ParsedEventRecord>): Boolean {
        if (transactions.listOccurredBetween(before.minus(NEARBY), next.plus(NEARBY)).any {
                it.sourceContainerId != null && it.categoryId != CardLimitProof.CATEGORY && it.amount.currency == Currency.SAR &&
                    it.amount.amount.compareTo(code.amount) == 0 }) return true
        val outgoing = records.filter { it.event.messageFamily in LEAVES && it.event.amount?.currency == Currency.SAR &&
            it.event.amount?.amount?.compareTo(code.amount) == 0 &&
            // The bank's own word of a card repayment is weighed against the limits in [confirms].
            (it.event.messageFamily != MessageFamily.CARD_PAYMENT || it.event.bank != account.bank ||
                it.event.sourceAccountRef != null && it.event.sourceAccountRef != account) }
        if (outgoing.isEmpty()) return false
        val times = rawMessages.getByIds(outgoing.map { it.event.rawSmsId }).map { it.receivedAt }
        return times.any { !it.isBefore(before.minus(NEARBY)) && !it.isAfter(next.plus(NEARBY)) }
    }

    private suspend fun post(code: Code, card: CardReference, account: AccountReference): Boolean {
        val rawId = code.record.event.rawSmsId
        if (rawId in decisions.load().askAgainRawSmsIds) return false
        val review = reviews.findByRawSmsId(rawId)
        if (review?.resolutionKind != null && review.resolutionKind != ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED) return false
        val event = code.record.event.copy(amount = com.baraa.masroof.core.money.Money.of(code.amount.toPlainString(), Currency.SAR))
        val transaction = FinancialTransaction.fromSingleEvent(
            event = event, type = FinancialTransactionType.CREDIT_CARD_PAYMENT, occurredAt = code.at,
            sourceContainerId = FinancialContainerIdFactory.accountId(account), destinationContainerId = FinancialContainerIdFactory.cardId(card),
            occurredAtZone = TransactionTiming.zoneFor(event.bank).id,
        ).copy(categoryId = CardLimitProof.CATEGORY)
        // The line that undoes it is written first: a stop in between leaves a line with no movement, never the reverse.
        val line = AutoDecisionRecord(
            id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN, atEpochMillis = now().toEpochMilli(),
            bankId = event.bank.id, reason = AutoDecisionRecord.REASON_CARD_LIMIT, rawSmsId = rawId, accountLast4 = account.maskedNumber,
            messageCount = 1, postedCount = 1, amount = code.amount.toPlainString(), currency = Currency.SAR.name)
        decisions.update { log -> log.copy(records = log.records.filterNot { it.isOpenLineOf(rawId) } + line) }
        val saved = try { transactions.save(transaction, listOf(rawId)) == FinancialTransactionSaveResult.Saved } catch (e: Exception) {
            if (!transactions.isRawSmsLinked(rawId)) decisions.update { log -> log.copy(records = log.records.filterNot { it.id == line.id }) }
            throw e
        }
        if (!saved) {
            decisions.update { log -> log.copy(records = log.records.filterNot { it.id == line.id }) }
            return false
        }
        if (review != null) reviews.markResolved(review.id, ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED, now(), transaction.id)
        return true
    }

    /** The bank's own message came after all: it counts, and the movement made from the code goes with its line. */
    private suspend fun takeOff(code: Code): Boolean {
        val rawId = code.record.event.rawSmsId
        if (!transactions.deleteIfExclusiveRawSmsLink(rawId)) return false
        val at = now().toEpochMilli()
        decisions.update { log -> log.copy(records = log.records.map { if (it.isOpenLineOf(rawId)) it.copy(settledAtEpochMillis = at) else it }) }
        return true
    }

    private fun AutoDecisionRecord.isOpenLineOf(rawId: String) = kind == AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN && rawSmsId == rawId &&
        undoneAtEpochMillis == null && settledAtEpochMillis == null

    private fun reading(record: ParsedEventRecord, body: String, at: Instant): CardLimitReading? {
        val remaining = remainingLimit(body) ?: return null
        val event = record.event
        val amount = event.amount?.takeIf { it.currency == Currency.SAR }?.amount
        val change = when (event.messageFamily) {
            MessageFamily.PURCHASE, MessageFamily.BILL_PAYMENT, MessageFamily.WITHDRAWAL, MessageFamily.FEE -> amount?.negate()
            MessageFamily.REFUND, MessageFamily.CARD_PAYMENT -> amount
            else -> null
        }
        return CardLimitReading(at, remaining, change)
    }

    companion object {
        private val RECENT: Duration = Duration.ofDays(14)
        private val NEARBY: Duration = Duration.ofMinutes(10)
        /** A code this close to the start of what was read is not judged: its evidence may lie before. */
        private val EDGE: Duration = Duration.ofDays(3)
        /** The bank's message for a code may come this late and still be about it. */
        private val LATE_CONFIRMATION: Duration = Duration.ofDays(3)
        private val REPAYMENT_WORDS = listOf("سداد بطاق", "سداد البطاق", "تسديد", "card payment").map { ArabicTextFolding.foldForComparison(it) }
        /** Families in which money leaves an account for a debt or for someone. */
        private val LEAVES = setOf(MessageFamily.CARD_PAYMENT, MessageFamily.BILL_PAYMENT, MessageFamily.TRANSFER_OUT)
        private val LABELS = listOf("الصرف المتبقي", "الرصيد المتبقي").joinToString("|") { Regex.escape(ArabicTextFolding.foldForComparison(it)) }
        private const val CURRENCY = "(?:sar|sr|ريال|ر\\.?س\\.?)"
        private val REMAINING = Regex("(?:$LABELS)\\s*:?\\s*$CURRENCY?\\s*(-?)\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)")

        /** The remaining limit a card message states, negative when the card is over its limit. */
        internal fun remainingLimit(body: String): BigDecimal? = MessageNormalizer().normalize(body).comparisonBody.let { text ->
            REMAINING.find(text)?.let { (it.groupValues[1] + it.groupValues[2].replace(",", "")).toBigDecimalOrNull() }
        }
    }
}
