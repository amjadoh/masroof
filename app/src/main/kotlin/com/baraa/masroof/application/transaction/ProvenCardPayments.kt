package com.baraa.masroof.application.transaction

import com.baraa.masroof.application.review.UnconfirmedOtpFinder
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

    /** Returns how many repayments were posted. The whole history once per process, then only the recent days. */
    suspend fun run(): Int {
        val until = now()
        val records = parsed.listReceivedBetween(if (historyChecked) until.minus(RECENT) else Instant.EPOCH, until.plusMillis(1))
        val creditCards = cards.listAll().filter { it.ownership == OwnershipStatus.OWNED && it.cardType == CardType.CREDIT }
            .groupBy { it.bank }
        var posted = 0
        for ((bank, owned) in creditCards) {
            val ofBank = records.filter { it.event.bank == bank }
            val codes = ofBank.filter { it.event.messageFamily == MessageFamily.OTP }
            if (codes.isEmpty()) continue
            val account = bankAccount(bank.id) ?: continue
            val raws = rawMessages.getByIds((codes + ofBank.filter { it.event.cardRef != null }).map { it.event.rawSmsId }).associateBy { it.id }
            val readings = owned.associate { card -> CardReference(card.bank, card.last4).let { reference ->
                reference to ofBank.filter { it.event.cardRef == reference }.mapNotNull { record ->
                    raws[record.event.rawSmsId]?.let { reading(record, it.body, it.receivedAt) }
                }
            } }
            // Repeated codes of one amount between two card messages are one operation: only the last can have gone through.
            val repayments = codes.mapNotNull { record ->
                val raw = raws[record.event.rawSmsId] ?: return@mapNotNull null
                val operation = UnconfirmedOtpFinder.operation(raw.body)?.takeIf { it.type == FinancialTransactionType.CREDIT_CARD_PAYMENT }
                    ?: return@mapNotNull null
                Code(record, raw.receivedAt, operation.amount.amount)
            }.sortedBy { it.at }
            for ((index, code) in repayments.withIndex()) {
                val card = readings.filterValues { CardLimitProof.provesRepayment(code.amount, code.at, it) }.keys.singleOrNull() ?: continue
                val next = readings.getValue(card).filter { it.at.isAfter(code.at) }.minOf { it.at }
                if (repayments.drop(index + 1).any { it.amount.compareTo(code.amount) == 0 && it.at.isBefore(next) }) continue
                if (post(code, card, account, next)) posted++
            }
        }
        historyChecked = true
        return posted
    }

    /** Takes a proven repayment back; the log keeps its message from being posted again. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val rawId = record.rawSmsId ?: return false
        if (transactions.findByRawSmsId(rawId)?.categoryId != CardLimitProof.CATEGORY) return false
        return transactions.deleteIfExclusiveRawSmsLink(rawId)
    }

    private data class Code(val record: ParsedEventRecord, val at: Instant, val amount: BigDecimal)

    private suspend fun post(code: Code, card: CardReference, account: AccountReference, next: Instant): Boolean {
        val rawId = code.record.event.rawSmsId
        if (transactions.isRawSmsLinked(rawId) || rawId in decisions.load().askAgainRawSmsIds) return false
        val review = reviews.findByRawSmsId(rawId)
        if (review?.resolutionKind != null && review.resolutionKind != ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED) return false
        val cardId = FinancialContainerIdFactory.cardId(card)
        // The bank's own message for it did come, late or read another way: that one counts.
        if (transactions.listOccurredBetween(code.at.minus(NEARBY), next.plus(NEARBY)).any {
                it.destinationContainerId == cardId && it.amount.currency == Currency.SAR && it.amount.amount.compareTo(code.amount) == 0 }) return false
        val event = code.record.event.copy(amount = com.baraa.masroof.core.money.Money.of(code.amount.toPlainString(), Currency.SAR))
        val transaction = FinancialTransaction.fromSingleEvent(
            event = event, type = FinancialTransactionType.CREDIT_CARD_PAYMENT, occurredAt = code.at,
            sourceContainerId = FinancialContainerIdFactory.accountId(account), destinationContainerId = cardId,
            occurredAtZone = TransactionTiming.zoneFor(event.bank).id,
        ).copy(categoryId = CardLimitProof.CATEGORY)
        if (transactions.save(transaction, listOf(rawId)) != FinancialTransactionSaveResult.Saved) return false
        if (review != null) reviews.markResolved(review.id, ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED, now(), transaction.id)
        decisions.update { log -> log.copy(records = log.records + AutoDecisionRecord(
            id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN, atEpochMillis = now().toEpochMilli(),
            bankId = event.bank.id, reason = AutoDecisionRecord.REASON_CARD_LIMIT, rawSmsId = rawId, accountLast4 = account.maskedNumber,
            messageCount = 1, postedCount = 1, amount = code.amount.toPlainString(), currency = Currency.SAR.name)) }
        return true
    }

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
        private val LABELS = listOf("الصرف المتبقي", "الرصيد المتبقي").joinToString("|") { Regex.escape(ArabicTextFolding.foldForComparison(it)) }
        private const val CURRENCY = "(?:sar|sr|ريال|ر\\.?س\\.?)"
        private val REMAINING = Regex("(?:$LABELS)\\s*:?\\s*$CURRENCY?\\s*(-?)\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)")

        /** The remaining limit a card message states, negative when the card is over its limit. */
        internal fun remainingLimit(body: String): BigDecimal? = MessageNormalizer().normalize(body).comparisonBody.let { text ->
            REMAINING.find(text)?.let { (it.groupValues[1] + it.groupValues[2].replace(",", "")).toBigDecimalOrNull() }
        }
    }
}
