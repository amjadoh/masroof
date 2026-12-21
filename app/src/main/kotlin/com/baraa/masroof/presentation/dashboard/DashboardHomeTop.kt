package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.BankCash
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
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

/*
 * Home, top to bottom (decision 2026-12-21): a thin amber strip only when something waits, one spoken sentence,
 * all the cash with what is left after the coming dues, in and out against last month, what is due in the next 30 days,
 * the cards, and the last three transactions. Quiet when everything is fine.
 *
 * The numbers come from [MoneyAtAGlance]. "Left for you" and the confirmed/expected marks are computed here from it until the
 * logic agent publishes its own readers; see the TODO hooks named in the handoff file.
 */

private const val UPCOMING_DAYS = 30L
private const val WEEK_DAYS = 7L
private const val UPCOMING_SHOWN = 3
private val BANK_COLORS_COUNT = 4

/** Thin amber line, one count for "waiting for your approval" and "not understood". Hidden at zero. */
@Composable
internal fun PendingApprovalStrip(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val colors = MasroofThemeExtras.extendedColors
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag("home-pending-strip"), shape = MasroofShapes.large,
        color = colors.highlight, contentColor = colors.highlightText) {
        Row(Modifier.padding(horizontal = MasroofSpacing.cardInnerPadding, vertical = MasroofSpacing.rowVerticalPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
            Icon(MasroofIcons.warning, null, Modifier.size(MasroofSpacing.largeGap))
            Text(pluralStringResource(R.plurals.home_needs_you, count, count), Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        }
    }
}

/** Amount with the currency mark smaller and fainter, so the digits carry the row. */
@Composable
internal fun moneyAnnotated(text: String): AnnotatedString {
    val cut = text.trimEnd().lastIndexOf(' ')
    val suffix = if (cut > 0) text.substring(cut) else ""
    if (suffix.isEmpty() || suffix.any { it.isDigit() }) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text.substring(0, cut))
        withStyle(SpanStyle(fontSize = MaterialTheme.typography.bodySmall.fontSize, fontWeight = FontWeight.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(suffix) }
    }
}

@Composable
internal fun MoneyText(money: Money, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(moneyAnnotated(formatLocalizedMoney(money)), modifier, color = color, style = style.copy(fontFeatureSettings = "tnum"))

@Composable
internal fun MoneyText(money: SignedMoneyAmount, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(moneyAnnotated(formatLocalizedMoney(money)), modifier, color = color, style = style.copy(fontFeatureSettings = "tnum"))

private fun CommitmentDue.isExpected() = source == CommitmentDashboardSource.CREDIT_CARD || dueDate == null

/** Cash is only what is there: the sum of positive SAR balances. A negative balance is never subtracted from it (decision 2026-12-21). */
internal fun positiveCash(glance: MoneyAtAGlance): SignedMoneyAmount? {
    val positives = glance.banks.flatMap { it.accounts }.map { it.balance }
        .filter { it.currency == Currency.SAR && it.amount.signum() > 0 }
    if (positives.isEmpty()) return glance.cashTotal?.let { SignedMoneyAmount(BigDecimal.ZERO.setScale(Money.SCALE), Currency.SAR) }
    return SignedMoneyAmount(positives.fold(BigDecimal.ZERO.setScale(Money.SCALE)) { total, next -> total + next.amount }, Currency.SAR)
}

/** What is owed in the next 30 days, shown on its own line under the cash, never subtracted from it. */
internal fun owedThisMonth(glance: MoneyAtAGlance): Money? {
    val due = glance.upcoming.filter { (it.daysUntil ?: Long.MAX_VALUE) in 0..UPCOMING_DAYS && it.amount.currency == Currency.SAR }
    if (due.isEmpty()) return null
    return Money(due.fold(BigDecimal.ZERO) { total, next -> total + next.amount.amount }.setScale(Money.SCALE), Currency.SAR)
}

/** The one sentence at the top: what the week asks of you, or that nothing is close. */
@Composable
internal fun HomeSentence(glance: MoneyAtAGlance?, modifier: Modifier = Modifier) {
    val week = glance?.upcoming.orEmpty().filter { (it.daysUntil ?: Long.MAX_VALUE) in 0..WEEK_DAYS }
    val next = week.firstOrNull()
    val text = if (next == null) {
        stringResource(R.string.home_sentence_calm)
    } else {
        val total = week.fold(BigDecimal.ZERO) { sum, due -> sum + due.amount.amount }
        val day = next.dueDate?.let { formatLocalizedTransactionDate(it, "EEEE") }.orEmpty()
        stringResource(R.string.home_sentence_week, formatLocalizedMoney(Money(total.setScale(Money.SCALE), next.amount.currency)), next.name, day)
    }
    Text(text, modifier.fillMaxWidth().testTag("home-sentence"), style = MaterialTheme.typography.titleMedium)
}

/** All the cash in one number, what is left after the dues, a bar split by bank, and a chip per bank with the age of its balance. */
@Composable
internal fun HomeCashCard(glance: MoneyAtAGlance?, onOpenAccounts: () -> Unit, onOpenDoubtful: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MasroofThemeExtras.extendedColors
    MasroofCard(modifier.testTag("home-cash-card")) {
        Column(Modifier.fillMaxWidth().clickable(onClick = onOpenAccounts), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
            Text(stringResource(R.string.home_cash_title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val total = glance?.let(::positiveCash)
            if (total == null) {
                Text(stringResource(R.string.home_cash_unset), style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            MoneyText(total, MasroofReference.metricValue)
            owedThisMonth(glance)?.let { owed ->
                Row(horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.inlineGap), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.home_owed_this_month), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    MoneyText(owed, MaterialTheme.typography.titleSmall)
                }
            }
        }
        val banks = glance?.banks.orEmpty()
        val positive = banks.filter { (it.total?.amount ?: BigDecimal.ZERO).signum() > 0 }
        if (positive.size > 1) {
            val palette = listOf(MaterialTheme.colorScheme.primary, colors.account, colors.card, colors.liability)
            Row(Modifier.fillMaxWidth().padding(top = MasroofSpacing.sectionGap).height(MasroofSpacing.sectionHeaderGap)) {
                positive.forEachIndexed { index, bank ->
                    Box(Modifier.weight(bank.total!!.amount.toFloat().coerceAtLeast(1f)).height(MasroofSpacing.sectionHeaderGap)
                        .background(palette[index % BANK_COLORS_COUNT], RoundedCornerShape(MasroofSpacing.smallGap)))
                    if (index != positive.lastIndex) Box(Modifier.width(MasroofSpacing.smallGap))
                }
            }
        }
        if (banks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = MasroofSpacing.sectionGap),
                horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.listItemGap)) {
                banks.forEach { BankChip(it, onOpenDoubtful) }
            }
        }
    }
}

@Composable
private fun BankChip(bank: BankCash, onOpenDoubtful: () -> Unit) {
    val colors = MasroofThemeExtras.extendedColors
    Surface(shape = MasroofShapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = MasroofSpacing.navCardHorizontalPadding, vertical = MasroofSpacing.rowVerticalPadding)) {
            Text(settingsBankLabel(bank.bank), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.inlineGap), verticalAlignment = Alignment.CenterVertically) {
                bank.total?.let { MoneyText(it, MaterialTheme.typography.titleSmall, color = if (it.amount.signum() < 0) colors.outflow else Color.Unspecified) }
                    ?: Text(stringResource(R.string.home_balance_unknown), style = MaterialTheme.typography.bodySmall)
                // A small mark on a number that is not certain; one tap opens only the doubtful items.
                if (bank.accountsWithoutBalance.isNotEmpty()) {
                    val doubtful = stringResource(R.string.data_state_doubtful)
                    Text("؟", Modifier.clickable(onClick = onOpenDoubtful).padding(horizontal = MasroofSpacing.inlineGap).testTag("home-doubt-mark")
                        .semantics { contentDescription = doubtful },
                        style = MaterialTheme.typography.titleSmall, color = colors.highlightText)
                }
            }
            val age = bank.accounts.maxOfOrNull { it.asOf }?.let { java.time.temporal.ChronoUnit.DAYS.between(it, LocalDate.now()).toInt() }
            if (age != null) Text(
                if (age <= 0) stringResource(R.string.home_balance_age_today) else stringResource(R.string.home_balance_age_days, age),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** In | out this month, the net, and how it compares with last month. Plain spending is in text colour; red is for danger only. */
@Composable
internal fun HomeInOutCard(state: DashboardUiState, onOpenExpense: () -> Unit, onOpenIncome: () -> Unit, modifier: Modifier = Modifier) {
    val glance = state.glance
    val inflow = glance?.inflow
    val outflow = glance?.outflow
    MasroofCard(modifier.testTag("home-inout-card")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Column(Modifier.weight(1f).clickable(onClick = onOpenIncome)) {
                Text(stringResource(R.string.home_income_label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                inflow?.let { MoneyText(it, MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
                    ?: Text(stringResource(R.string.dashboard_value_unavailable), style = MaterialTheme.typography.bodyMedium)
            }
            Column(Modifier.weight(1f).clickable(onClick = onOpenExpense)) {
                Text(stringResource(R.string.home_outflow_label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                outflow?.let { MoneyText(it, MaterialTheme.typography.titleLarge) }
                    ?: Text(stringResource(R.string.dashboard_value_unavailable), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (inflow != null && outflow != null && inflow.currency == outflow.currency) {
            HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.cardInnerGap), color = MasroofThemeExtras.extendedColors.cardBorder)
            val net = SignedMoneyAmount(inflow.amount - outflow.amount, inflow.currency)
            Row(horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.inlineGap), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.home_net_label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(net, MaterialTheme.typography.titleSmall)
            }
            state.previousTotals?.outflow?.takeIf { it.currency == outflow.currency }?.let { before ->
                val diff = outflow.amount - before.amount
                val same = diff.signum() == 0
                Text(
                    when {
                        same -> stringResource(R.string.home_vs_last_same)
                        diff.signum() < 0 -> stringResource(R.string.home_vs_last_less, formatLocalizedMoney(Money(diff.negate(), outflow.currency)))
                        else -> stringResource(R.string.home_vs_last_more, formatLocalizedMoney(Money(diff, outflow.currency)))
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What is due in the next 30 days: the nearest three, the week and month totals, and a confirmed/expected mark on each. */
@Composable
internal fun HomeUpcoming(glance: MoneyAtAGlance?, onOpenAll: () -> Unit, modifier: Modifier = Modifier) {
    val coming = glance?.upcoming.orEmpty().filter { (it.daysUntil ?: Long.MAX_VALUE) in 0..UPCOMING_DAYS }
    val late = glance?.upcoming.orEmpty().filter { (it.daysUntil ?: 0L) < 0 }
    val shown = (late + coming).take(UPCOMING_SHOWN)
    if (shown.isEmpty()) return
    MasroofSectionHeader(title = stringResource(R.string.home_upcoming_title), icon = MasroofIcons.calendar,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    MasroofCard(modifier.testTag("home-upcoming-card")) {
        shown.forEachIndexed { index, due ->
            if (index > 0) HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.smallGap), color = MasroofThemeExtras.extendedColors.cardBorder)
            UpcomingRow(due)
        }
        val currency = shown.first().amount.currency
        fun total(days: Long) = Money(coming.filter { (it.daysUntil ?: 0) <= days && it.amount.currency == currency }
            .fold(BigDecimal.ZERO) { sum, due -> sum + due.amount.amount }.setScale(Money.SCALE), currency)
        HorizontalDivider(Modifier.padding(vertical = MasroofSpacing.cardInnerGap), color = MasroofThemeExtras.extendedColors.cardBorder)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_upcoming_week), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(total(WEEK_DAYS), MaterialTheme.typography.titleSmall)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_upcoming_month), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(total(UPCOMING_DAYS), MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun UpcomingRow(due: CommitmentDue) {
    val colors = MasroofThemeExtras.extendedColors
    val days = due.daysUntil
    val late = days != null && days < 0
    val soon = days != null && days in 0..3
    val whenText = when {
        days == null -> stringResource(R.string.home_due_no_date)
        late -> stringResource(R.string.home_due_late_days, (-days).toInt())
        days == 0L -> stringResource(R.string.home_due_today)
        days == 1L -> stringResource(R.string.home_due_tomorrow)
        else -> stringResource(R.string.home_due_in_days, days.toInt())
    }
    // Amber means "due soon", coral means late; everything farther away stays quiet.
    val tone = when { late -> colors.outflow; soon -> colors.highlightText; else -> MaterialTheme.colorScheme.onSurfaceVariant }
    val state = stringResource(if (due.isExpected()) R.string.data_state_expected else R.string.data_state_confirmed)
    Row(Modifier.fillMaxWidth().padding(vertical = MasroofSpacing.smallGap), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        Box(Modifier.size(MasroofSpacing.sectionHeaderGap).background(tone, RoundedCornerShape(MasroofSpacing.hairlineGap * 50)))
        Column(Modifier.weight(1f)) {
            Text(due.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(listOfNotNull(due.dueDate?.let { formatLocalizedTransactionDate(it) }, whenText, state).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = tone)
        }
        MoneyText(due.amount, MaterialTheme.typography.titleSmall)
    }
}

/** Credit cards side by side, in the spirit of the SAB Visa app: spent this cycle, what is left, the amount due (estimated until the statement). */
@Composable
internal fun HomeCardsStrip(cards: List<CreditCardDashboardRow>, onOpenCard: (CreditCardDashboardRow) -> Unit, onOpenAll: () -> Unit) {
    if (cards.isEmpty()) return
    MasroofSectionHeader(title = stringResource(R.string.home_cards_title), icon = MasroofIcons.cardPayment,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("home-cards-strip"),
        horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.carouselGap)) {
        cards.forEach { card -> HomeCardTile(card) { onOpenCard(card) } }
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
            MoneyText(card.statementSpendingNet, MaterialTheme.typography.titleMedium)
            snapshot?.availableBalance?.let {
                Text(stringResource(R.string.home_card_available), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyText(it, MaterialTheme.typography.titleSmall)
            }
            snapshot?.dueDate?.let { due ->
                Text(stringResource(R.string.home_card_due) + ": " + formatLocalizedTransactionDate(due) + " · " + stringResource(R.string.data_state_expected),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (snapshot == null) Text(stringResource(R.string.home_card_no_data), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val HOME_CARD_TILE_WIDTH = 230.dp
