package com.baraa.masroof.data.statement

import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementRejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Every bank's layout with invented movements, and what must refuse a whole statement. */
class StatementTableReaderTest {
    private val owned = setOf(
        QualifiedAccount(Bank("BANK_SNB"), "5555"), QualifiedAccount(Bank("BANK_BARQ"), "7777"), QualifiedAccount(Bank("BANK_ALINMA"), "3333"),
        QualifiedAccount(Bank("BANK_SAB"), "1222"), QualifiedAccount(Bank("BANK_EMIRATES_NBD"), "4444"), QualifiedAccount(Bank("BANK_ALRAJHI"), "2222"),
        QualifiedAccount(Bank("BANK_SNB"), "8888", card = true), QualifiedAccount(Bank("BANK_SAB"), "9999", card = true),
    )

    @Test fun snbCurrentAccount() {
        val statement = accepted(InventedStatements.snbCurrent())
        assertEquals(owned.first(), statement.accounts.single())
        assertEquals(listOf("-100.00", "-200.00", "-0.50", "-0.08", "0.25", "0.04", "-48.00"), signed(statement))
        assertEquals("1300.29", statement.proof!!.opening.toPlainString())
        assertEquals("952.00", statement.proof!!.closing.toPlainString())
        // The wording above and below a movement's date is its own, and never its neighbour's.
        assertTrue(statement.entries.last().description.contains("TEST SHOP"))
        assertTrue(statement.entries[1].description.contains("حوالة فورية محلية صادرة"))
        assertTrue(!statement.entries.last().description.contains("عكس"))
    }

    @Test fun barqWalletWithTheYearUnderTheDay() {
        val statement = accepted(InventedStatements.barq())
        assertEquals("BANK_BARQ", statement.accounts.single().bank.id)
        assertEquals(listOf("-50.00", "300.00", "-300.00"), signed(statement))
        assertEquals(listOf(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 3)), statement.entries.map { it.bookedDate })
        assertTrue(statement.entries[1].description.contains("Incoming local transfer") && statement.entries[1].description.contains("5555"))
    }

    @Test fun alinmaNamesItsOwnAccountInTheHeadingNotTheOneAMovementNames() {
        val statement = accepted(InventedStatements.alinma())
        assertEquals("BANK_ALINMA", statement.accounts.single().bank.id)
        assertEquals(listOf("-50.00", "100.00", "-130.00"), signed(statement))
        assertEquals(LocalDate.of(2026, 11, 1), statement.coverage.periodStart)
        assertEquals(LocalDate.of(2026, 11, 27), statement.coverage.periodEnd)
    }

    @Test fun sabCurrentWithoutYearsAndWithOneBalanceForTwoMovements() {
        val statement = accepted(InventedStatements.sabCurrent())
        assertEquals(listOf("2000.00", "-2000.00", "500.00", "-500.00"), signed(statement))
        assertEquals(listOf(26, 26, 29, 29), statement.entries.map { it.bookedDate.dayOfMonth })
        assertEquals(setOf(2026 to 11), statement.entries.map { it.bookedDate.year to it.bookedDate.monthValue }.toSet())
        assertTrue(statement.entries[1].description.contains("Transfer to VISA"))
        assertTrue(!statement.entries[0].description.contains("VISA"))
    }

    @Test fun emiratesFromBroughtForwardToCarriedForward() {
        val statement = accepted(InventedStatements.emirates())
        assertEquals("BANK_EMIRATES_NBD", statement.accounts.single().bank.id)
        assertEquals(listOf("-24.43", "1500.00", "-1350.00"), signed(statement))
        assertEquals("24.43", statement.proof!!.opening.toPlainString())
        assertEquals("150.00", statement.proof!!.closing.toPlainString())
    }

    @Test fun alrajhiWithAZeroInTheOtherColumn() {
        val statement = accepted(InventedStatements.alrajhi())
        assertEquals("BANK_ALRAJHI", statement.accounts.single().bank.id)
        assertEquals(listOf("900.00", "-899.42", "-0.58"), signed(statement))
        assertTrue(statement.entries.last().description.contains("رسوم"))
    }

    @Test fun snbCardChecksEveryPageAgainstTheAmountBroughtForward() {
        val statement = accepted(InventedStatements.snbCard())
        assertTrue(statement.accounts.single().card)
        assertEquals("8888", statement.accounts.single().accountMasked)
        // A purchase lowers what is left of the limit, and a repayment raises it.
        assertEquals(listOf("-100.00", "-28.75", "70.00"), signed(statement))
        assertEquals("20.00", statement.proof!!.opening.toPlainString())
        assertEquals("78.75", statement.proof!!.closing.toPlainString())
        assertEquals(StatementRejection.DOES_NOT_ADD_UP, rejected(InventedStatements.snbCard(secondPage = "149.75")).reason)
    }

    @Test fun sabCardChecksItsSummaryLineAndTheInstallmentBilledApart() {
        val statement = accepted(InventedStatements.sabCard())
        assertEquals("BANK_SAB", statement.accounts.single().bank.id)
        assertEquals(listOf("-200.00", "-100.00", "150.00", "200.00", "-23.00", "-50.00"), signed(statement))
        assertEquals("23.00", statement.proof!!.closing.toPlainString())
        assertEquals(StatementRejection.DOES_NOT_ADD_UP, rejected(InventedStatements.sabCard(purchases = "301.00")).reason)
    }

    @Test fun aPeriodWithNoMovementsIsAStatementToo() {
        val statement = accepted(InventedStatements.quietPeriod())
        assertTrue(statement.entries.isEmpty())
        assertEquals("35.00", statement.proof!!.closing.toPlainString())
    }

    @Test fun oneHalalaOffRefusesTheWholeStatement() {
        assertEquals(StatementRejection.DOES_NOT_ADD_UP, rejected(InventedStatements.snbCurrent(balanceOfPurchase = "952.01")).reason)
    }

    @Test fun aSummaryThatDropsEmptyDecimalsStillProvesAndStillRefuses() {
        for (closing in listOf("120", "120.0")) assertEquals("120.00", accepted(InventedStatements.alinma(closing = closing)).proof?.closing?.toPlainString())
        for (closing in listOf("95", "95.5")) assertEquals(StatementRejection.TRUNCATED, rejected(InventedStatements.alinma(closing = closing)).reason)
    }

    @Test fun aStatementCutShortOfItsOwnClosingIsRefused() {
        assertEquals(StatementRejection.TRUNCATED, rejected(InventedStatements.alinma(closing = "95.00")).reason)
        assertEquals(StatementRejection.TRUNCATED, rejected(InventedStatements.sheet {
            InventedStatements.alrajhi().pages.first().let { pages[0] += it }
            page()
            row(20f, 419 to "حوالة فورية واردة")
            row(9f, 63 to "900.00 SAR", 154 to "900.00 SAR", 248 to "0.00 SAR", 496 to "2026/08/10")
            row(18f, 63 to "800.00 SAR", 158 to "0.00 SAR", 248 to "100.00 SAR", 496 to "2026/08/11")
        }).reason)
    }

    @Test fun whatIsNoStatementAndWhatHasNoTextSaySo() {
        assertEquals(StatementRejection.UNRECOGNIZED, rejected(InventedStatements.somethingElse()).reason)
        assertEquals(StatementRejection.IMAGE_ONLY, rejected(StatementPages(listOf(emptyList(), emptyList()))).reason)
    }

    @Test fun fourEqualDigitsAreNotEnoughWhenTheStatementPrintsAnotherBanksIban() {
        val mine = QualifiedAccount(Bank("BANK_SNB"), "2222")
        val wallet = QualifiedAccount(Bank("BANK_BARQ"), "2222")
        fun heading(code: String) = "Account 000000002222\nIBAN SA00$code" + "0".repeat(14) + "2222"
        assertEquals(mine, StatementAccountMatcher.match(heading("10"), setOf(mine)))
        assertEquals(null, StatementAccountMatcher.match(heading("80"), setOf(mine)))
        // A wallet's accounts sit on another bank's IBANs.
        assertEquals(wallet, StatementAccountMatcher.match(heading("30"), setOf(wallet)))
    }

    @Test fun aFileMadeBeforeItsPeriodEndedTellsOfNoDayAfterIt() {
        // The bank prints the whole month; the file was made on the twenty-second, two days after its last movement.
        fun read(made: String?) = StatementDocumentReader.read(sequenceOf(InventedStatements.alinma()), owned, made?.let(java.time.Instant::parse)) as StatementParseResult.Accepted
        assertEquals(LocalDate.of(2026, 11, 27), read(null).statement.coverage.periodEnd)
        val early = read("2026-11-22T09:00:00Z").statement
        assertEquals(LocalDate.of(2026, 11, 22) to java.time.Instant.parse("2026-11-22T09:00:00Z"), early.coverage.periodEnd to early.madeAt)
        // Made later, or before its own last line (a clock that was never set): the printed period stands.
        for (other in listOf("2026-12-05T09:00:00Z", "0361-10-24T03:23:07Z")) assertEquals(LocalDate.of(2026, 11, 27), read(other).statement.coverage.periodEnd)
    }

    @Test fun anotherPersonsStatementIsNamedNotApplied() {
        val result = StatementDocumentReader.read(sequenceOf(InventedStatements.alrajhi()), owned.filterTo(hashSetOf()) { it.bank.id == "BANK_SNB" })
        result as StatementParseResult.Rejected
        assertEquals(StatementRejection.UNOWNED_ACCOUNT, result.reason)
        assertEquals(QualifiedAccount(Bank("BANK_ALRAJHI"), "2222"), result.named)
    }

    @Test fun moneyInAndOutThatProvesBothWaysRoundIsAGuessWithoutTheColumnsNames() {
        val nameless = InventedStatements.sheet { InventedStatements.sabCurrent().pages.single().filterNot { it.text in setOf("إيداعات", "سحوبات") }.let { pages[0] += it } }
        assertEquals(StatementRejection.UNRECOGNIZED, rejected(nameless).reason)
    }

    /** Layouts nobody described: one unsigned column, whose side only the balances tell. */
    @Test fun anUnsignedColumnTakesItsSideFromTheBalances() {
        fun sheet(opening: String) = InventedStatements.sheet {
            row(20f, 30 to "Account 11100000005555")
            row(14f, 30 to "Opening balance", 300 to opening)
            row(14f, 30 to "Closing balance", 300 to "552.00")
            row(20f, 30 to "01/11/2026", 120 to "Shop", 350 to "100.00|", 450 to "500.00|")
            row(14f, 30 to "02/11/2026", 120 to "Salary", 350 to "60.00|", 450 to "560.00|")
            row(14f, 30 to "03/11/2026", 120 to "Fee", 350 to "8.00|", 450 to "552.00|")
        }
        assertEquals(listOf("-100.00", "60.00", "-8.00"), signed(accepted(sheet("600.00"))))
        assertTrue(StatementDocumentReader.read(sequenceOf(sheet("610.00")), owned) is StatementParseResult.Rejected)
    }

    private fun accepted(pages: StatementPages): ParsedBankStatement =
        when (val result = StatementDocumentReader.read(sequenceOf(pages), owned)) {
            is StatementParseResult.Accepted -> result.statement
            is StatementParseResult.Rejected -> throw AssertionError("refused: ${result.reason} ${result.named}")
        }

    private fun rejected(pages: StatementPages) = StatementDocumentReader.read(sequenceOf(pages), owned) as StatementParseResult.Rejected

    private fun signed(statement: ParsedBankStatement) = statement.entries.map {
        (if (it.direction == StatementDirection.DEBIT) it.amount.amount.negate() else it.amount.amount).toPlainString()
    }
}
