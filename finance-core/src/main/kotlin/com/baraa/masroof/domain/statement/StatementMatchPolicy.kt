package com.baraa.masroof.domain.statement

import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank

/** Which account a statement is about. Matching its lines with the ledger is the application's `StatementPlanner`. */
object StatementMatchPolicy {
    /**
     * One account of one bank, or one credit card when [card] is true: then [accountMasked] holds the card's last four
     * digits. The same digits at another bank, or on a card instead of an account, are something else.
     */
    data class QualifiedAccount(
        val bank: Bank,
        val accountMasked: String,
        val card: Boolean = false,
    ) {
        val containerId: String
            get() = if (card) FinancialContainerIdFactory.cardId(bank, accountMasked) else FinancialContainerIdFactory.accountId(bank, accountMasked)
    }
}
