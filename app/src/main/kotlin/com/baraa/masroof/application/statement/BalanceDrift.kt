package com.baraa.masroof.application.statement

import com.baraa.masroof.application.dashboard.AccountHiddenMoves
import com.baraa.masroof.application.dashboard.AccountOpeningBalanceStore
import com.baraa.masroof.application.settings.StatedAccountBalance
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import java.math.BigDecimal
import java.time.ZoneId

/** An account whose balance here is not the one its bank wrote; [difference] is the app's minus the bank's. */
data class DriftedAccount(val bankId: String, val number: String, val difference: BigDecimal)

/**
 * Compares each account's balance with the last one its bank wrote in a message, at that message's own moment. A
 * difference means something moved that no message told of, so a statement of that one account is worth uploading.
 * Nothing is changed here, and an account whose bank never writes a balance is never mentioned.
 */
class BalanceDrift(
    private val openings: AccountOpeningBalanceStore,
    private val stated: suspend (AccountReference) -> StatedAccountBalance?,
    private val transactions: FinancialTransactionRepository,
    private val cardAccounts: suspend () -> Map<String, String>,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    suspend fun find(): List<DriftedAccount> {
        val cards = cardAccounts()
        val paying = AccountHiddenMoves.payingAccounts(transactions.listByTypes(listOf(com.baraa.masroof.domain.model.FinancialTransactionType.ADJUSTMENT)))
        return openings.load().filter { it.currency == Currency.SAR.name }.mapNotNull { opening ->
            val account = AccountReference(Bank.fromId(opening.bankId), opening.maskedNumber)
            val said = stated(account)?.takeIf { it.amount.currency == Currency.SAR } ?: return@mapNotNull null
            val start = opening.movementStart(zone)
            if (!said.at.isAfter(start)) return@mapNotNull null
            val here = FinancialContainerIdFactory.accountId(account) ?: return@mapNotNull null
            val since = transactions.listOccurredBetween(start, said.at.plusMillis(1))
            val moved = since.fold(AccountHiddenMoves.arrivals(here, since, paying)) { sum, tx ->
                // A foreign amount has no exact riyals here: the balance around it cannot be judged.
                if (tx.amount.currency != Currency.SAR && listOf(tx.sourceContainerId, tx.destinationContainerId).any { id -> id != null && (cards[id] ?: id) == here }) return@mapNotNull null
                val out = tx.sourceContainerId?.let { cards[it] ?: it } == here
                val into = tx.destinationContainerId?.let { cards[it] ?: it } == here
                when { out == into -> sum; out -> sum - tx.amount.amount; else -> sum + tx.amount.amount }
            }
            val difference = opening.opening.amount + moved - said.amount.amount
            DriftedAccount(opening.bankId, opening.maskedNumber, difference).takeIf { difference.abs() >= NOTICED }
        }
    }

    private companion object {
        /** A few halalas of a fee are not worth a word. */
        val NOTICED = BigDecimal("1.00")
    }
}
