package com.baraa.masroof.domain.matching

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.BankNetworkType
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import java.time.Instant
import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A transfer from the user's SNB account to his own Barq wallet. Barq wallets sit on ANB IBANs, so SNB's older
 * wording names «ARAB NATIONAL BANK» as the receiving bank, while the wallet's own message comes from Barq.
 * SNB debits the amount plus its fee. Fictional values.
 */
class IbanHostTransferMatcherTest {
    private val snb = Bank("BANK_SNB")
    private val anb = Bank("BANK_ANB")
    private val barq = Bank("BANK_BARQ")

    @Test
    fun aTransferToTheWalletsIbanBankPairsWithTheWalletsIncomingLeg() {
        val out = outgoing(destination = AccountReference(anb, "1234"))
        val inn = incoming(barq, AccountReference(barq, "1234"))
        assertTrue(TransactionMatcher.compatiblePair(out, inn))
        assertEquals(listOf(TransferMatchPair(out, inn)), TransactionMatcher.findMutuallyUniquePairs(listOf(out, inn)))
    }

    @Test
    fun theHostBankNeverStandsForAnyOtherBankOrAnotherSuffix() {
        val out = outgoing(destination = AccountReference(anb, "1234"))
        val stc = Bank("BANK_STC")
        assertFalse(TransactionMatcher.compatiblePair(out, incoming(stc, AccountReference(stc, "1234"))))
        assertFalse(TransactionMatcher.compatiblePair(out, incoming(barq, AccountReference(barq, "5678"))))
        // The relation has one direction: a Barq name does not describe an ANB account.
        val toBarq = outgoing(destination = AccountReference(barq, "1234"))
        assertFalse(TransactionMatcher.compatiblePair(toBarq, incoming(anb, AccountReference(anb, "1234"))))
        assertTrue(TransactionMatcher.namesBank(anb, barq))
        assertFalse(TransactionMatcher.namesBank(barq, anb))
    }

    @Test
    fun theWalletSendingBackIsNamedByItsIbanBankToo() {
        val out = candidate("out", barq, MessageFamily.TRANSFER_OUT, Money.of("400.00", Currency.SAR),
            AccountReference(barq, "1234"), AccountReference(snb, "4321"), "FIRST PERSON", OwnershipStatus.OWNED, OwnershipStatus.UNKNOWN)
        val inn = candidate("in", snb, MessageFamily.TRANSFER_IN, Money.of("400.00", Currency.SAR),
            AccountReference(anb, null), AccountReference(snb, "4321"), "FIRST PERSON", OwnershipStatus.UNKNOWN, OwnershipStatus.OWNED)
        assertTrue(TransactionMatcher.hasSameHolderBridge(out.event, inn.event))
        assertEquals(1, TransactionMatcher.findMutuallyUniquePairs(listOf(out, inn)).size)
    }

    private fun outgoing(destination: AccountReference) = candidate("out", snb, MessageFamily.TRANSFER_OUT,
        Money.of("300.25", Currency.SAR), AccountReference(snb, "4321"), destination, "FIRST W. AND",
        OwnershipStatus.OWNED, OwnershipStatus.UNKNOWN)

    private fun incoming(bank: Bank, destination: AccountReference) = candidate("in", bank, MessageFamily.TRANSFER_IN,
        Money.of("300.00", Currency.SAR), AccountReference(snb, "4321"), destination, null,
        OwnershipStatus.UNKNOWN, OwnershipStatus.OWNED)

    @Suppress("LongParameterList")
    private fun candidate(
        id: String, bank: Bank, family: MessageFamily, amount: Money, source: AccountReference?, destination: AccountReference?,
        name: String?, sourceOwnership: OwnershipStatus, destinationOwnership: OwnershipStatus,
    ) = TransferMatchCandidate(
        event = ParsedEvent(
            id = id, rawSmsId = "raw-$id", bank = bank, messageFamily = family,
            direction = if (family == MessageFamily.TRANSFER_OUT) MoneyDirection.OUTGOING else MoneyDirection.INCOMING,
            amount = amount, purchaseChannel = null, sourceAccountRef = source, destinationAccountRef = destination,
            cardRef = null, merchant = null, counterparty = name, occurredAt = null, bankNetworkType = BankNetworkType.INTER_BANK,
            confidence = Confidence(1.0), parseStatus = ParseStatus.SUCCESS,
        ),
        transactionReference = null,
        occurredAtLocal = T,
        receivedAt = Instant.parse("2026-09-15T09:30:00Z"),
        sourceOwnership = sourceOwnership,
        destinationOwnership = destinationOwnership,
    )

    private companion object {
        val T: LocalDateTime = LocalDateTime.parse("2026-09-15T12:30:00")
    }
}
