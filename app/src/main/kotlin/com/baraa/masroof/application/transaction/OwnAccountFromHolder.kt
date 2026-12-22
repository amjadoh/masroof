package com.baraa.masroof.application.transaction

import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import com.baraa.masroof.domain.matching.TransactionMatcher
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.BankNetworkType
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository

/**
 * Money that arrives from the owner's own account in a bank whose messages the app never sees is a move between
 * the owner's accounts, not income.
 *
 * The owner's name is never typed in: it is the name both banks wrote on transfers already paired as the owner's
 * own, across two banks. An incoming transfer whose sender carries that name (or its shorter form without the
 * grandfather's name, as some banks print it), from an account the app does not
 * know, adds that account («*last four») as the owner's. From then on every transfer from it, old or new, is a
 * self-transfer whatever name its message shows. An account the user marked as someone else's is never added.
 */
class OwnAccountFromHolder(
    private val transactions: FinancialTransactionRepository,
    private val accounts: AccountRegistryRepository,
    /** Called once when an account is added, with the message that proved it. */
    private val onAdded: suspend (AccountReference, ParsedEvent) -> Unit = { _, _ -> },
) {
    /** How many accounts this instance has added; a reconcile pass compares it to heal older transfers. */
    @Volatile var addedCount: Int = 0
        private set

    /**
     * The owner's sending account behind [event], added on first proof; null when the sender is not the owner.
     * [destinationOwnership] is the ownership of the receiving account the message names.
     */
    suspend fun ownSource(event: ParsedEvent, destinationOwnership: OwnershipStatus): AccountReference? {
        if (event.messageFamily != MessageFamily.TRANSFER_IN || event.amount == null) return null
        if (destinationOwnership != OwnershipStatus.OWNED) return null
        if (event.bankNetworkType == BankNetworkType.INTRA_BANK) return null
        val source = event.sourceAccountRef ?: return null
        // The same bank reports both of its accounts itself; the sender there is another customer.
        if (source.bank == event.bank) return null
        val suffix = source.maskedNumber?.trim()?.trim('*', 'x', 'X').orEmpty()
        if (suffix.length < MIN_SUFFIX || !suffix.all(Char::isDigit)) return null
        val registered = accounts.listAll()
        val candidates = registered.filter { it.bank != event.bank && it.maskedNumber.trim().endsWith(suffix) &&
            (source.bank == Bank.UNKNOWN || it.bank == source.bank || it.bank == OTHER_BANK) }
        val named = TransactionMatcher.isFullHolderName(event.counterparty) &&
            ownerNames().let { names -> names.any { TransactionMatcher.sameHolderName(it, event.counterparty) } ||
                names.any { TransactionMatcher.isShortFormOfHolderName(it, event.counterparty) } && !isSomeoneElsesName(event.counterparty, registered) }
        // Already decided: an account added here, or one in the bank the message names, needs no name again. The same
        // last digits in some other bank prove nothing without the owner's name: a stranger's account can share them.
        candidates.singleOrNull { it.ownership == OwnershipStatus.OWNED }?.let { known ->
            if (known.bank == OTHER_BANK || known.bank == source.bank || named) return AccountReference(known.bank, known.maskedNumber)
        }
        // Another person's account is never taken over.
        if (candidates.any { it.ownership != OwnershipStatus.UNKNOWN }) return null
        if (!named) return null
        val reference = AccountReference(if (source.bank == Bank.UNKNOWN) OTHER_BANK else source.bank, suffix)
        accounts.observe(reference, event.rawSmsId)
        accounts.setOwnership(reference, OwnershipStatus.OWNED)
        if (accounts.get(reference)?.displayName.isNullOrBlank()) accounts.updateDisplayName(reference, "*$suffix")
        addedCount++
        onAdded(reference, event)
        return reference
    }

    /**
     * A shorter name may also be a relative's whole name. It proves nothing once the same name was seen on an account
     * the user said is not his.
     */
    private suspend fun isSomeoneElsesName(name: String?, registered: List<com.baraa.masroof.domain.model.AccountRegistryEntry>): Boolean {
        val others = registered.filter { it.ownership == OwnershipStatus.EXTERNAL }
            .mapNotNullTo(hashSetOf()) { FinancialContainerIdFactory.accountId(AccountReference(it.bank, it.maskedNumber)) }
        if (others.isEmpty()) return false
        return transactions.listByTypes(listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.EXTERNAL_TRANSFER_OUT))
            .any { (it.sourceContainerId in others || it.destinationContainerId in others) && TransactionMatcher.sameHolderName(it.counterparty, name) }
    }

    /**
     * The user took the automatic decision back: [reference] is someone else's, so it is never added again, and
     * the transfers posted from it are incoming money from someone else once more.
     */
    suspend fun takeBack(reference: AccountReference): Boolean {
        val id = FinancialContainerIdFactory.accountId(reference) ?: return false
        accounts.setOwnership(reference, OwnershipStatus.EXTERNAL)
        transactions.listByTypes(listOf(FinancialTransactionType.SELF_TRANSFER))
            .filter { it.linkedParsedEventIds.size == 1 && (it.sourceContainerId == id || it.destinationContainerId == id) }
            .forEach {
                // Money that came from it is someone else's again; money sent to it went to someone else.
                transactions.update(if (it.sourceContainerId == id) it.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN, sourceContainerId = null)
                    else it.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_OUT, destinationContainerId = null))
            }
        return true
    }

    /** Full names written on transfers paired as the owner's own between two different banks. */
    suspend fun ownerNames(): Set<String> =
        transactions.listByTypes(listOf(FinancialTransactionType.SELF_TRANSFER)).asSequence()
            .filter { it.linkedParsedEventIds.size >= 2 && TransactionMatcher.isFullHolderName(it.counterparty) }
            .filter { transfer ->
                val from = transfer.sourceContainerId?.let(FinancialContainerIdParser::accountBankId)
                val to = transfer.destinationContainerId?.let(FinancialContainerIdParser::accountBankId)
                from != null && to != null && from != to
            }
            .mapNotNull { it.counterparty?.trim() }
            .toSet()

    companion object {
        /** The owner's account in a bank no message names. Shown by its «*last four» display name. */
        val OTHER_BANK: Bank = Bank("BANK_OTHER")
        private const val MIN_SUFFIX = 4
    }
}
