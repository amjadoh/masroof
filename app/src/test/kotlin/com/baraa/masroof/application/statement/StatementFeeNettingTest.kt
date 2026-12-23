package com.baraa.masroof.application.statement

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.CanonicalStatementFormat
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** One bank fee printed as four lines is the one fee the bank kept. Values are invented. */
class StatementFeeNettingTest {
    private fun line(number: Int, direction: StatementDirection, amount: String, day: Int = 15) = BankStatementEntry(
        number, Bank("BANK_SNB"), "1111", LocalDate.of(2026, 10, day), null, "2026-10-$day", direction, Money.of(amount, Currency.SAR), "fictional", null)

    private fun statement(vararg entries: BankStatementEntry) = ParsedBankStatement(CanonicalStatementFormat.VERSION,
        StatementCoverage(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)), listOf(QualifiedAccount(Bank("BANK_SNB"), "1111")), entries.toList(), emptyList())

    @Test fun chargeAndReversalLinesBecomeTheFeeTheBankKept() {
        val netted = StatementFeeNetting.net(statement(
            line(1, StatementDirection.DEBIT, "100.00"),
            line(2, StatementDirection.DEBIT, "0.50"), line(3, StatementDirection.DEBIT, "0.08"), line(4, StatementDirection.CREDIT, "0.25"), line(5, StatementDirection.CREDIT, "0.04"),
            line(6, StatementDirection.DEBIT, "1.00"), line(7, StatementDirection.DEBIT, "0.15"), line(8, StatementDirection.CREDIT, "0.50"), line(9, StatementDirection.CREDIT, "0.08")))
        assertEquals(listOf("100.00", "0.29", "0.57"), netted.entries.map { it.amount.amount.toPlainString() })
        assertEquals(listOf(1, 2, 6), netted.entries.map { it.lineNumber })
    }

    @Test fun linesThatOnlyLookLikeAFeeStayAsPrinted() {
        val statement = statement(line(1, StatementDirection.DEBIT, "0.50"), line(2, StatementDirection.DEBIT, "0.08"),
            line(3, StatementDirection.CREDIT, "0.25"), line(4, StatementDirection.CREDIT, "0.04", day = 16))
        assertEquals(statement, StatementFeeNetting.net(statement))
    }
}
