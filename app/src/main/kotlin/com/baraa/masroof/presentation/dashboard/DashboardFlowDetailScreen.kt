package com.baraa.masroof.presentation.dashboard

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.MonthFlow
import com.baraa.masroof.application.dashboard.MonthItem
import com.baraa.masroof.application.dashboard.MonthPart
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofHeroCard
import com.baraa.masroof.presentation.common.MasroofMoneyRow
import com.baraa.masroof.presentation.common.MasroofMoneyRowStyle
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.theme.MasroofHeroRole

enum class DashboardFlowDetailMode {
    Expense,
    Income,
}

/**
 * The page behind «المصروف» or «الدخل» on the home: the same name and the same figure, the lines that add up to it, and
 * under them, apart, what passed through the accounts and is not in it.
 */
@Composable
fun DashboardFlowDetailScreen(
    mode: DashboardFlowDetailMode,
    month: MonthFlow,
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
) {
    val income = mode == DashboardFlowDetailMode.Income
    val name = stringResource(if (income) R.string.home_income_label else R.string.home_outflow_label)
    val movements = remember(month, state.allTransactions, income) {
        val ids = if (income) month.incomeIds else month.spendingIds
        state.allTransactions.filter { it.id in ids }
            .sortedWith(compareByDescending<TransactionPreviewUi> { it.localDate }.thenByDescending { it.id })
    }
    DashboardSummaryScaffold(title = name, state = state, onBack = onBack) {
        MasroofHeroCard(name, formatLocalizedMoney(if (income) month.inflow else month.outflow),
            role = if (income) MasroofHeroRole.Inflow else MasroofHeroRole.Outflow, modifier = Modifier.testTag("flow-total"))
        MonthParts(if (income) month.income else month.spending, "flow-parts")
        MonthParts(if (income) month.notIncome else month.notSpending, "flow-left-out",
            stringResource(if (income) R.string.month_not_income else R.string.month_not_spending))
        if (movements.isNotEmpty()) {
            DashboardSummaryTransactionsSection(transactions = movements, onOpenTransaction = onOpenTransaction)
        }
    }
}

@Composable
private fun MonthParts(parts: List<MonthPart>, tag: String, title: String? = null) {
    if (parts.isEmpty()) return
    MasroofCard(Modifier.testTag(tag)) {
        title?.let { DashboardSummaryBreakdownHeader(it) }
        parts.forEach { part ->
            MasroofMoneyRow(
                label = stringResource(part.item.label),
                value = AppDigits.display(formatLocalizedMoney(part.amount)),
                style = if (part.amount.isNegative) MasroofMoneyRowStyle.Inflow else MasroofMoneyRowStyle.Neutral,
            )
        }
    }
}

private val MonthItem.label: Int
    @StringRes get() = when (this) {
        MonthItem.SALARY -> R.string.dashboard_salary
        MonthItem.TRANSFERS_IN -> R.string.month_transfers_in
        MonthItem.OTHER_INCOME -> R.string.dashboard_other_income
        MonthItem.CARD_PURCHASES -> R.string.month_card_purchases
        MonthItem.MADA_PURCHASES -> R.string.month_mada_purchases
        MonthItem.PREPAID_PURCHASES -> R.string.month_prepaid_purchases
        MonthItem.INSTALLMENTS -> R.string.month_installments
        MonthItem.BILLS -> R.string.month_bills
        MonthItem.TRANSFERS_OUT -> R.string.month_transfers_out
        MonthItem.CASH_AND_FEES -> R.string.month_cash_and_fees
        MonthItem.DOUBTFUL -> R.string.month_doubtful
        MonthItem.RETURNED -> R.string.month_returned
        MonthItem.CARD_REPAYMENTS -> R.string.month_card_repayments
        MonthItem.PREPAID_TOP_UPS -> R.string.month_prepaid_top_ups
        MonthItem.FINANCING_PAID_OFF -> R.string.month_financing_paid_off
        MonthItem.OWN_ACCOUNTS -> R.string.month_own_accounts
    }
