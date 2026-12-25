package com.baraa.masroof.application.dashboard

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.testsupport.DashboardLedgerWorld
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The month's figures and the lines under them. Invented amounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MonthFlowTest {
    private fun m(value: String) = Money.of(value, Currency.SAR)
    private fun lines(parts: List<MonthPart>) = parts.associate { it.item to it.amount.amount.toPlainString() }
    private val flow = AccountFlow(Currency.SAR, salary = m("15000"), otherIncome = m("100"), externalTransfersIn = m("400"),
        accountRefunds = m("50"), internalTransfersIn = m("3000"), externalTransfersOut = m("1200"), creditCardPayments = m("2500"),
        cashWithdrawals = m("300"), billPayments = m("450"), posPurchases = m("900"), fees = m("10"),
        internalTransfersOut = m("3000"), loan = m("5800"), prepaidCardTopUps = m("700"))
    private val month = MoneyAtAGlance.monthFlow(flow, CreditFacilitiesOverview(emptyList(), emptyList(), Currency.SAR))!!
    private val from = Instant.parse("2026-10-27T00:00:00Z")
    private val until = Instant.parse("2026-11-27T00:00:00Z")
    private fun tx(id: String, type: FinancialTransactionType, amount: String, source: String?, destination: String? = null, category: String? = null) =
        FinancialTransaction(id, type, m(amount), Instant.parse("2026-11-05T09:00:00Z"), source, destination, null, null, category, emptyList())

    /** Regression (the owner, 2026-12-24): the figure on the home and the one behind it were worked out in two ways and differed. */
    @Test fun aFigureIsTheSumOfItsLinesAndWhatIsNotInItStandsApart() {
        assertEquals(mapOf(MonthItem.SALARY to "15000.00", MonthItem.TRANSFERS_IN to "400.00", MonthItem.OTHER_INCOME to "100.00"), lines(month.income))
        assertEquals(mapOf(MonthItem.MADA_PURCHASES to "900.00", MonthItem.INSTALLMENTS to "5800.00", MonthItem.BILLS to "450.00",
            MonthItem.TRANSFERS_OUT to "1200.00", MonthItem.CASH_AND_FEES to "310.00", MonthItem.RETURNED to "-50.00"), lines(month.spending))
        assertEquals(m("8610"), month.outflow)
        assertEquals(mapOf(MonthItem.CARD_REPAYMENTS to "2500.00", MonthItem.PREPAID_TOP_UPS to "700.00", MonthItem.OWN_ACCOUNTS to "3000.00"), lines(month.notSpending))
        assertEquals(mapOf(MonthItem.RETURNED to "50.00", MonthItem.OWN_ACCOUNTS to "3000.00"), lines(month.notIncome))
    }

    /** What a wallet or a prepaid card paid for has a line of its own; a financing paid off leaves the installments and says so under them. */
    @Test fun corrections_changeTheLineTheyBelongTo() {
        val visa = "card:BANK_A:8888"
        val wallet = "card:BANK_A:7777"
        val account = "account:BANK_A:1111"
        val rows = listOf(tx("bought", FinancialTransactionType.EXPENSE, "80", wallet), tx("back", FinancialTransactionType.REFUND, "5", null, wallet),
            tx("off", FinancialTransactionType.LOAN_REPAYMENT, "4000", account, category = FinanceCompanyPolicy.SETTLEMENT))
        val after = MoneyAtAGlance.outsideTheAccountFlow(month, rows, setOf(wallet), setOf(account), emptyMap(), from, until, setOf(visa))
        assertEquals("1800.00", lines(after.spending)[MonthItem.INSTALLMENTS])
        assertEquals("80.00", lines(after.spending)[MonthItem.PREPAID_PURCHASES])
        assertEquals("-55.00", lines(after.spending)[MonthItem.RETURNED])
        assertEquals("4000.00", lines(after.notSpending)[MonthItem.FINANCING_PAID_OFF])
        assertEquals(m("4685"), after.outflow)
    }

    /** Regression: a wallet filled from a credit card was spending of the month, and what the wallet then paid for was spending again (lesson 46). */
    @Test fun fillingAWalletFromACreditCardIsNoSpending() {
        val visa = "card:BANK_A:8888"
        val wallet = "card:BANK_B:7777"
        val withCard = month.plusSpending(MonthItem.CARD_PURCHASES to BigDecimal("1300"))
        val rows = listOf(tx("fill", FinancialTransactionType.SELF_TRANSFER, "300", visa, wallet), tx("bought", FinancialTransactionType.EXPENSE, "120", wallet),
            // From an account it was never in the card's spending.
            tx("other", FinancialTransactionType.SELF_TRANSFER, "700", "account:BANK_A:1111", wallet))
        val after = MoneyAtAGlance.outsideTheAccountFlow(withCard, rows, setOf(wallet), setOf("account:BANK_A:1111"), emptyMap(), from, until, setOf(visa))
        assertEquals("1000.00", lines(after.spending)[MonthItem.CARD_PURCHASES])
        assertEquals("120.00", lines(after.spending)[MonthItem.PREPAID_PURCHASES])
        assertEquals("1000.00", lines(after.notSpending)[MonthItem.PREPAID_TOP_UPS])
    }

    /** More given back than spent is a month of zero spending, and its lines still add up to that. */
    @Test fun returnsBeyondTheSpendingStopAtZero() {
        val back = MonthFlow.EMPTY.plusSpending(MonthItem.BILLS to BigDecimal("40"), MonthItem.RETURNED to BigDecimal("-90"))
        assertEquals(m("0"), back.outflow)
        assertEquals(mapOf(MonthItem.BILLS to "40.00", MonthItem.RETURNED to "-40.00"), lines(back.spending))
    }

    /** Regression: every step stopped at zero, so what was given back was forgotten before the last purchases came. */
    @Test fun whatWasGivenBackCoversWhatIsCountedAfterIt() {
        val wallet = "card:BANK_B:7777"
        val before = MonthFlow.EMPTY.plusSpending(MonthItem.MADA_PURCHASES to BigDecimal("40"), MonthItem.RETURNED to BigDecimal("-90"))
        assertEquals(m("0"), before.outflow)
        val after = MoneyAtAGlance.outsideTheAccountFlow(before, listOf(tx("bought", FinancialTransactionType.EXPENSE, "80", wallet)), setOf(wallet), emptySet(), emptyMap(), from, until)
        assertEquals(m("30"), after.outflow)
        assertEquals(mapOf(MonthItem.MADA_PURCHASES to "40.00", MonthItem.PREPAID_PURCHASES to "80.00", MonthItem.RETURNED to "-90.00"), lines(after.spending))
    }

    /** Regression: cards that got back more than they bought stopped at zero before the filling in them was taken off. */
    @Test fun cardsThatGotBackMoreThanTheyBoughtLowerTheRestOfTheSpending() {
        val visa = "card:BANK_A:8888"
        val wallet = "card:BANK_B:7777"
        // Bought 100, filled a wallet with 300, got 500 back.
        val net = SignedMoneyAmount(BigDecimal("-100"), Currency.SAR)
        val row = CreditCardDashboardRow(Bank("BANK_A"), "8888", net, net, null, null)
        val cards = CreditFacilitiesOverview(listOf(CreditFacilityOverview(Bank("BANK_A"), row, emptyList(), null, net, net, null, null, Currency.SAR)), emptyList(), Currency.SAR)
        val zero = m("0")
        val mada = AccountFlow(Currency.SAR, salary = zero, otherIncome = zero, externalTransfersIn = zero, accountRefunds = zero, internalTransfersIn = zero,
            externalTransfersOut = zero, creditCardPayments = zero, cashWithdrawals = zero, billPayments = zero, posPurchases = m("1000"), fees = zero,
            internalTransfersOut = zero, loan = zero, prepaidCardTopUps = zero)
        val after = MoneyAtAGlance.outsideTheAccountFlow(MoneyAtAGlance.monthFlow(mada, cards)!!, listOf(tx("fill", FinancialTransactionType.SELF_TRANSFER, "300", visa, wallet)),
            setOf(wallet), emptySet(), emptyMap(), from, until, setOf(visa))
        assertEquals(m("600"), after.outflow)
        assertEquals("only what was given back is below zero", mapOf(MonthItem.MADA_PURCHASES to "1000.00", MonthItem.RETURNED to "-400.00"), lines(after.spending))
    }

    /** On a whole ledger, month after month: the movements a page lists add up to the figure over them. */
    @Test fun theMovementsBehindAFigureAddUpToIt() = runBlocking<Unit> {
        DashboardLedgerWorld(ApplicationProvider.getApplicationContext<Context>()).use { world ->
            world.importFixtureCorpus()
            world.seedSyntheticHistory(DashboardLedgerWorld.SYNTHETIC_MONTHS)
            var seen = 0
            for (month in generateSequence(YearMonth.of(2025, 1)) { it.plusMonths(1) }.takeWhile { it <= YearMonth.of(2026, 9) }) {
                val overview = world.dashboardService().loadOverview(FinancialPeriodPolicy.periodContaining(month.atDay(10)))
                val flow = MoneyAtAGlance.from(overview, month.atDay(10)).month!!
                fun total(ids: Set<String>) = overview.transactions.filter { it.id in ids }.sumOf { tx ->
                    val amount = TransactionAmountResolver.effectiveAmount(tx, Currency.SAR, overview.labSarEquivalents)?.amount ?: BigDecimal.ZERO
                    if (tx.type == FinancialTransactionType.REFUND) amount.negate() else amount
                }
                assertEquals("spent in $month ${flow.spending}", flow.outflow.amount.toDouble(), total(flow.spendingIds).toDouble(), 0.001)
                assertEquals("came in $month", flow.inflow.amount.toDouble(), total(flow.incomeIds).toDouble(), 0.001)
                if (flow.spending.any { it.item == MonthItem.CARD_PURCHASES } && flow.spending.size > 2) seen++
            }
            assertTrue("$seen", seen > 5)
        }
    }
}
