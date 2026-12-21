package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CommitmentsOverview
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofSectionHeader
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.math.BigDecimal
import java.time.LocalDate
import androidx.compose.ui.unit.dp

/** The amber band at the very top of Home: message patterns that wait for the user. Hidden at zero. */
@Composable
internal fun PendingApprovalStrip(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val colors = MasroofThemeExtras.extendedColors
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag("home-pending-strip"), shape = MasroofShapes.medium,
        color = colors.highlight, contentColor = colors.highlightText,
        border = BorderStroke(MasroofSpacing.borderWidth, colors.highlightBorder)) {
        Row(Modifier.padding(MasroofSpacing.cardInnerPadding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Icon(MasroofIcons.warning, null, Modifier.size(MasroofReference.icon))
            Column(Modifier.weight(1f)) {
                Text(pluralStringResource(R.plurals.home_pending_patterns, count, count), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.home_pending_hint), style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(MasroofSpacing.largeGap))
        }
    }
}

/** "How much went out this month", with what came in beside it. One tap opens the detail of either. */
@Composable
internal fun HomeSpendCard(state: DashboardUiState, onOpenExpense: () -> Unit, onOpenIncome: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MasroofThemeExtras.extendedColors
    val trend = state.spendingTrends?.overall
    val fleet = state.accountsFleet
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val spend = trend?.let { formatLocalizedMoney(it.totalSpending) } ?: fleet?.totalOutflow?.let { formatLocalizedMoney(it) } ?: unavailable
    val income = fleet?.totalInflow?.let { formatLocalizedMoney(it) } ?: unavailable
    MasroofCard(modifier.testTag("home-spend-card")) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpenExpense), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
            Text(stringResource(if (state.isCurrentPeriod) R.string.home_spent_this_month else R.string.home_spent_in_period),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(spend, style = MasroofReference.metricValue, color = colors.outflow)
        }
        HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.sectionGap), color = colors.cardBorder)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Column(Modifier.weight(1f).clickable(onClick = onOpenIncome)) {
                Text(stringResource(R.string.home_income_label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(income, style = MaterialTheme.typography.titleMedium, color = colors.inflow)
            }
            trend?.let {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.home_daily_average), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatLocalizedMoney(it.averageDailySpending), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** Positive balances of the owned accounts, summed per bank. Accounts without a set balance are left out, never counted as zero. */
internal fun cashByBank(accounts: List<OwnedAccountUi>): List<Pair<Bank, SignedMoneyAmount>> =
    accounts.mapNotNull { account -> account.balance?.balance?.takeIf { it.amount.signum() > 0 }?.let { account.bank to it } }
        .groupBy({ it.first }, { it.second })
        .map { (bank, balances) ->
            val currency = balances.first().currency
            val sum = balances.filter { it.currency == currency }.fold(BigDecimal.ZERO) { total, next -> total.add(next.amount) }
            bank to SignedMoneyAmount(sum.setScale(Money.SCALE), currency)
        }

/** All the cash in one number, and what each bank holds under it. */
@Composable
internal fun HomeCashCard(accounts: List<OwnedAccountUi>, onOpenAccounts: () -> Unit, modifier: Modifier = Modifier) {
    val total = AccountBalancesTotal.of(accounts)
    val banks = cashByBank(accounts)
    MasroofCard(modifier.clickable(onClick = onOpenAccounts).testTag("home-cash-card")) {
        Text(stringResource(R.string.home_cash_title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val amount = total.amount
        if (amount == null) {
            Text(stringResource(R.string.home_cash_unset), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = MasroofSpacing.smallGap))
            return@MasroofCard
        }
        Text(formatLocalizedMoney(amount), style = MasroofReference.metricValue, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.home_cash_total_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (banks.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.sectionGap), color = MasroofThemeExtras.extendedColors.cardBorder)
        banks.forEach { (bank, sum) ->
            Row(Modifier.fillMaxWidth().padding(vertical = MasroofSpacing.smallGap), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(settingsBankLabel(bank), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(formatLocalizedMoney(sum), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** Unpaid commitments, instalments and loan payments, nearest date first, with how many days are left. */
@Composable
internal fun HomeDuesCard(overview: CommitmentsOverview, onOpenAll: () -> Unit, modifier: Modifier = Modifier) {
    val today = LocalDate.now()
    val rows = overview.rows.filter { it.status == CommitmentPaymentStatus.UNPAID }
        .sortedBy { it.expectedDate ?: LocalDate.MAX }.take(HOME_DUES_LIMIT)
    MasroofSectionHeader(title = stringResource(R.string.home_dues_title), icon = MasroofIcons.calendar,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    MasroofCard(modifier.testTag("home-dues-card")) {
        if (rows.isEmpty()) Text(stringResource(R.string.home_dues_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.smallGap), color = MasroofThemeExtras.extendedColors.cardBorder)
            DueRow(row, today)
        }
    }
}

@Composable
private fun DueRow(row: CommitmentDashboardRow, today: LocalDate) {
    val colors = MasroofThemeExtras.extendedColors
    val days = row.daysUntil(today)
    val whenText = when {
        days == null -> stringResource(R.string.home_due_no_date)
        days < 0 -> stringResource(R.string.home_due_late_days, -days.toInt())
        days == 0L -> stringResource(R.string.home_due_today)
        days == 1L -> stringResource(R.string.home_due_tomorrow)
        else -> stringResource(R.string.home_due_in_days, days.toInt())
    }
    val tone = when {
        days != null && days < 0 -> colors.outflow
        days != null && days <= DUE_SOON_DAYS -> colors.liability
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().padding(vertical = MasroofSpacing.smallGap), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        Column(Modifier.weight(1f)) {
            Text(row.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(listOfNotNull(row.expectedDate?.let { formatLocalizedTransactionDate(it) }, whenText).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = tone)
        }
        Text(formatLocalizedMoney(row.amount), style = MaterialTheme.typography.titleSmall)
    }
}

/** Credit cards side by side, the way the SAB Visa app shows them: spent this cycle, what is left to spend, and when to pay. */
@Composable
internal fun HomeCardsStrip(cards: List<CreditCardDashboardRow>, onOpenCard: (CreditCardDashboardRow) -> Unit, onOpenAll: () -> Unit) {
    if (cards.isEmpty()) return
    MasroofSectionHeader(title = stringResource(R.string.home_cards_title), icon = MasroofIcons.cardPayment,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("home-cards-strip"),
        horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.carouselGap)) {
        cards.forEach { card -> HomeCardTile(card, { onOpenCard(card) }) }
    }
}

@Composable
private fun HomeCardTile(card: CreditCardDashboardRow, onClick: () -> Unit) {
    val colors = MasroofThemeExtras.extendedColors
    val snapshot = card.snapshot
    Surface(onClick = onClick, modifier = Modifier.width(HOME_CARD_TILE_WIDTH), shape = MasroofShapes.large, color = colors.cardSurface,
        border = BorderStroke(MasroofSpacing.borderWidth, colors.cardBorder)) {
        Column(Modifier.padding(MasroofSpacing.cardInnerPadding), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
            Text(settingsBankLabel(card.bank) + " ••" + card.last4, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.home_card_spent_cycle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(formatLocalizedMoney(card.statementSpendingNet), style = MaterialTheme.typography.titleMedium, color = colors.card)
            val available = snapshot?.availableBalance
            if (available == null && snapshot?.dueDate == null) {
                Text(stringResource(R.string.home_card_no_data), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                available?.let {
                    Text(stringResource(R.string.home_card_available) + ": " + formatLocalizedMoney(it), style = MaterialTheme.typography.bodyMedium)
                }
                snapshot?.dueDate?.let { due ->
                    Text(stringResource(R.string.home_card_due) + ": " + formatLocalizedTransactionDate(due), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private const val HOME_DUES_LIMIT = 4
private const val DUE_SOON_DAYS = 3L
private val HOME_CARD_TILE_WIDTH = 230.dp
