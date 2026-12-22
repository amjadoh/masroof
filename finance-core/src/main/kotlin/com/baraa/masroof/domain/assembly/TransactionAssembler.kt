package com.baraa.masroof.domain.assembly

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.ids.TransactionIdFactory
import com.baraa.masroof.domain.matching.BankTransferFeePolicy
import com.baraa.masroof.domain.matching.TransactionMatcher
import com.baraa.masroof.domain.matching.TransferMatchCandidate
import com.baraa.masroof.domain.matching.TransferMatchPair
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.BankNetworkType
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.rules.ClassificationEvidence
import com.baraa.masroof.domain.rules.ClassificationResult
import com.baraa.masroof.domain.rules.ContainerKind
import com.baraa.masroof.domain.rules.ResolvedContainerFacts
import com.baraa.masroof.domain.rules.TransactionClassifier
import java.time.Instant

/**
 * Pure assembly of [FinancialTransaction] from validated evidence + ownership.
 * No Room / Android.
 *
 * Passes only facts P8 genuinely knows into P2 classification — never fabricates
 * temporary account/card domain objects or invented account/card types solely to
 * satisfy the classifier. Container ids come from [FinancialContainerIdFactory]
 * on durable known-bank refs.
 */
object TransactionAssembler {
    sealed interface Outcome {
        /**
         * [companions] are rows written and removed with [transaction] in one write,
         * e.g. the transfer fee the source account paid ([feeCompanionId]).
         */
        data class Assembled(
            val transaction: FinancialTransaction,
            val rawSmsIds: List<String>,
            val companions: List<FinancialTransaction> = emptyList(),
        ) : Outcome

        data object PendingMatch : Outcome

        data class NeedsReview(
            val reasons: List<String>,
        ) : Outcome

        data object Ignored : Outcome
    }

    const val REASON_PARSE_REVIEW_REQUIRED = "parse_review_required"
    const val REASON_PARSE_PARTIAL = "parse_partial"
    const val REASON_INVALID_PARSED_EVENT = "invalid_parsed_event"
    const val REASON_UNSUPPORTED_FORMAT = "unsupported_bank_message_format"

    /**
     * Id of the FEE row that belongs to transfer [transactionId]. It carries no SMS
     * link of its own: its evidence is the parent transfer's outgoing message.
     */
    fun feeCompanionId(transactionId: String): String = "$transactionId$FEE_COMPANION_SUFFIX"

    const val FEE_COMPANION_SUFFIX = ":fee"

    private fun feeCompanion(parent: FinancialTransaction, fee: Money?): List<FinancialTransaction> {
        if (fee == null || fee.amount.signum() <= 0 || parent.sourceContainerId == null) return emptyList()
        return listOf(
            FinancialTransaction(
                id = feeCompanionId(parent.id),
                type = FinancialTransactionType.FEE,
                amount = fee,
                occurredAt = parent.occurredAt,
                sourceContainerId = parent.sourceContainerId,
                destinationContainerId = null,
                merchant = null,
                counterparty = parent.counterparty,
                categoryId = null,
                linkedParsedEventIds = emptyList(),
                occurredAtZone = parent.occurredAtZone,
            ),
        )
    }

    /**
     * Hard automation boundary on [ParseStatus].
     *
     * Only [ParseStatus.SUCCESS] parse output may create or update a
     * [FinancialTransaction] automatically. [userConfirmed] is true only when a
     * human correction exists for the evidence; it is never inferred.
     */
    fun isAutomationEligible(event: ParsedEvent, userConfirmed: Boolean = false): Boolean =
        userConfirmed || event.parseStatus == ParseStatus.SUCCESS

    /** Durable review reason for a parse status that blocks automation, or null for SUCCESS / NON_FINANCIAL. */
    fun parseStatusReviewReason(status: ParseStatus): String? =
        when (status) {
            ParseStatus.SUCCESS,
            ParseStatus.NON_FINANCIAL,
            -> null

            ParseStatus.REVIEW_REQUIRED -> REASON_PARSE_REVIEW_REQUIRED
            ParseStatus.PARTIAL -> REASON_PARSE_PARTIAL
            ParseStatus.INVALID -> REASON_INVALID_PARSED_EVENT
            ParseStatus.UNSUPPORTED -> REASON_UNSUPPORTED_FORMAT
        }

    /**
     * Assemble a single ParsedEvent when possible.
     *
     * [sourceOwnership]/[destinationOwnership]/[cardOwnership] come from P7.
     * [receivedAt] is the RawSms receipt fallback clock.
     * [userConfirmed] lifts the [ParseStatus] gate for user-corrected evidence only.
     */
    fun assembleSingle(
        event: ParsedEvent,
        receivedAt: Instant,
        sourceOwnership: OwnershipStatus,
        destinationOwnership: OwnershipStatus,
        cardOwnership: OwnershipStatus,
        loanOwnership: OwnershipStatus = OwnershipStatus.UNKNOWN,
        loanType: LoanType? = null,
        transactionOccurredAt: Instant = receivedAt,
        userConfirmed: Boolean = false,
        occurredAtZone: java.time.ZoneId? = null,
        deferIntraBankPairing: Boolean = true,
        knownCardType: CardType? = null,
        transferFee: Money? = null,
    ): Outcome {
        when (event.messageFamily) {
            MessageFamily.OTP,
            MessageFamily.BALANCE_NOTICE,
            MessageFamily.NON_FINANCIAL,
            -> return Outcome.Ignored

            MessageFamily.UNKNOWN ->
                return Outcome.NeedsReview(listOf("unknown_message_family"))

            else -> Unit
        }

        if (!isAutomationEligible(event, userConfirmed)) {
            val reason = parseStatusReviewReason(event.parseStatus)
                ?: return Outcome.Ignored
            return Outcome.NeedsReview(
                listOfNotNull(reason, "missing_amount".takeIf { event.amount == null }),
            )
        }

        if (event.amount == null) return Outcome.NeedsReview(listOf("missing_amount"))

        // Transfers with an UNKNOWN-bank side cannot be finalized without a match.
        if (event.messageFamily == MessageFamily.TRANSFER_OUT ||
            event.messageFamily == MessageFamily.TRANSFER_IN
        ) {
            if (hasUnknownBankSide(event)) {
                return Outcome.PendingMatch
            }
        }

        val sourceFacts = accountFacts(event.sourceAccountRef, sourceOwnership)
        val destinationFacts = when (event.messageFamily) {
            MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP ->
                cardFacts(event.cardRef, cardOwnership, knownCardType)
                    ?: accountFacts(event.destinationAccountRef, destinationOwnership)

            MessageFamily.FINANCING_INSTALLMENT ->
                loanFacts(event.bank, loanType, loanOwnership)

            else -> accountFacts(event.destinationAccountRef, destinationOwnership)
        }
        val instrumentFacts = when (event.messageFamily) {
            MessageFamily.PURCHASE ->
                cardFacts(event.cardRef, cardOwnership, knownCardType)
                    ?: accountFacts(event.sourceAccountRef, sourceOwnership)

            else -> null
        }

        val classification = TransactionClassifier.classify(
            ClassificationEvidence(
                messageFamily = event.messageFamily,
                source = sourceFacts,
                destination = destinationFacts,
                instrument = instrumentFacts,
                purchaseChannel = event.purchaseChannel,
                bankNetworkType = event.bankNetworkType,
                loanType = loanType,
            ),
        )

        val type = when (classification) {
            is ClassificationResult.Classified if deferIntraBankPairing &&
                shouldDeferIntraBankUntilPairing(event, classification.transactionType) ->
                return Outcome.PendingMatch

            is ClassificationResult.Classified -> classification.transactionType

            // Conservative purchase: family alone is enough for EXPENSE when amount exists.
            is ClassificationResult.NeedsReview if event.messageFamily == MessageFamily.PURCHASE &&
                classification.tentativeType == FinancialTransactionType.EXPENSE ->
                FinancialTransactionType.EXPENSE

            is ClassificationResult.NeedsReview if event.messageFamily == MessageFamily.TRANSFER_IN ||
                event.messageFamily == MessageFamily.TRANSFER_OUT ->
                return Outcome.PendingMatch

            is ClassificationResult.NeedsReview -> return Outcome.NeedsReview(classification.reasons)
        }
        return buildTransaction(
            type = type,
            occurredAt = transactionOccurredAt,
            event = event,
            loanType = loanType,
            occurredAtZone = occurredAtZone,
            knownCardType = knownCardType,
        ).withOutgoingFee(event, transferFee)
    }

    private fun Outcome.Assembled.withOutgoingFee(event: ParsedEvent, fee: Money?): Outcome.Assembled {
        if (event.messageFamily == MessageFamily.WITHDRAWAL) return copy(companions = feeCompanion(transaction, fee))
        if (event.messageFamily != MessageFamily.TRANSFER_OUT) return this
        if (fee == null && transaction.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT) {
            // The bank's fee hides inside the amount; the transfer is the rest, the fee what the bank kept.
            BankTransferFeePolicy.includedFee(event)?.let { included ->
                val transfer = transaction.copy(amount = transaction.amount - included)
                return copy(transaction = transfer,
                    companions = feeCompanion(transfer, BankTransferFeePolicy.chargedFee(event.bank, included)))
            }
        }
        return copy(companions = feeCompanion(transaction, fee))
    }

    /**
     * Fallback after pair matching failed: post a single owned-side transfer
     * as external in/out instead of waiting forever for a counterpart SMS.
     *
     * Pairing still wins when both events are present in the same reconcile pass.
     * An owned → owned intra-bank leg stays pending while a counterpart is also
     * unmatched, so ambiguous same-window legs are not posted as four self-transfers.
     * A lone owned-owned leg may post so a later counterpart can heal it.
     * Local side not OWNED stays pending.
     *
     * Callers pass only candidates that already passed [isAutomationEligible], including a
     * user's financial confirmation, so the owned-owned leg is not gated a second time.
     */
    fun assembleUnmatchedOwnedTransfer(
        candidate: TransferMatchCandidate,
        pendingCounterparts: List<TransferMatchCandidate> = emptyList(),
        fallbackZone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Outcome {
        val event = candidate.event
        val receivedAt = candidate.receivedAt
        val sourceOwnership = candidate.sourceOwnership
        val destinationOwnership = candidate.destinationOwnership
        when (event.messageFamily) {
            MessageFamily.TRANSFER_OUT,
            MessageFamily.TRANSFER_IN,
            -> Unit
            else -> return Outcome.PendingMatch
        }

        if (event.amount == null) return Outcome.NeedsReview(listOf("missing_amount"))

        if (TransactionMatcher.hasPendingIntraBankCounterpart(candidate, pendingCounterparts)) {
            return Outcome.PendingMatch
        }
        if (sourceOwnership == OwnershipStatus.OWNED &&
            destinationOwnership == OwnershipStatus.OWNED
        ) {
            val transactionOccurredAt = TransactionTiming.effectiveOccurredAt(candidate, fallbackZone)
            return assembleSingle(
                event = event,
                receivedAt = receivedAt,
                sourceOwnership = sourceOwnership,
                destinationOwnership = destinationOwnership,
                cardOwnership = OwnershipStatus.UNKNOWN,
                transactionOccurredAt = transactionOccurredAt,
                occurredAtZone = TransactionTiming.zoneFor(event.bank, fallback = fallbackZone),
                deferIntraBankPairing = false,
                transferFee = candidate.transferFee,
                userConfirmed = true,
            )
        }

        val transactionOccurredAt = TransactionTiming.effectiveOccurredAt(candidate, fallbackZone)
        val zone = TransactionTiming.zoneFor(event.bank, fallback = fallbackZone)

        val type = when (event.messageFamily) {
            MessageFamily.TRANSFER_OUT -> {
                if (sourceOwnership != OwnershipStatus.OWNED) {
                    return Outcome.PendingMatch
                }
                val sourceRef = event.sourceAccountRef
                    ?: return Outcome.NeedsReview(listOf("missing_source"))
                FinancialContainerIdFactory.accountId(sourceRef)
                    ?: return Outcome.NeedsReview(listOf("source_not_durable"))
                FinancialTransactionType.EXTERNAL_TRANSFER_OUT
            }

            MessageFamily.TRANSFER_IN -> {
                if (destinationOwnership != OwnershipStatus.OWNED) {
                    return Outcome.PendingMatch
                }
                val destRef = event.destinationAccountRef
                    ?: return Outcome.NeedsReview(listOf("missing_destination"))
                FinancialContainerIdFactory.accountId(destRef)
                    ?: return Outcome.NeedsReview(listOf("destination_not_durable"))
                FinancialTransactionType.EXTERNAL_TRANSFER_IN
            }
        }
        return buildTransaction(
            type = type,
            occurredAt = transactionOccurredAt,
            event = event,
            occurredAtZone = zone,
        ).withOutgoingFee(event, candidate.transferFee)
    }

    /**
     * An incoming transfer of the owner's own money, proven by the caller: from the owner's account in a bank
     * that reports nothing ([ownSource]), or cash the owner deposited (null). One SELF_TRANSFER, never income.
     */
    fun assembleTransferFromOwnAccount(
        candidate: TransferMatchCandidate,
        ownSource: AccountReference?,
        fallbackZone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Outcome {
        val event = candidate.event
        if (event.messageFamily != MessageFamily.TRANSFER_IN || candidate.destinationOwnership != OwnershipStatus.OWNED) {
            return Outcome.PendingMatch
        }
        if (event.amount == null) return Outcome.NeedsReview(listOf("missing_amount"))
        val destinationId = event.destinationAccountRef?.let(FinancialContainerIdFactory::accountId)
            ?: return Outcome.NeedsReview(listOf("destination_not_durable"))
        val sourceId = ownSource?.let {
            FinancialContainerIdFactory.accountId(it) ?: return Outcome.NeedsReview(listOf("source_not_durable"))
        }
        if (sourceId == destinationId) return Outcome.PendingMatch
        return Outcome.Assembled(
            transaction = FinancialTransaction.fromSingleEvent(
                event = event,
                type = FinancialTransactionType.SELF_TRANSFER,
                occurredAt = TransactionTiming.effectiveOccurredAt(candidate, fallbackZone),
                sourceContainerId = sourceId,
                destinationContainerId = destinationId,
                occurredAtZone = TransactionTiming.zoneFor(event.bank, fallback = fallbackZone).id,
            ),
            rawSmsIds = listOf(event.rawSmsId),
        )
    }

    /**
     * Assemble a mutually unique OUT↔IN pair into one SELF_TRANSFER when both
     * local known-bank endpoints resolve OWNED.
     */
    fun assembleMatchedPair(
        pair: TransferMatchPair,
        outgoingSourceOwnership: OwnershipStatus,
        incomingDestinationOwnership: OwnershipStatus,
        fallbackZone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Outcome {
        if (outgoingSourceOwnership != OwnershipStatus.OWNED) {
            return Outcome.PendingMatch
        }
        if (incomingDestinationOwnership != OwnershipStatus.OWNED) {
            return Outcome.PendingMatch
        }

        val out = pair.outgoing.event
        val inn = pair.incoming.event
        if (out.amount == null) return Outcome.NeedsReview(listOf("missing_amount"))
        // The destination received the incoming amount; any fee the sender paid is its own row.
        val amount = inn.amount
        if (amount == null || (amount != out.amount && !TransactionMatcher.compatiblePair(pair.outgoing, pair.incoming))) {
            return Outcome.NeedsReview(listOf("matched_pair_amount_mismatch"))
        }

        val sourceRef = out.sourceAccountRef
            ?: return Outcome.NeedsReview(listOf("matched_pair_missing_source"))
        val destRef = inn.destinationAccountRef
            ?: return Outcome.NeedsReview(listOf("matched_pair_missing_destination"))
        if (sourceRef.bank == Bank.UNKNOWN || destRef.bank == Bank.UNKNOWN) {
            return Outcome.NeedsReview(listOf("matched_pair_requires_known_bank_endpoints"))
        }

        val sourceId = FinancialContainerIdFactory.accountId(sourceRef)
            ?: return Outcome.NeedsReview(listOf("matched_pair_source_not_durable"))
        val destId = FinancialContainerIdFactory.accountId(destRef)
            ?: return Outcome.NeedsReview(listOf("matched_pair_destination_not_durable"))

        val classification = TransactionClassifier.classify(
            ClassificationEvidence(
                messageFamily = MessageFamily.TRANSFER_OUT,
                source = ResolvedContainerFacts(
                    kind = ContainerKind.ACCOUNT,
                    ownership = OwnershipStatus.OWNED,
                ),
                destination = ResolvedContainerFacts(
                    kind = ContainerKind.ACCOUNT,
                    ownership = OwnershipStatus.OWNED,
                ),
                bankNetworkType = out.bankNetworkType,
            ),
        )

        if (classification !is ClassificationResult.Classified ||
            classification.transactionType != FinancialTransactionType.SELF_TRANSFER
        ) {
            return Outcome.NeedsReview(
                listOf("matched_pair_not_self_transfer") + classification.reasons,
            )
        }

        // Both wall clocks are read in the zone the pair stores, so a later stale-link check that
        // re-reads them with that zone finds the same instant instead of unlinking the pair.
        val zone = TransactionTiming.zoneFor(out.bank, fallback = fallbackZone)
        val occurredAt = listOf(pair.outgoing, pair.incoming)
            .minOf { TransactionTiming.effectiveOccurredAt(it, fallbackZone, persistedZoneId = zone.id) }

        val rawSmsIds = listOf(out.rawSmsId, inn.rawSmsId).sorted()
        val linked = listOf(out.id, inn.id).sorted()
        val tx = FinancialTransaction(
            id = TransactionIdFactory.fromRawSmsIds(rawSmsIds),
            type = FinancialTransactionType.SELF_TRANSFER,
            amount = amount,
            occurredAt = occurredAt,
            sourceContainerId = sourceId,
            destinationContainerId = destId,
            merchant = null,
            counterparty = out.counterparty ?: inn.counterparty,
            categoryId = null,
            linkedParsedEventIds = linked,
            occurredAtZone = zone.id,
        )
        return Outcome.Assembled(tx, rawSmsIds, feeCompanion(tx, TransactionMatcher.transferFee(pair.outgoing, pair.incoming)))
    }

    private fun hasUnknownBankSide(event: ParsedEvent): Boolean =
        event.sourceAccountRef?.bank == Bank.UNKNOWN ||
            event.destinationAccountRef?.bank == Bank.UNKNOWN

    private fun shouldDeferIntraBankUntilPairing(
        event: ParsedEvent,
        transactionType: FinancialTransactionType,
    ): Boolean {
        if (event.messageFamily != MessageFamily.TRANSFER_IN &&
            event.messageFamily != MessageFamily.TRANSFER_OUT
        ) {
            return false
        }
        if (transactionType == FinancialTransactionType.SELF_TRANSFER) {
            return true
        }
        return event.bankNetworkType == BankNetworkType.INTRA_BANK &&
            (
                transactionType == FinancialTransactionType.EXTERNAL_TRANSFER_IN ||
                    transactionType == FinancialTransactionType.EXTERNAL_TRANSFER_OUT
            )
    }

    private fun accountFacts(
        ref: AccountReference?,
        ownership: OwnershipStatus,
    ): ResolvedContainerFacts? {
        if (ref == null) return null
        val masked = ref.maskedNumber?.trim().orEmpty()
        if (masked.isEmpty()) return null
        return ResolvedContainerFacts(
            kind = ContainerKind.ACCOUNT,
            ownership = ownership,
            knownCardType = null,
        )
    }

    private fun loanFacts(
        bank: Bank,
        loanType: com.baraa.masroof.domain.model.LoanType?,
        ownership: OwnershipStatus,
    ): ResolvedContainerFacts? {
        if (loanType == null || bank == Bank.UNKNOWN) return null
        return ResolvedContainerFacts(
            kind = ContainerKind.LOAN,
            ownership = ownership,
        )
    }

    private fun cardFacts(
        ref: CardReference?,
        ownership: OwnershipStatus,
        knownCardType: CardType? = null,
    ): ResolvedContainerFacts? {
        if (ref == null) return null
        val last4 = ref.last4?.trim().orEmpty()
        if (last4.isEmpty()) return null
        return ResolvedContainerFacts(
            kind = ContainerKind.CARD,
            ownership = ownership,
            knownCardType = knownCardType,
        )
    }

    /**
     * Where a refund lands. A credit card's refund lowers what the card owes: it goes back to the card even when
     * the format is bound to the owner's current account, which never sees that money.
     */
    fun refundDestination(accountId: String?, cardId: String?, creditCard: Boolean): String? =
        if (creditCard && cardId != null) cardId else accountId ?: cardId

    private fun buildTransaction(
        type: FinancialTransactionType,
        occurredAt: Instant,
        event: ParsedEvent,
        loanType: LoanType? = null,
        occurredAtZone: java.time.ZoneId? = null,
        knownCardType: CardType? = null,
    ): Outcome.Assembled {
        val rawSmsIds = listOf(event.rawSmsId)
        val zone = occurredAtZone ?: TransactionTiming.zoneFor(event.bank)
        // Resolve durable ids from references only (null for Bank.UNKNOWN / incomplete).
        val durableSourceAccountId = event.sourceAccountRef?.let(FinancialContainerIdFactory::accountId)
        val durableDestAccountId = event.destinationAccountRef?.let(FinancialContainerIdFactory::accountId)
        val durableCardId = event.cardRef?.let(FinancialContainerIdFactory::cardId)

        val (sourceId, destId) = when (event.messageFamily) {
            MessageFamily.PURCHASE ->
                // Mada/debit purchases debit the current account; credit-card-only SMS has no account ref.
                (durableSourceAccountId ?: durableCardId) to null

            MessageFamily.CARD_PAYMENT, MessageFamily.CARD_TOP_UP ->
                durableSourceAccountId to durableCardId

            // A yearly card fee names only the card it was charged to.
            MessageFamily.BILL_PAYMENT, MessageFamily.FEE ->
                (durableSourceAccountId ?: durableCardId) to null

            MessageFamily.FINANCING_INSTALLMENT ->
                durableSourceAccountId to loanType?.let {
                    FinancialContainerIdFactory.loanId(event.bank, it)
                }

            MessageFamily.REFUND ->
                // Incoming value to the user's container — never put the receiver in source.
                null to refundDestination(durableDestAccountId, durableCardId, creditCard = knownCardType?.name == "CREDIT")

            else ->
                durableSourceAccountId to durableDestAccountId
        }

        return Outcome.Assembled(
            transaction = FinancialTransaction.fromSingleEvent(
                event = event,
                type = type,
                occurredAt = occurredAt,
                sourceContainerId = sourceId,
                destinationContainerId = destId,
                occurredAtZone = zone.id,
            ),
            rawSmsIds = rawSmsIds,
        )
    }
}
