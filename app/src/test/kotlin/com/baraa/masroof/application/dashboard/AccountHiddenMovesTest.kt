package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/** The balance of the account a financing's bank keeps for its installments. Invented figures. */
class AccountHiddenMovesTest {
    private val account = "account:BANK_RIYAD:1111"
    private val loan = "loan:BANK_RIYAD:PERSONAL"

    private fun tx(id: String, type: FinancialTransactionType, amount: String, day: Int, from: String?, to: String?) =
        FinancialTransaction(id, type, Money.of(amount, Currency.SAR), Instant.parse("2026-04-%02dT09:00:00Z".format(day)), from, to, null, null, null, listOf("e-$id"))

    private fun installment(id: String, amount: String, day: Int) =
        FinanceCompanyPolicy.markInside(tx(id, FinancialTransactionType.LOAN_REPAYMENT, amount, day, account, loan))

    private fun moved(vararg rows: FinancialTransaction) = AccountHiddenMoves.of(account, rows.toList(), AccountHiddenMoves.payingAccounts(rows.toList())).toPlainString()

    @Test fun anInstallmentTakesTheAccountDownAndWhatPaysItFromElsewhereTakesItUp() {
        assertEquals("-731.00", moved(installment("a", "731.00", 11)))
        // Paid from another bank a day before it is taken: the account ends where it was.
        assertEquals("-731.00", moved(installment("a", "731.00", 11), tx("paid", FinancialTransactionType.LOAN_REPAYMENT, "82.00", 16, "account:BANK_SNB:2222", loan), installment("b", "82.00", 17)))
    }

    @Test fun anArrivalTheAccountsOwnStatementAlreadyShowsIsNotCountedAgain() {
        val funded = tx("line", FinancialTransactionType.ADJUSTMENT, "82.00", 16, null, account)
        assertEquals("0.00", moved(tx("paid", FinancialTransactionType.LOAN_REPAYMENT, "82.00", 16, "account:BANK_SNB:2222", loan), funded, installment("b", "82.00", 17)))
    }

    @Test fun aPaymentThatWentStraightToTheFinancingDoesNotFillTheAccount() {
        // Paid off early from another bank: no debit from the account ever answers for it.
        assertEquals("-731.00", moved(installment("a", "731.00", 1), tx("early", FinancialTransactionType.LOAN_REPAYMENT, "5000.00", 12, "account:BANK_SNB:2222", loan)))
        // Of two payments and one debit, only what was taken came through the account.
        assertEquals("0.00", moved(tx("p1", FinancialTransactionType.LOAN_REPAYMENT, "82.00", 12, "account:BANK_SNB:2222", loan), tx("p2", FinancialTransactionType.LOAN_REPAYMENT, "82.00", 13, "account:BANK_SNB:2222", loan), installment("b", "82.00", 17)))
    }

    @Test fun anAccountNoFinancingTakesFromIsNotTouchedByIt() {
        val paid = tx("paid", FinancialTransactionType.LOAN_REPAYMENT, "82.00", 16, "account:BANK_SNB:2222", loan)
        assertEquals("0", AccountHiddenMoves.of(account, listOf(paid), emptyMap()).toPlainString())
    }
}
