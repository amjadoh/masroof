package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.credit.CardDueReminders
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.period.FinancialPeriod
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Regression: a card's whole debt stood on the date of its last statement. The statement asked for one installment, and
 * everything bought after it was shown as due the same day. Invented bank, card and amounts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CardStatementDueTest {
    private val zone = ZoneId.of("Asia/Riyadh")
    private val today = LocalDate.parse("2026-11-20")
    private val now = Instant.parse("2026-11-20T09:00:00Z")
    private val issued = Instant.parse("2026-11-01T09:00:00Z")
    private val payBy = LocalDate.parse("2026-11-24")
    private val close = LocalDate.parse("2026-11-30")
    private val bank = Bank("BANK_SAB")

    private fun money(value: String) = Money.of(value, Currency.SAR)
    private fun signed(value: String) = SignedMoneyAmount(BigDecimal(value), Currency.SAR)

    private fun facilities(owed: String, paidSince: String = "0", statement: StatementDueSnapshot? = StatementDueSnapshot(money("300"), issued, payBy)): CreditFacilitiesOverview {
        val zero = SignedMoneyAmount.zero(Currency.SAR)
        val row = CreditCardDashboardRow(bank, "4321", zero, zero, null, null, paymentsSinceStatement = money(paidSince))
        val facility = CreditFacilityOverview(bank, row, emptyList(), statement, zero, zero, null, null, Currency.SAR)
        return CreditFacilitiesOverview(listOf(facility), emptyList(), Currency.SAR)
            .withCompanionDues(mapOf(CardDueSource.key(row) to CompanionDue(signed(owed), payBy, close)), now, today)
    }

    private fun dues(facilities: CreditFacilitiesOverview, start: String, end: String) = CommitmentDues.unique(CommitmentsOverviewBuilder.build(
        salaryPeriod = FinancialPeriod(LocalDate.parse(start), LocalDate.parse(end)), commitments = emptyList(), creditFacilities = facilities,
        loansOverview = LoansOverview(emptyList(), null, Currency.SAR), transactions = emptyList(), primaryCurrency = Currency.SAR,
        sarEquivalents = emptyMap(), zoneId = zone, names = LocalizedDueNames { androidx.test.core.app.ApplicationProvider.getApplicationContext() }).rows, today)

    @Test fun theStatementKeepsItsAmountOnItsDateAndLaterPurchasesWaitForTheNextOne() {
        val both = dues(facilities("1750"), "2026-11-01", "2026-12-01")
        assertEquals(listOf(payBy to money("300"), close to money("1450")), both.map { it.dueDate to it.amount })
        assertEquals(listOf(DueCertainty.CONFIRMED, DueCertainty.EXPECTED), both.map { it.certainty })
        // The period that ends before the statement closes owes only what the statement asks for.
        assertEquals(listOf(money("300")), dues(facilities("1750"), "2026-10-26", "2026-11-26").map { it.amount })
        val card = MoneyAtAGlance.cards(facilities("1750")).single()
        assertEquals(money("300"), card.dueAmount)
        assertEquals(signed("1750"), card.owedNow)
    }

    @Test fun whatWasPaidSinceTheStatementLeavesItAloneAndAStatementPaidGivesWayToTheNext() {
        assertEquals(money("100"), facilities("1550", paidSince = "200").facilities.single().statementLeft)
        assertEquals(money("1450"), facilities("1550", paidSince = "200").facilities.single().beforeClose?.amount)
        val card = MoneyAtAGlance.cards(facilities("1450", paidSince = "300")).single()
        assertEquals(money("1450") to close, card.dueAmount to card.dueDate)
        assertEquals(false, card.dueConfirmed)
    }

    /** Regression: 200 of the statement's 300 was paid, and the rows added up to 1750 of a debt of 1550. */
    @Test fun aStatementPartlyPaidShowsOnlyItsRestSoTheRowsAddUpToWhatIsOwed() {
        val card = facilities("1550", paidSince = "200")
        val rows = dues(card, "2026-11-01", "2026-12-01")
        assertEquals(listOf(money("100"), money("1450")), rows.map { it.amount })
        assertEquals(money("100") to payBy, MoneyAtAGlance.cards(card).single().let { it.dueAmount to it.dueDate })
        // The statement paid whole keeps its own amount as paid, and only the rest is to pay.
        assertEquals(listOf(money("1450")), dues(facilities("1450", paidSince = "300"), "2026-11-01", "2026-12-01").map { it.amount })
    }

    /** Regression: the card's own pages showed the whole debt beside the statement's date. */
    @Test fun theAmountBesideADateIsTheOneThatDateIsAbout() {
        fun shown(card: CreditFacilitiesOverview) = card.facilities.single().let { it.nextDueShown?.amount?.setScale(2)?.toPlainString() to it.nextDue?.dueDate }
        assertEquals("300.00" to payBy, shown(facilities("1750")))
        assertEquals("100.00" to payBy, shown(facilities("1550", paidSince = "200")))
        assertEquals("1450.00" to close, shown(facilities("1450", paidSince = "300")))
        assertEquals("1750.00" to payBy, shown(facilities("1750", statement = null)))
        assertEquals("a credit stays a credit", "-20.00" to payBy, shown(facilities("-20")))
        val one = facilities("1550", paidSince = "200").facilities.single()
        assertEquals(money("100"), one.primary.statementDueFor(one)?.amount)
    }

    @Test fun withoutAStandingStatementOrWithNothingBoughtTheWholeAmountIsOneDue() {
        // A statement that passed its date only yesterday still stands on its own (CardDueMatchTest); one long gone does not.
        val longGone = StatementDueSnapshot(money("300"), issued.minusSeconds(60L * 86_400), today.minusDays(40))
        for (one in listOf(facilities("1750", statement = null), facilities("1750", statement = longGone))) {
            assertEquals(money("1750") to payBy, one.facilities.single().facilityDue?.let { it.amount to it.dueDate })
            assertEquals(null, one.facilities.single().beforeClose)
        }
        assertEquals(money("0"), facilities("-20").facilities.single().facilityDue?.amount)
        assertEquals(null, facilities("300").facilities.single().beforeClose)
    }

    @Test fun eachPartIsRemindedOnItsOwnDay() {
        val card = facilities("1750").facilities
        assertEquals(listOf(BigDecimal("300.00") to true), CardDueReminders.due(card, payBy).map { it.amount.setScale(2) to it.statement })
        assertEquals(listOf(BigDecimal("1450.00") to false), CardDueReminders.due(card, close).map { it.amount.setScale(2) to it.statement })
        assertEquals(0, CardDueReminders.due(card, today).size)
    }

    @Test
    @Config(sdk = [28], qualifiers = "ar")
    fun namesCarryTheBankAndNeverAnEnglishTypeOrBareDigits() {
        val arabic = LocalizedDueNames { androidx.test.core.app.ApplicationProvider.getApplicationContext() }
        assertEquals("بطاقة ساب •• 4321", arabic.card(bank, "4321"))
        assertEquals("بطاقة ساب •• 4321 · بعد الكشف", arabic.afterStatement(arabic.card(bank, "4321")))
        assertEquals("تمويل الأهلي", arabic.loan(Bank("BANK_SNB"), LoanType.PERSONAL))
        assertEquals("حساب برق •• 7788", arabic.account(Bank("BANK_BARQ"), "7788"))
        for (type in LoanType.entries) assertEquals(false, arabic.loan(Bank("BANK_NEW"), type).any { it in 'A'..'Z' || it == '_' })
    }
}
