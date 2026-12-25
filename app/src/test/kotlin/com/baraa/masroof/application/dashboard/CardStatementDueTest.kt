package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.credit.CardDueReminders
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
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

    /** A card with no limit saved whose statement asks for [asked]; [paid] is what went into each of its cards since then, in riyals. */
    private fun noLimit(asked: Money, vararg paid: String): CreditFacilitiesOverview {
        val zero = SignedMoneyAmount.zero(Currency.SAR)
        val rows = paid.mapIndexed { index, amount -> CreditCardDashboardRow(bank, "432${index + 1}", zero, zero, null, null, paymentsSinceStatement = money(amount)) }
        val facility = CreditFacilityOverview(bank, rows.first(), rows.drop(1), StatementDueSnapshot(asked, issued, payBy), zero, zero, null, null, Currency.SAR)
        return CreditFacilitiesOverview(listOf(facility), emptyList(), Currency.SAR)
    }

    /** What is still asked for among the commitments, and what he is reminded of on its day. */
    private fun asked(card: CreditFacilitiesOverview): Pair<List<Money>, List<Money>> = card.withCompanionDues(emptyMap(), now, today).let { known ->
        dues(known, "2026-11-01", "2026-12-01").map { it.amount } to
            CardDueReminders.due(known.facilities, payBy).map { Money.of(it.amount, Currency.valueOf(it.currency)) }
    }

    private fun payment(id: String, amount: Money, at: Instant = issued.plusSeconds(86_400), last4: String = "4321") = FinancialTransaction(id = id,
        type = FinancialTransactionType.CREDIT_CARD_PAYMENT, amount = amount, occurredAt = at, sourceContainerId = null,
        destinationContainerId = FinancialContainerIdFactory.cardId(bank, last4), merchant = null, counterparty = null, categoryId = null, linkedParsedEventIds = emptyList())

    /** Regression: a statement in euros paid in euros stayed owed for good. Dollars and riyals into one statement each count at what they are. */
    @Test fun whatWasPaidInTheStatementsOwnCurrencyComesOffAsItIs() {
        fun after(asked: Money, equivalents: Map<String, Money>, vararg payments: FinancialTransaction) =
            asked(noLimit(asked, "0").sharedDuesFromTheirStatement(payments.toList(), equivalents, now)).first
        val euros = Money.of("1000", Currency.EUR)
        assertEquals("part of it", listOf(Money.of("600", Currency.EUR)), after(euros, emptyMap(), payment("a", Money.of("400", Currency.EUR))))
        assertEquals("all of it", emptyList<Money>(), after(euros, emptyMap(), payment("a", Money.of("400", Currency.EUR)), payment("b", Money.of("600", Currency.EUR))))
        // 400 dollars, though their message put them at a dearer rate, and 1,125 riyals that are 300 more.
        val dollars = Money.of("1000", Currency.USD)
        val dearer = mapOf("d" to money("1600"))
        val mixed = arrayOf(payment("d", Money.of("400", Currency.USD)), payment("r", money("1125")))
        assertEquals("mixed, part", listOf(Money.of("300", Currency.USD)), after(dollars, dearer, *mixed))
        assertEquals("mixed, all", emptyList<Money>(), after(dollars, dearer, *mixed, payment("r2", money("1125"))))
    }

    /**
     * Regression: any payment after a statement in dollars, even 50 riyals of 1,000 dollars, showed it as paid and its reminder
     * stopped. A part of it lowers what is written, and one halala less than all of it is still asked for.
     */
    @Test fun aStatementInAnotherCurrencyIsAskedForUntilThePaymentsCoverIt() {
        val dollars = Money.of("1000", Currency.USD)
        fun left(amount: String) = Money.of(amount, Currency.USD).let { listOf(it) to listOf(it) }
        val nothing = emptyList<Money>() to emptyList<Money>()
        assertEquals("nothing paid", left("1000"), asked(noLimit(dollars, "0")))
        assertEquals("50 riyals", left("986.67"), asked(noLimit(dollars, "50")))
        assertEquals("as many riyals as dollars", left("733.34"), asked(noLimit(dollars, "1000")))
        assertEquals("one halala less", left("0.01"), asked(noLimit(dollars, "3749.99")))
        assertEquals("all of it", nothing, asked(noLimit(dollars, "3750")))
        assertEquals("all of it, into two cards", nothing, asked(noLimit(dollars, "3000", "750")))
        // The euro has no fixed rate, so nothing says that riyals paid it.
        val euros = Money.of("1000", Currency.EUR)
        assertEquals("no rate", listOf(euros) to listOf(euros), asked(noLimit(euros, "9000")))
        // In riyals as before: the rest of it, then nothing.
        assertEquals(listOf(money("250")) to listOf(money("250")), asked(noLimit(money("300"), "50")))
        assertEquals(nothing, asked(noLimit(money("300"), "300")))
    }

    /** What went into the other card before the statement does not pay it: the shared due is counted from its own day. */
    @Test fun aPaymentBeforeTheStatementInAnotherCurrencyDoesNotPayIt() {
        val dollars = Money.of("1000", Currency.USD)
        fun payment(id: String, at: Instant) = FinancialTransaction(id = id, type = FinancialTransactionType.CREDIT_CARD_PAYMENT, amount = money("4000"), occurredAt = at,
            sourceContainerId = null, destinationContainerId = FinancialContainerIdFactory.cardId(bank, "4322"), merchant = null, counterparty = null,
            categoryId = null, linkedParsedEventIds = emptyList())
        fun after(vararg payments: FinancialTransaction) = asked(noLimit(dollars, "0", "4000").sharedDuesFromTheirStatement(payments.toList(), emptyMap(), now)).first
        assertEquals(listOf(dollars), after(payment("before", issued.minusSeconds(86_400))))
        assertEquals(emptyList<Money>(), after(payment("since", issued.plusSeconds(86_400))))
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
