package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import java.math.BigDecimal
import java.math.RoundingMode

/** What a month's figure is made of, in the order its page lists it. */
enum class MonthItem {
    SALARY, TRANSFERS_IN, OTHER_INCOME,

    CARD_PURCHASES, MADA_PURCHASES, PREPAID_PURCHASES, INSTALLMENTS, BILLS, TRANSFERS_OUT, CASH_AND_FEES,

    /** Named by a message that was not read completely; it stands in the figure of its side. */
    DOUBTFUL,

    /** Money shops gave back: it lowers the spending, so its amount is below zero there. */
    RETURNED,

    /** Moves of the owner's own money and debts paid off: in neither figure. */
    CARD_REPAYMENTS, PREPAID_TOP_UPS, FINANCING_PAID_OFF, OWN_ACCOUNTS,
}

/** One line under a month's figure. */
data class MonthPart(val item: MonthItem, val amount: SignedMoneyAmount)

/**
 * One month's money in and out by the owner's definition: out = purchases (debit and credit card), bills, transfers
 * to others, installments, fees and cash withdrawn, less refunds; in = salary, other income and transfers from others.
 * Moves between own accounts, credit card repayments and prepaid wallet top-ups count on neither side.
 *
 * The month holds its lines and each figure is their sum, so the home and the page behind it cannot say two numbers.
 */
data class MonthFlow(
    val income: List<MonthPart>,
    /** Everything that raised or lowered the spending, as it came. [spending] is what is shown of it. */
    val spendingChanges: List<MonthPart>,
    /** Came into an account and is no income: money returned, and moves between his accounts. */
    val notIncome: List<MonthPart> = emptyList(),
    /** Left an account and is no spending: the card's purchases were already counted, or the money is still his. */
    val notSpending: List<MonthPart> = emptyList(),
    /** The movements behind [income] and [spending]; a doubtful one is no movement yet, so it is in neither. */
    val incomeIds: Set<String> = emptySet(),
    val spendingIds: Set<String> = emptySet(),
) {
    /** Two figures with no more known about them. */
    constructor(inflow: Money, outflow: Money) : this(listOf(MonthPart(MonthItem.OTHER_INCOME, SignedMoneyAmount.of(inflow))),
        listOf(MonthPart(MonthItem.MADA_PURCHASES, SignedMoneyAmount.of(outflow))))

    /** Settled once, over all that is known: what was given back may cover what a later step adds. */
    val spending: List<MonthPart> = settled(spendingChanges)

    val inflow: Money get() = sum(income)
    val outflow: Money get() = sum(spending)

    /** In minus out; negative when the month spent more than came in. */
    val net: SignedMoneyAmount get() = SignedMoneyAmount.difference(inflow, outflow)

    /** This month with [changes] added to its spending. */
    fun plusSpending(vararg changes: Pair<MonthItem, BigDecimal>): MonthFlow = copy(spendingChanges = merge(spendingChanges, changes.toList()))

    fun plusIncome(vararg changes: Pair<MonthItem, BigDecimal>): MonthFlow = copy(income = merge(income, changes.toList()))

    fun plusNotSpending(vararg changes: Pair<MonthItem, BigDecimal>): MonthFlow = copy(notSpending = merge(notSpending, changes.toList()))

    companion object {
        val EMPTY = MonthFlow(emptyList(), emptyList())

        private fun sum(parts: List<MonthPart>): Money = Money.of(parts.fold(BigDecimal.ZERO) { total, it -> total + it.amount.amount }, Currency.SAR)

        /** One line for each item, in the order of [MonthItem], and none for a zero. */
        fun merge(parts: List<MonthPart>, changes: List<Pair<MonthItem, BigDecimal>>): List<MonthPart> =
            (parts.map { it.item to it.amount.amount } + changes).groupBy({ it.first }, { it.second }).toSortedMap()
                .mapValues { (_, amounts) -> amounts.fold(BigDecimal.ZERO, BigDecimal::add) }
                .filterValues { it.signum() != 0 }.map { (item, amount) -> MonthPart(item, signed(amount)) }

        /**
         * The lines as they are shown. Only what was given back is below zero, so a line that fell under it (a card that got back
         * more than it bought) goes there. Spending never falls below zero: what was given back beyond it is left out.
         */
        private fun settled(changes: List<MonthPart>): List<MonthPart> {
            val (back, spent) = changes.partition { it.item == MonthItem.RETURNED || it.amount.isNegative }
            fun List<MonthPart>.total() = fold(BigDecimal.ZERO) { total, it -> total + it.amount.amount }
            return merge(spent, listOf(MonthItem.RETURNED to back.total().max(spent.total().negate())))
        }

        private fun signed(amount: BigDecimal) = SignedMoneyAmount(amount.setScale(Money.SCALE, RoundingMode.HALF_EVEN), Currency.SAR)
    }
}

/** Which movements of a period stand behind its two figures: the same rules that added them up, one list for each page. */
internal object MonthMovements {
    private val NOT_SPENDING = setOf(FlowExpenseCategory.CREDIT_CARD_PAYMENT, FlowExpenseCategory.PREPAID_CARD_TOP_UP)

    fun creditCardIds(credit: CreditFacilitiesOverview): Set<String> =
        credit.facilities.flatMap { it.allCards }.map { FinancialContainerIdFactory.cardId(it.bank, it.last4) }.toSet()

    fun income(grouping: CurrentAccountFlowDetailGrouping): Set<String> =
        grouping.income.filterKeys { it != FlowIncomeCategory.ACCOUNT_REFUND }.values.flatten().map { it.id }.toSet()

    fun spending(grouping: CurrentAccountFlowDetailGrouping, credit: CreditFacilitiesOverview, transactions: List<FinancialTransaction>): Set<String> {
        val cards = creditCardIds(credit) + credit.prepaidCards.map { FinancialContainerIdFactory.cardId(it.bank, it.last4) }
        val fromAccounts = grouping.expense.filterKeys { it !in NOT_SPENDING }.values.flatten() + grouping.income[FlowIncomeCategory.ACCOUNT_REFUND].orEmpty()
        val onCards = transactions.filter { tx ->
            tx.sourceContainerId in cards && tx.type in MoneyAtAGlance.PREPAID_SPENDING_TYPES ||
                tx.destinationContainerId in cards && tx.type == FinancialTransactionType.REFUND
        }
        return (fromAccounts.filterNot(FinanceCompanyPolicy::isSettlement) + onCards).map { it.id }.toSet()
    }
}
