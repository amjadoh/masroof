package com.baraa.masroof.domain.matching

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.BankNetworkType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParsedEvent
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.util.Locale

/**
 * Facts required for conservative TRANSFER_OUT ↔ TRANSFER_IN matching.
 * Does not import parsing-layer types.
 */
data class TransferMatchCandidate(
    val event: ParsedEvent,
    val transactionReference: String?,
    val occurredAtLocal: LocalDateTime?,
    val receivedAt: Instant,
    val sourceOwnership: OwnershipStatus,
    val destinationOwnership: OwnershipStatus,
    /**
     * Caller-supplied instant for this leg: local wall time in the bank zone when
     * present, otherwise [receivedAt]. The matcher does not read a clock or zone.
     * Used only when exactly one leg has [occurredAtLocal].
     */
    val effectiveOccurredAt: Instant? = null,
    /** Fee the outgoing bank states apart from [amount]; never inferred. */
    val transferFee: Money? = null,
) {
    val amount: Money? get() = event.amount
}

data class TransferMatchPair(
    val outgoing: TransferMatchCandidate,
    val incoming: TransferMatchCandidate,
)

/**
 * Pure conservative transfer-pair matcher. No Room / Android.
 *
 * Requires exact Money equality, documented time window, OWNED local sides,
 * mutually unique relationship, and at least one strong identity bridge.
 * The one amount exception is an outgoing debit that exceeds the received amount
 * by at most [MAX_INCLUDED_TRANSFER_FEE] under a reference or account-suffix
 * bridge: the sending bank included its own fee in the debited amount.
 */
object TransactionMatcher {
    /** Maximum |t1 − t2| for automatic transfer pairing. */
    val TRANSFER_MATCH_WINDOW: Duration = Duration.ofMinutes(10)

    /**
     * Window for two legs that state the same transaction reference. The reference is the identity, so the clocks
     * only have to agree on the day: one bank may write the hour the money left and the other the hour it posted.
     */
    val REFERENCE_MATCH_WINDOW: Duration = Duration.ofHours(24)

    /** The widest window a leg stating [reference] can pair in. */
    fun windowFor(reference: String?): Duration =
        if (normalizedReference(reference).isEmpty()) TRANSFER_MATCH_WINDOW else REFERENCE_MATCH_WINDOW

    /** Largest sending-bank fee accepted inside a debited amount (local transfer fees). */
    val MAX_INCLUDED_TRANSFER_FEE: java.math.BigDecimal = java.math.BigDecimal("5.75")

    /**
     * Fee the source account paid on top of the received amount: the fee the
     * outgoing bank stated, otherwise the amount difference of a compatible pair
     * plus what [BankTransferFeePolicy] says the bank adds to it.
     */
    fun transferFee(outgoing: TransferMatchCandidate, incoming: TransferMatchCandidate): Money? {
        outgoing.transferFee?.let { return it.takeIf { fee -> fee.amount.signum() > 0 } }
        val out = outgoing.amount ?: return null
        val inn = incoming.amount ?: return null
        if (out.currency != inn.currency || out.amount <= inn.amount) return null
        return BankTransferFeePolicy.chargedFee(outgoing.event.bank, out - inn)
    }

    /**
     * Pairs transfer legs inside the caller-supplied candidate set.
     *
     * Callers pass a receipt or bank-local window, not the whole ledger.
     * An exact shared reference or equal bank-local time wins over any other
     * candidate that is merely inside [TRANSFER_MATCH_WINDOW]. Equal best
     * candidates stay unpaired.
     */
    fun findMutuallyUniquePairs(
        candidates: List<TransferMatchCandidate>,
    ): List<TransferMatchPair> {
        val outgoing = candidates.filter {
            it.event.messageFamily == MessageFamily.TRANSFER_OUT &&
                it.event.amount != null &&
                it.sourceOwnership == OwnershipStatus.OWNED
        }
        val incoming = candidates.filter {
            it.event.messageFamily == MessageFamily.TRANSFER_IN &&
                it.event.amount != null &&
                it.destinationOwnership == OwnershipStatus.OWNED
        }

        if (outgoing.isEmpty() || incoming.isEmpty()) return emptyList()
        // Equal-amount edges outrank included-fee edges, so existing partners are kept.
        return uniqueBestPairs(outgoing, incoming)
    }

    private fun uniqueBestPairs(
        outs: List<TransferMatchCandidate>,
        inns: List<TransferMatchCandidate>,
    ): List<TransferMatchPair> {
        val edges = mutableListOf<RankedPair>()
        for (outgoing in outs) {
            for (incoming in inns) {
                val rank = pairRank(outgoing, incoming) ?: continue
                edges += RankedPair(outgoing, incoming, rank)
            }
        }
        if (edges.isEmpty()) return emptyList()

        val bestForOut = edges.groupBy { it.outgoing.event.id }.mapValues { (_, group) ->
            val best = group.minOf { it.rank }
            group.filter { it.rank == best }
        }
        val bestForIn = edges.groupBy { it.incoming.event.id }.mapValues { (_, group) ->
            val best = group.minOf { it.rank }
            group.filter { it.rank == best }
        }

        val pairs = mutableListOf<TransferMatchPair>()
        for ((outId, outEdges) in bestForOut) {
            if (outEdges.size != 1) continue
            val edge = outEdges.single()
            val inEdges = bestForIn[edge.incoming.event.id].orEmpty()
            if (inEdges.size != 1 || inEdges.single().outgoing.event.id != outId) continue
            pairs += TransferMatchPair(edge.outgoing, edge.incoming)
        }
        return pairs
    }

    /**
     * Best identity for a compatible pair. Lower ordinal is stronger.
     * [WINDOW] is only the best rank when nothing more specific is compatible.
     */
    private enum class PairRank {
        REFERENCE,
        EXACT_LOCAL_TIME,
        EXACT_RECEIPT,
        WINDOW,
        INCLUDED_FEE_REFERENCE,
        INCLUDED_FEE_EXACT_LOCAL_TIME,
        INCLUDED_FEE_EXACT_RECEIPT,
        INCLUDED_FEE_WINDOW,
        /** Bridged only by the holder's name ([hasSameHolderBridge]): every other bridge wins over it, whatever the time. */
        HOLDER,
    }

    private data class RankedPair(
        val outgoing: TransferMatchCandidate,
        val incoming: TransferMatchCandidate,
        val rank: PairRank,
    )

    private fun pairRank(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): PairRank? {
        if (!compatiblePair(outgoing, incoming)) return null
        if (referencesConflict(outgoing, incoming) || !hasStrongBridge(outgoing, incoming)) return PairRank.HOLDER
        val offset = if (outgoing.amount == incoming.amount) 0 else PairRank.INCLUDED_FEE_REFERENCE.ordinal
        val outRef = normalizedReference(outgoing.transactionReference)
        val inRef = normalizedReference(incoming.transactionReference)
        val outLocal = outgoing.occurredAtLocal
        val inLocal = incoming.occurredAtLocal
        val identity = when {
            outRef.isNotEmpty() && outRef == inRef -> PairRank.REFERENCE
            outLocal != null && outLocal == inLocal -> PairRank.EXACT_LOCAL_TIME
            outLocal == null && inLocal == null && outgoing.receivedAt == incoming.receivedAt -> PairRank.EXACT_RECEIPT
            else -> PairRank.WINDOW
        }
        return PairRank.values()[identity.ordinal + offset]
    }

    private fun normalizedReference(value: String?): String =
        value?.trim()?.lowercase(Locale.ROOT).orEmpty()

    private fun referencesConflict(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        val outRef = normalizedReference(outgoing.transactionReference)
        val inRef = normalizedReference(incoming.transactionReference)
        return outRef.isNotEmpty() && inRef.isNotEmpty() && outRef != inRef
    }

    fun compatiblePair(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        if (outgoing.event.id == incoming.event.id) return false
        if (outgoing.event.rawSmsId == incoming.event.rawSmsId) return false
        if (outgoing.event.messageFamily != MessageFamily.TRANSFER_OUT) return false
        if (incoming.event.messageFamily != MessageFamily.TRANSFER_IN) return false

        val outAmount = outgoing.event.amount ?: return false
        val inAmount = incoming.event.amount ?: return false
        if (outAmount != inAmount && !includesSendingFee(outgoing, incoming)) return false

        if (outgoing.sourceOwnership != OwnershipStatus.OWNED) return false
        if (incoming.destinationOwnership != OwnershipStatus.OWNED) return false
        val source = outgoing.event.sourceAccountRef
        val destination = incoming.event.destinationAccountRef
        if (source != null && source.bank != Bank.UNKNOWN && source == destination) return false
        // Two banks number one movement each in their own way; the holder's name bridges such a pair instead.
        val holder = holderBridge(outgoing, incoming)
        if (referencesConflict(outgoing, incoming) && !holder) return false

        if (!withinWindow(outgoing, incoming, if (hasReferenceBridge(outgoing, incoming)) REFERENCE_MATCH_WINDOW else TRANSFER_MATCH_WINDOW)) return false
        return holder || hasStrongBridge(outgoing, incoming)
    }

    /**
     * [hasSameHolderBridge] for equal amounts (an included fee needs a reference or suffix bridge) and an incoming
     * leg that did not arrive before the money left (one minute of clock skew).
     */
    private fun holderBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        if (outgoing.amount == null || outgoing.amount != incoming.amount) return false
        if (!hasSameHolderBridge(outgoing.event, incoming.event)) return false
        val outLocal = outgoing.occurredAtLocal
        val inLocal = incoming.occurredAtLocal
        val delta = when {
            outLocal != null && inLocal != null -> Duration.between(outLocal, inLocal)
            outLocal == null && inLocal == null -> Duration.between(outgoing.receivedAt, incoming.receivedAt)
            else -> Duration.between(
                outgoing.effectiveOccurredAt ?: return false,
                incoming.effectiveOccurredAt ?: return false,
            )
        }
        return delta >= HOLDER_CLOCK_SKEW.negated()
    }

    /**
     * An inter-bank transfer whose beneficiary on the OUT leg is the sender on the IN leg, e.g. one bank's
     * "to: FIRST PERS**" and the STC wallet's "From FIRST PERSON" a minute later. With the OUT source and the IN
     * destination both owned (the caller's check) that person holds both accounts, so it is a move between the
     * user's own accounts. The two banks differ and neither leg names a bank the other contradicts; one name may be
     * masked with trailing `*`, its visible part a prefix of the other, written in full. Short or single-word names
     * never bridge, and neither do two masked ones. (Upstream #456.)
     */
    fun hasSameHolderBridge(
        outgoing: ParsedEvent,
        incoming: ParsedEvent,
    ): Boolean {
        if (outgoing.messageFamily != MessageFamily.TRANSFER_OUT) return false
        if (incoming.messageFamily != MessageFamily.TRANSFER_IN) return false
        if (outgoing.bankNetworkType != BankNetworkType.INTER_BANK) return false
        if (incoming.bankNetworkType == BankNetworkType.INTRA_BANK) return false
        if (outgoing.bank == Bank.UNKNOWN || incoming.bank == Bank.UNKNOWN || outgoing.bank == incoming.bank) return false
        val outDestinationBank = outgoing.destinationAccountRef?.bank
        if (outDestinationBank != null && outDestinationBank != Bank.UNKNOWN && !namesBank(outDestinationBank, incoming.bank)) return false
        val inSourceBank = incoming.sourceAccountRef?.bank
        if (inSourceBank != null && inSourceBank != Bank.UNKNOWN && !namesBank(inSourceBank, outgoing.bank)) return false
        return sameHolderName(outgoing.counterparty, incoming.counterparty)
    }

    private val HOLDER_CLOCK_SKEW: Duration = Duration.ofMinutes(1)

    /**
     * True when [first] and [second] are one holder's name under the [hasSameHolderBridge] rules: both at least
     * two words, at most one of them masked, the masked one a start of the other.
     */
    fun sameHolderName(first: String?, second: String?): Boolean {
        val a = HolderName.of(first) ?: return false
        val b = HolderName.of(second) ?: return false
        return when {
            a.masked && b.masked -> false
            a.masked -> a.isStartOf(b.visible)
            b.masked -> b.isStartOf(a.visible)
            else -> a.visible == b.visible
        }
    }

    /**
     * True when [short] is the owner's [full] name written shorter, as another bank prints it: both unmasked,
     * [short] three words or more, and exactly one middle name left out after the father's (a bank that drops the
     * grandfather's name). First name, father's name and family name all agree. Two words are never enough: brothers
     * share the family name; nor is a name that skips the father's: that is another branch of the family.
     */
    fun isShortFormOfHolderName(full: String?, short: String?): Boolean {
        val a = HolderName.of(full)?.takeUnless { it.masked } ?: return false
        val b = HolderName.of(short)?.takeUnless { it.masked } ?: return false
        val long = a.visible.split(' ')
        val brief = b.visible.split(' ')
        if (brief.size < 3 || brief.size != long.size - 1 || brief[0] != long[0] || brief[1] != long[1] || brief.last() != long.last()) return false
        return (2 until long.size - 1).any { dropped -> long.filterIndexed { index, _ -> index != dropped } == brief }
    }

    /** A name complete enough to identify a holder: unmasked, two words or more. */
    fun isFullHolderName(name: String?): Boolean = HolderName.of(name)?.masked == false

    /**
     * A bank whose accounts sit on another bank's IBANs. A sending bank names the IBAN's bank, so SNB writes
     * «عبر:ARAB NATIONAL BANK» for a transfer to the user's Barq wallet, and SNB's incoming message names ANB for
     * money sent from it. Only the bank name is relaxed: the account suffix, amount, window and ownership still decide.
     */
    private val IBAN_HOST: Map<Bank, Bank> = mapOf(Bank("BANK_BARQ") to Bank("BANK_ANB"))

    /**
     * The banks whose accounts carry IBANs of [stated]: a transfer «عبر [stated]» to an IBAN ending in the digits of
     * the owner's account in one of them went to that account, whether or not that bank's own message ever arrives.
     */
    fun banksHostedBy(stated: Bank): List<Bank> = IBAN_HOST.filterValues { it == stated }.keys.toList()

    /** True when a leg that names [stated] as the other side's bank describes [actual] (the same bank or its IBAN host). */
    fun namesBank(stated: Bank, actual: Bank): Boolean = stated == actual || IBAN_HOST[actual] == stated

    /**
     * A counterparty name as the holder bridge compares it: upper case, single spaces, trailing `*` mask removed.
     * At least 8 visible characters in two words, the last of them 3 letters or more ("FIRST PERS**", not "FIRST P**").
     */
    private data class HolderName(val visible: String, val masked: Boolean, val maskedWholeWords: Boolean) {
        /** A masked name starts [full]; a mask after a space hides whole words, so "FIRST PERSON **" is not "FIRST PERSONA". */
        fun isStartOf(full: String): Boolean =
            full == visible || full.startsWith(if (maskedWholeWords) "$visible " else visible)

        companion object {
            private const val MIN_VISIBLE = 8
            private const val MIN_LAST_WORD = 3
            private val SPACES = Regex("\\s+")

            fun of(raw: String?): HolderName? {
                val text = raw?.trim()?.uppercase(Locale.ROOT)?.replace(SPACES, " ") ?: return null
                val visible = text.trimEnd('*', ' ')
                if (visible.length < MIN_VISIBLE || ' ' !in visible || '*' in visible) return null
                if (visible.substringAfterLast(' ').length < MIN_LAST_WORD) return null
                return HolderName(visible, masked = visible.length != text.length, maskedWholeWords = text.trimEnd('*').endsWith(' '))
            }
        }
    }

    private fun withinWindow(
        a: TransferMatchCandidate,
        b: TransferMatchCandidate,
        window: Duration = TRANSFER_MATCH_WINDOW,
    ): Boolean {
        val aLocal = a.occurredAtLocal
        val bLocal = b.occurredAtLocal
        if (aLocal != null && bLocal != null) return within(java.time.Duration.between(aLocal, bLocal), window)
        if (aLocal == null && bLocal == null) return within(java.time.Duration.between(a.receivedAt, b.receivedAt), window)
        val aEffective = a.effectiveOccurredAt ?: return false
        val bEffective = b.effectiveOccurredAt ?: return false
        return within(java.time.Duration.between(aEffective, bEffective), window)
    }

    // Exact and symmetric: whole seconds rounded toward negative infinity, so -600.5 s and +600.5 s differed.
    private fun within(delta: java.time.Duration, window: Duration): Boolean = delta.abs() <= window

    /**
     * The outgoing bank debited the received amount plus its own unstated fee.
     * Only an identity that does not depend on the amount may pair such legs.
     */
    private fun includesSendingFee(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        if (outgoing.transferFee != null) return false
        val out = outgoing.amount ?: return false
        val inn = incoming.amount ?: return false
        if (out.currency != inn.currency) return false
        val fee = out.amount - inn.amount
        if (fee.signum() <= 0 || fee > MAX_INCLUDED_TRANSFER_FEE) return false
        return hasReferenceBridge(outgoing, incoming) || hasDestinationSuffixBridge(outgoing, incoming)
    }

    private fun hasReferenceBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        val outRef = normalizedReference(outgoing.transactionReference)
        val inRef = normalizedReference(incoming.transactionReference)
        return outRef.isNotEmpty() && outRef == inRef
    }

    private fun hasStrongBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        if (hasReferenceBridge(outgoing, incoming)) return true

        if (hasIntraBankAccountBridge(outgoing, incoming)) return true

        if (hasDestinationSuffixBridge(outgoing, incoming)) return true

        return outgoing.amount == incoming.amount && hasNamedDestinationBankBridge(outgoing, incoming)
    }

    /**
     * The sending bank names the receiving bank without an account suffix, the
     * incoming message comes from that bank, and any source it states is the
     * sender's own account suffix. Both banks are known and different.
     */
    private fun hasNamedDestinationBankBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        val outSource = outgoing.event.sourceAccountRef ?: return false
        val outDest = outgoing.event.destinationAccountRef ?: return false
        if (outSource.bank == Bank.UNKNOWN || outDest.bank == Bank.UNKNOWN) return false
        if (outSource.bank != outgoing.event.bank || outDest.bank == outSource.bank) return false
        if (!outDest.maskedNumber?.trim().isNullOrEmpty()) return false
        val sourceSuffix = outSource.maskedNumber?.trim().orEmpty()
        if (sourceSuffix.isEmpty()) return false
        val inDest = incoming.event.destinationAccountRef ?: return false
        if (!namesBank(outDest.bank, incoming.event.bank) || !namesBank(outDest.bank, inDest.bank)) return false
        val inSource = incoming.event.sourceAccountRef ?: return true
        if (inSource.bank != Bank.UNKNOWN && !namesBank(inSource.bank, outSource.bank)) return false
        return inSource.maskedNumber?.trim().orEmpty() == sourceSuffix
    }

    private fun hasDestinationSuffixBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean {
        // Destination suffix bridge; known endpoints must describe different banks.
        val outDest = outgoing.event.destinationAccountRef ?: return false
        val inDest = incoming.event.destinationAccountRef ?: return false
        if (inDest.bank == Bank.UNKNOWN) return false
        if (outDest.bank != Bank.UNKNOWN) {
            if (!namesBank(outDest.bank, inDest.bank)) return false
            val sourceBank = outgoing.event.sourceAccountRef?.bank ?: return false
            if (sourceBank == Bank.UNKNOWN || sourceBank == outDest.bank) return false
        }
        val outSuffix = outDest.maskedNumber?.trim().orEmpty()
        val inSuffix = inDest.maskedNumber?.trim().orEmpty()
        if (outSuffix.isEmpty() || inSuffix.isEmpty()) return false
        return outSuffix == inSuffix
    }

    /**
     * True when an OUT leg and an IN leg describe the same intra-bank movement
     * (matching source/destination account suffixes on known-bank refs).
     */
    fun hasIntraBankAccountBridge(
        outgoing: TransferMatchCandidate,
        incoming: TransferMatchCandidate,
    ): Boolean = hasIntraBankAccountBridge(outgoing.event, incoming.event)

    fun hasIntraBankAccountBridge(
        outgoing: ParsedEvent,
        incoming: ParsedEvent,
    ): Boolean {
        if (outgoing.messageFamily != MessageFamily.TRANSFER_OUT) return false
        if (incoming.messageFamily != MessageFamily.TRANSFER_IN) return false
        if (outgoing.bankNetworkType != BankNetworkType.INTRA_BANK) {
            return false
        }
        if (incoming.bankNetworkType != BankNetworkType.INTRA_BANK) {
            return false
        }

        val outSource = outgoing.sourceAccountRef ?: return false
        val outDest = outgoing.destinationAccountRef ?: return false
        val inSource = incoming.sourceAccountRef ?: return false
        val inDest = incoming.destinationAccountRef ?: return false

        if (outSource.bank == Bank.UNKNOWN || outDest.bank == Bank.UNKNOWN) return false
        if (inSource.bank == Bank.UNKNOWN || inDest.bank == Bank.UNKNOWN) return false

        val outSourceSuffix = outSource.maskedNumber?.trim().orEmpty()
        val outDestSuffix = outDest.maskedNumber?.trim().orEmpty()
        val inSourceSuffix = inSource.maskedNumber?.trim().orEmpty()
        val inDestSuffix = inDest.maskedNumber?.trim().orEmpty()
        if (outSourceSuffix.isEmpty() || outDestSuffix.isEmpty()) return false
        if (inSourceSuffix.isEmpty() || inDestSuffix.isEmpty()) return false
        if (outgoing.bank != incoming.bank) return false
        if (outSource.bank != inSource.bank || outDest.bank != inDest.bank) return false

        return outSourceSuffix == inSourceSuffix && outDestSuffix == inDestSuffix
    }

    /**
     * Whether [candidate] has a pending opposite-leg intra-bank counterpart in [pending].
     * Used to defer single-leg external posting until ownership can confirm self-transfer.
     */
    fun hasPendingIntraBankCounterpart(
        candidate: TransferMatchCandidate,
        pending: List<TransferMatchCandidate>,
    ): Boolean {
        val amount = candidate.event.amount ?: return false
        return pending.any { other ->
            if (other.event.id == candidate.event.id) return@any false
            if (other.event.rawSmsId == candidate.event.rawSmsId) return@any false
            if (other.event.amount != amount) return@any false
            if (!withinWindow(candidate, other)) return@any false

            when (candidate.event.messageFamily) {
                MessageFamily.TRANSFER_OUT ->
                    other.event.messageFamily == MessageFamily.TRANSFER_IN &&
                        hasIntraBankAccountBridge(candidate.event, other.event)

                MessageFamily.TRANSFER_IN ->
                    other.event.messageFamily == MessageFamily.TRANSFER_OUT &&
                        hasIntraBankAccountBridge(other.event, candidate.event)

                else -> false
            }
        }
    }
}
