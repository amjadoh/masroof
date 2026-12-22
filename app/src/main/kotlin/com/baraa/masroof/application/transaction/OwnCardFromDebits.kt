package com.baraa.masroof.application.transaction

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.parsing.model.CardSmsChannel
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import java.math.BigDecimal
import java.time.Instant

/**
 * A card that takes its money straight from the owner's own account spends the owner's money, so it is his without a
 * question. One of two facts proves it, for any bank:
 *
 * 1. the balance a message of the card states continues the stated balance of his account at that bank, to the halala;
 * 2. the bank itself calls the card a debit card, and his account is the only account known at that bank.
 *
 * A card with its own money or its own limit proves nothing this way: a credit card, one that is repaid or topped up,
 * or one the owner gave another type. A card he decided about, his or someone else's, is never looked at. Once he said
 * another card of the bank is someone else's, that bank also writes to him about other people: only the balance proves then.
 */
class OwnCardFromDebits(
    private val accounts: AccountRegistryRepository,
    private val cards: CardRegistryRepository,
    private val rawMessages: RawSmsRepository,
    private val onClaimed: (CardReference) -> Unit = {},
) {
    /**
     * Marks as the owner's each undecided card among [seen] that is proven, linked to the account it debits, and
     * returns them. [messagesOf] gives every reading that names a card or an account, whatever the pass itself covers.
     */
    suspend fun claim(seen: List<ParsedEventRecord>, messagesOf: suspend (CardReference?, AccountReference?) -> List<ParsedEventRecord>): List<CardReference> {
        val candidates = seen.mapNotNullTo(linkedSetOf()) { record ->
            record.event.cardRef?.takeIf { it.bank == record.event.bank && it.bank != Bank.UNKNOWN && record.event.messageFamily in SPENDING }
        }.filter { card -> cards.get(card)?.let { it.ownership == OwnershipStatus.UNKNOWN && (it.cardType == null || it.cardType == CardType.DEBIT) } == true }
        if (candidates.isEmpty()) return emptyList()
        val registeredAccounts = accounts.listAll()
        val registeredCards = cards.listAll()
        return candidates.filter { card ->
            val own = registeredAccounts.filter { it.bank == card.bank && it.ownership == OwnershipStatus.OWNED }
                .map { AccountReference(it.bank, it.maskedNumber) }
            if (own.isEmpty()) return@filter false
            val messages = messagesOf(card, null).filter { it.event.cardRef == card && it.event.bank == card.bank && it.event.parseStatus == ParseStatus.SUCCESS }
            if (messages.any(::hasItsOwnMoney)) return@filter false
            val debited = if (messages.any { it.stated() != null }) own.filter { continuesBalance(messages, messagesOf(null, it), it) }.singleOrNull()
                else own.singleOrNull()?.takeIf {
                    messages.any { it.details.cardSmsChannel == CardSmsChannel.DEBIT } && registeredAccounts.count { it.bank == card.bank } == 1 &&
                        registeredCards.none { it.bank == card.bank && it.ownership == OwnershipStatus.EXTERNAL }
                }
            if (debited == null || cards.resolve(card) != OwnershipStatus.UNKNOWN) return@filter false
            cards.setOwnership(card, OwnershipStatus.OWNED)
            cards.linkDebitToAccount(card, debited)
            onClaimed(card)
            true
        }
    }

    /** A limit, a bill, a repayment or a top-up: the card holds or owes money apart from the account. */
    private fun hasItsOwnMoney(record: ParsedEventRecord): Boolean =
        record.details.cardSmsChannel == CardSmsChannel.CREDIT || record.details.cardSmsChannel == CardSmsChannel.STATEMENT ||
            record.details.outstandingBalance != null || record.details.paymentDueDate != null ||
            record.event.messageFamily == MessageFamily.CARD_PAYMENT || record.event.messageFamily == MessageFamily.CARD_TOP_UP

    private class Step(val at: Instant, val byCard: Boolean, val moved: BigDecimal?, val left: BigDecimal?)

    /**
     * Whether a debit by the card and the message of [account] right beside it state balances one step apart. Only
     * neighbours are compared, so a message that never came leaves it unproven, never wrongly proven.
     */
    private suspend fun continuesBalance(ofCard: List<ParsedEventRecord>, ofAccount: List<ParsedEventRecord>, account: AccountReference): Boolean {
        val own = ofAccount.filter { it.event.cardRef == null && it.event.parseStatus == ParseStatus.SUCCESS && it.localAccount() == account }
        val arrived = rawMessages.getByIds((ofCard + own).map { it.event.rawSmsId }).associate { it.id to it.receivedAt }
        val steps = (ofCard.map { it to true } + own.map { it to false }).mapNotNull { (record, byCard) ->
            Step(arrived[record.event.rawSmsId] ?: return@mapNotNull null, byCard, record.moved(), record.stated())
        }.sortedBy { it.at }
        return steps.zipWithNext().any { (before, after) ->
            val moved = after.moved
            before.byCard != after.byCard && before.at < after.at && before.left != null && after.left != null && moved != null &&
                before.left.add(moved).compareTo(after.left) == 0
        }
    }

    private fun ParsedEventRecord.localAccount(): AccountReference? =
        if (event.messageFamily == MessageFamily.TRANSFER_IN || event.messageFamily == MessageFamily.REFUND) event.destinationAccountRef else event.sourceAccountRef

    private fun ParsedEventRecord.stated(): BigDecimal? = details.availableBalance?.takeIf { it.currency == Currency.SAR }?.amount
        ?: details.negativeAvailableBalance?.takeIf { it.currency == Currency.SAR }?.amount?.negate()

    /** What the message did to the balance: null when it cannot be said in riyals. */
    private fun ParsedEventRecord.moved(): BigDecimal? {
        val amount = event.amount?.takeIf { it.currency == Currency.SAR && it.amount.signum() > 0 }?.amount ?: return null
        val fee = (details.transferFee ?: details.internationalFee)?.amount ?: BigDecimal.ZERO
        return when (event.messageFamily) {
            MessageFamily.TRANSFER_IN, MessageFamily.REFUND -> amount
            MessageFamily.TRANSFER_OUT, MessageFamily.PURCHASE, MessageFamily.WITHDRAWAL, MessageFamily.BILL_PAYMENT,
            MessageFamily.FEE, MessageFamily.CARD_PAYMENT, MessageFamily.FINANCING_INSTALLMENT -> amount.add(fee).negate()
            else -> null
        }
    }

    private companion object {
        val SPENDING = setOf(MessageFamily.PURCHASE, MessageFamily.WITHDRAWAL)
    }
}
