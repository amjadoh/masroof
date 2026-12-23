package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.BalanceDoubt
import com.baraa.masroof.application.dashboard.BankCash
import com.baraa.masroof.application.dashboard.CardGlance
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.DueCertainty
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.application.maintenance.LedgerWork
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofSectionHeader
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.common.formatCardLast4
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.components.masroofWideWindow
import com.baraa.masroof.ui.glance.GlanceBank
import com.baraa.masroof.ui.glance.GlanceBankStrip
import com.baraa.masroof.ui.glance.GlanceCardFace
import com.baraa.masroof.ui.glance.GlanceCardStat
import com.baraa.masroof.ui.glance.GlanceDoubtLine
import com.baraa.masroof.ui.glance.GlanceDue
import com.baraa.masroof.ui.glance.GlanceDueRuler
import com.baraa.masroof.ui.glance.GlanceDueTimeline
import com.baraa.masroof.ui.glance.GlanceEqualHeightRow
import com.baraa.masroof.ui.glance.GlanceFlowCard
import com.baraa.masroof.ui.glance.GlanceFlowSide
import com.baraa.masroof.ui.glance.GlanceStatPair
import com.baraa.masroof.ui.glance.GlanceStrip
import com.baraa.masroof.ui.glance.GlanceStripStarts
import com.baraa.masroof.ui.glance.GlanceSwipePages
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.glance.GlanceVault
import com.baraa.masroof.ui.glance.glanceMoney
import com.baraa.masroof.ui.theme.MasroofFontWeights
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.math.BigDecimal
import java.time.LocalDate

/*
 * Home, top to bottom (decision 2026-12-21): a thin amber strip only when something waits, one spoken sentence,
 * all the cash in its emerald vault with the banks under it, in against out with last month marked, what is due in
 * the next 30 days on a timeline, the cards as cards, and the last three transactions. Quiet when everything is fine.
 *
 * The numbers come from [MoneyAtAGlance]; this file only turns them into words and shapes. The shapes themselves
 * live in the UI kit (`ui/glance`).
 */

private const val UPCOMING_DAYS = 30L
private const val WEEK_DAYS = 7L
private const val SOON_DAYS = 3L
private const val UPCOMING_SHOWN = 3

/** Thin amber line, one count for "waiting for your approval" and "not understood". Hidden at zero. */
@Composable
internal fun PendingApprovalStrip(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val colors = MasroofThemeExtras.extendedColors
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = MasroofGlance.touchTarget).testTag("home-pending-strip"),
        shape = MasroofShapes.large, color = colors.highlight, contentColor = colors.highlightText) {
        Row(Modifier.padding(horizontal = MasroofSpacing.cardInnerPadding, vertical = MasroofSpacing.rowVerticalPadding),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
            Icon(MasroofIcons.warning, null, Modifier.size(MasroofSpacing.largeGap))
            Text(pluralStringResource(R.plurals.home_needs_you, count, count), Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, fontWeight = MasroofFontWeights.bold)
            Icon(if (rtl) MasroofOutlineIcons.ChevronLeft else MasroofOutlineIcons.ChevronRight, null, Modifier.size(MasroofGlance.searchIcon))
        }
    }
}

/** One quiet line while movements an older version recorded are being corrected, and when that did not finish. */
@Composable
internal fun LedgerWorkLine(work: LedgerWork, modifier: Modifier = Modifier) {
    val text = when (work) {
        LedgerWork.NONE -> return
        LedgerWork.UPDATING -> R.string.ledger_updating
        LedgerWork.RETRY -> R.string.ledger_retry
        LedgerWork.GAVE_UP -> R.string.ledger_gave_up
    }
    Text(stringResource(text), modifier.fillMaxWidth().testTag("home-ledger-work"),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Amount with the currency mark smaller and fainter, so the digits carry the row. */
@Composable
internal fun moneyAnnotated(text: String): AnnotatedString =
    glanceMoney(text, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun MoneyText(money: Money, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(moneyAnnotated(formatLocalizedMoney(money)), modifier, color = color, style = style.copy(fontFeatureSettings = "tnum"))

@Composable
internal fun MoneyText(money: SignedMoneyAmount, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(moneyAnnotated(formatLocalizedMoney(money)), modifier, color = color, style = style.copy(fontFeatureSettings = "tnum"))

/** One letter that tells a bank apart: the first of its name after "bank" and the article are dropped. */
internal fun bankInitial(label: String): String {
    val name = listOf("مصرف ", "البنك ", "بنك ", "Bank ", "BANK_", "Al ", "ال").fold(label.trim()) { text, prefix ->
        if (text.startsWith(prefix) && text.length > prefix.length) text.removePrefix(prefix).trim() else text
    }
    return name.firstOrNull()?.uppercase() ?: "?"
}

/**
 * Money whose reading the app is not sure of, as one quiet line. [amount] comes from the logic layer; while it is
 * null or zero nothing is drawn. One tap opens those items.
 */
@Composable
internal fun HomeDoubtLine(amount: Money?, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    if (amount == null || amount.amount.signum() <= 0) return
    GlanceDoubtLine(AppDigits.display(stringResource(R.string.home_doubt_line, formatLocalizedMoney(amount))),
        stringResource(R.string.home_doubt_open), onOpen, modifier)
}

/**
 * All the cash in one number with what is owed beside it (never subtracted); swipe it sideways for the month's in and
 * out. Under both: a split bar and a tile per bank.
 */
@Composable
internal fun HomeCashCard(state: DashboardUiState, onOpenAccounts: () -> Unit, onOpenBank: (String) -> Unit, onOpenDoubtful: () -> Unit,
    onOpenExpense: () -> Unit, onOpenIncome: () -> Unit, modifier: Modifier = Modifier) {
    val glance = state.glance
    val total = glance?.cashTotal
    val owed = glance?.owedThisMonth?.takeIf { total != null && it.amount.signum() > 0 }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        GlanceSwipePages(
            firstDescription = stringResource(R.string.home_cash_title),
            secondDescription = stringResource(R.string.home_month_flow_title),
            first = {
                GlanceVault(
                    label = stringResource(R.string.home_cash_title),
                    amount = total?.let { AppDigits.display(formatLocalizedMoney(it)) },
                    emptyText = stringResource(R.string.home_cash_unset),
                    owedLabel = owed?.let {
                        // The day it covers, not "this month": the period ends on the salary day, so a week can hold more than it.
                        glance.owedUntil?.let { day -> AppDigits.display(stringResource(R.string.home_owed_until, formatLocalizedTransactionDate(day, "d MMMM").replace(' ', '\u00A0'))) }
                            ?: stringResource(R.string.home_owed_this_month)
                    },
                    owedAmount = owed?.let { AppDigits.display(formatLocalizedMoney(it)) },
                    detail = cashDetail(glance?.banks.orEmpty()),
                    onClick = onOpenAccounts,
                )
            },
            second = { HomeInOutCard(state, onOpenExpense, onOpenIncome) },
        )
        val banks = glance?.banks.orEmpty()
        val whole = total?.amount?.takeIf { it.signum() > 0 }?.toFloat()
        var askedAbout by rememberSaveable { mutableStateOf<String?>(null) }
        GlanceBankStrip(
            banks = banks.map { bankTile(it, whole) },
            unknownAmount = stringResource(R.string.home_balance_unknown),
            doubtfulDescription = stringResource(R.string.data_state_doubtful),
            onOpen = { onOpenBank(it.bankId) },
            onWhyDoubtful = { askedAbout = it.bankId },
            allInView = masroofWideWindow(),
        )
        banks.firstOrNull { it.bank.id == askedAbout && it.doubts.isNotEmpty() }?.let { bank ->
            BalanceDoubtDialog(bank, onDismiss = { askedAbout = null }, onOpenAccounts = { askedAbout = null; onOpenAccounts() },
                onOpenMovements = { askedAbout = null; onOpenDoubtful() })
        }
    }
}

/** Why a bank's figure cannot be relied on, and the page where that is put right. */
@Composable
private fun BalanceDoubtDialog(bank: BankCash, onDismiss: () -> Unit, onOpenAccounts: () -> Unit, onOpenMovements: () -> Unit) {
    val unread = BalanceDoubt.UNREAD_MOVEMENT in bank.doubts
    androidx.compose.material3.AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.testTag("home-doubt-why"),
        title = { Text(AppDigits.display(settingsBankLabel(bank.bank))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
                bank.doubts.forEach { doubt ->
                    Text(AppDigits.display(when (doubt) {
                        BalanceDoubt.NO_BALANCE -> stringResource(R.string.balance_doubt_no_balance,
                            bank.accountsWithoutBalance.joinToString("، ") { "•• " + DashboardRegistryLabels.accountLast4(it) })
                        BalanceDoubt.BELOW_ZERO -> stringResource(R.string.balance_doubt_below_zero)
                        BalanceDoubt.UNREAD_MOVEMENT -> stringResource(R.string.balance_doubt_unread)
                    }), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            com.baraa.masroof.presentation.common.MasroofTextButton(if (unread) onOpenMovements else onOpenAccounts) {
                Text(stringResource(if (unread) R.string.balance_doubt_open_movements else R.string.balance_doubt_open_accounts))
            }
        },
        dismissButton = { com.baraa.masroof.presentation.common.MasroofTextButton(onDismiss) { Text(stringResource(R.string.lab_analysis_close)) } })
}

/** "3 حسابات · آخر تحديث اليوم": how many balances the figure adds up, and the day of the newest one. */
@Composable
private fun cashDetail(banks: List<BankCash>): String? {
    val accounts = banks.flatMap { it.accounts }
    val newest = accounts.maxOfOrNull { it.updated } ?: return null
    val days = java.time.temporal.ChronoUnit.DAYS.between(newest, LocalDate.now()).toInt()
    val age = if (days <= 0) stringResource(R.string.home_due_today) else pluralStringResource(R.plurals.home_balance_age, days, days)
    return AppDigits.display(stringResource(R.string.home_cash_detail,
        pluralStringResource(R.plurals.dashboard_balances_count, accounts.size, accounts.size), age))
}

@Composable
private fun bankTile(bank: BankCash, whole: Float?): GlanceBank {
    val label = AppDigits.display(settingsBankLabel(bank.bank))
    val amount = bank.total?.amount ?: BigDecimal.ZERO
    // The last movement. When nothing moved since the reference balance, that is what is said, never "updated then".
    val moved = bank.lastMovement
    val age = (moved ?: bank.referenceAsOf)?.let { java.time.temporal.ChronoUnit.DAYS.between(it, LocalDate.now()).toInt() }
    return GlanceBank(
        bankId = bank.bank.id,
        initial = bankInitial(label),
        name = label,
        amount = bank.total?.let { AppDigits.display(formatLocalizedMoney(it)) },
        note = age?.let {
            AppDigits.display(when {
                moved == null -> if (it <= 0) stringResource(R.string.home_bank_balance_today) else pluralStringResource(R.plurals.home_bank_still, it, it)
                else -> stringResource(R.string.home_bank_moved, if (it <= 0) stringResource(R.string.home_due_today) else pluralStringResource(R.plurals.home_balance_age, it, it))
            })
        },
        share = if (whole != null && amount.signum() > 0) amount.toFloat() / whole else 0f,
        doubtful = bank.doubts.isNotEmpty(),
    )
}

/** In against out this month on one scale, last month marked on each bar, then the net and one comparing sentence. */
@Composable
internal fun HomeInOutCard(state: DashboardUiState, onOpenExpense: () -> Unit, onOpenIncome: () -> Unit, modifier: Modifier = Modifier) {
    val month = state.glance?.month
    if (month == null) {
        MasroofCard(modifier.testTag("home-inout-card")) {
            Text(stringResource(R.string.home_income_label) + " · " + stringResource(R.string.home_outflow_label),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.dashboard_value_unavailable), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    val before = state.previousTotals?.takeIf { it.forPeriod == state.period }
    val beforeIn = before?.inflow?.takeIf { it.currency == month.inflow.currency }
    val beforeOut = before?.outflow?.takeIf { it.currency == month.outflow.currency }
    val scale = listOfNotNull(month.inflow.amount, month.outflow.amount, beforeIn?.amount, beforeOut?.amount)
        .maxOf { it.toFloat() }.takeIf { it > 0f }
    fun share(amount: BigDecimal?): Float? = amount?.let { if (scale == null) 0f else it.toFloat() / scale }
    val comparison = beforeOut?.let { previous ->
        val diff = month.outflow.amount - previous.amount
        when {
            diff.signum() == 0 -> stringResource(R.string.home_vs_last_same) to null
            diff.signum() < 0 -> stringResource(R.string.home_vs_last_less, formatLocalizedMoney(Money(diff.negate(), month.outflow.currency))) to true
            else -> stringResource(R.string.home_vs_last_more, formatLocalizedMoney(Money(diff, month.outflow.currency))) to false
        }
    }
    GlanceFlowCard(
        income = GlanceFlowSide(stringResource(R.string.home_income_label), AppDigits.display(formatLocalizedMoney(month.inflow)),
            share(month.inflow.amount) ?: 0f, share(beforeIn?.amount), stringResource(R.string.dashboard_income_details_title), onOpenIncome),
        outflow = GlanceFlowSide(stringResource(R.string.home_outflow_label), AppDigits.display(formatLocalizedMoney(month.outflow)),
            share(month.outflow.amount) ?: 0f, share(beforeOut?.amount), stringResource(R.string.dashboard_expense_details_title), onOpenExpense),
        netLabel = stringResource(R.string.home_net_label),
        netAmount = AppDigits.display(formatLocalizedMoney(month.net)),
        modifier = modifier,
        previousLegend = stringResource(R.string.home_flow_last_month),
        comparison = comparison?.first?.let(AppDigits::display),
        comparisonDown = comparison?.second,
        compact = true,
        title = stringResource(R.string.home_month_flow_title),
    )
}

/** What is due in the next 30 days: the week and month totals, a ruler of the days, and the nearest three on a timeline. */
@Composable
internal fun HomeUpcoming(glance: MoneyAtAGlance?, onOpenAll: () -> Unit, modifier: Modifier = Modifier) {
    val coming = glance?.dueWithin(UPCOMING_DAYS).orEmpty()
    if (coming.isEmpty()) return
    val shown = coming.take(UPCOMING_SHOWN)
    MasroofSectionHeader(title = stringResource(R.string.home_upcoming_title), icon = MasroofIcons.calendar,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    MasroofCard(modifier.testTag("home-upcoming-card")) {
        val today = LocalDate.now()
        GlanceStatPair(stringResource(R.string.home_upcoming_week), AppDigits.display(formatLocalizedMoney(glance!!.owedWithin(WEEK_DAYS, today))),
            stringResource(R.string.home_upcoming_month), AppDigits.display(formatLocalizedMoney(glance.owedWithin(UPCOMING_DAYS, today))))
        Spacer(Modifier.height(MasroofGlance.tightGap))
        GlanceDueRuler(coming.map { dueShape(it) }, stringResource(R.string.home_due_today), stringResource(R.string.home_upcoming_day30))
        HorizontalDivider(Modifier.padding(vertical = MasroofGlance.innerGap), color = MasroofThemeExtras.extendedColors.cardBorder)
        GlanceDueTimeline(shown.map { dueShape(it) }, onOpen = { onOpenAll() })
        if (coming.size > shown.size) {
            Text(pluralStringResource(R.plurals.home_upcoming_more, coming.size - shown.size, coming.size - shown.size),
                Modifier.fillMaxWidth().heightIn(min = MasroofGlance.touchTarget).clickable(onClick = onOpenAll)
                    .padding(top = MasroofGlance.innerGap),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** A commitment as the timeline draws it: coral when late, saffron within three days, dashed until a bank confirms it. */
@Composable
internal fun dueShape(due: CommitmentDue): GlanceDue {
    val days = due.daysUntil
    val late = due.state == DueState.OVERDUE
    val soon = !late && days != null && days in 0..SOON_DAYS
    val whenText = when {
        late && days != null && days < 0 -> dueCountdown(days)
        late -> stringResource(R.string.home_due_late)
        days == null -> stringResource(R.string.home_due_no_date)
        // Within the days of grace: the bank's message may still be on its way.
        days < 0 -> stringResource(R.string.home_due_waiting)
        else -> dueCountdown(days)
    }
    return GlanceDue(
        key = due.key,
        day = due.dueDate?.dayOfMonth?.toString() ?: "—",
        month = due.dueDate?.let { AppDigits.display(formatLocalizedTransactionDate(it, "MMM")) }.orEmpty(),
        title = AppDigits.display(if (due.installmentNumber != null && due.installmentCount != null)
            stringResource(R.string.commitment_schedule_label, due.name, due.installmentNumber, due.installmentCount) else due.name)
            // A card's dots and digits stay on one line.
            .replace("•• ", "••\u00A0"),
        meta = AppDigits.display(whenText),
        state = stringResource(when (due.certainty) {
            DueCertainty.CONFIRMED -> R.string.data_state_confirmed
            DueCertainty.EXPECTED -> R.string.data_state_expected
            DueCertainty.DOUBTFUL -> R.string.data_state_doubtful
        }),
        confirmed = due.certainty == DueCertainty.CONFIRMED,
        amount = AppDigits.display(formatLocalizedMoney(due.amount)),
        tone = when { late -> GlanceTone.Late; soon -> GlanceTone.Soon; else -> GlanceTone.Calm },
        note = due.causedBy?.let { AppDigits.display(stringResource(R.string.home_due_caused_by, it)) }
            ?: due.scheduleRemaining?.let { AppDigits.display(stringResource(R.string.home_due_schedule_remaining, formatLocalizedMoney(it))) },
        position = when { late -> 0f; days == null -> null; else -> (days.toFloat() / UPCOMING_DAYS).coerceAtLeast(0f) },
        stateNeedsLook = due.certainty == DueCertainty.DOUBTFUL,
    )
}

/** Credit cards side by side, each drawn as a card in its bank's colour: spent this cycle, what is left, what is due and when. */
@Composable
internal fun HomeCardsStrip(cards: List<CreditCardDashboardRow>, glance: List<CardGlance>, onOpenCard: (CreditCardDashboardRow) -> Unit, onOpenAll: () -> Unit) {
    if (cards.isEmpty()) return
    MasroofSectionHeader(title = stringResource(R.string.home_cards_title), icon = MasroofIcons.cardPayment,
        onViewAll = onOpenAll, viewAllLabel = stringResource(R.string.dashboard_view_all))
    val starts = remember { GlanceStripStarts() }
    val wide = masroofWideWindow()
    GlanceStrip(starts, if (wide) MasroofSpacing.none else MasroofSpacing.screenHorizontal, Modifier.testTag("home-cards-strip"), fade = wide) {
        GlanceEqualHeightRow(MasroofSpacing.carouselGap, starts = starts) {
            cards.forEach { card ->
                HomeCardFace(card, glance.firstOrNull { it.bank == card.bank && it.last4 == card.last4 },
                    Modifier.width(MasroofGlance.cardFaceWidth)) { onOpenCard(card) }
            }
        }
    }
}

/** One card face. [glance] carries the amount due for the card that owns the statement; other cards show spending and what is left. */
@Composable
internal fun HomeCardFace(card: CreditCardDashboardRow, glance: CardGlance?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val snapshot = card.snapshot
    val bankName = AppDigits.display(settingsBankLabel(card.bank))
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val dueDate = glance?.dueDate ?: snapshot?.dueDate
    val dueAmount = glance?.dueAmount ?: snapshot?.dueAmount
    val dueHint = listOfNotNull(dueDate?.let { formatLocalizedTransactionDate(it) },
        stringResource(R.string.home_card_estimate).takeIf { glance != null && glance.dueAmount != null && !glance.dueConfirmed })
        .joinToString(" · ").takeIf { it.isNotEmpty() }
    GlanceCardFace(
        bankId = card.bank.id,
        initial = bankInitial(bankName),
        bankName = bankName,
        cardNumber = "•• " + formatCardLast4(card.last4),
        headlineLabel = stringResource(R.string.home_card_spent_cycle),
        headline = AppDigits.display(formatLocalizedMoney(card.statementSpendingNet)),
        stats = listOf(
            GlanceCardStat(stringResource(R.string.home_card_available),
                snapshot?.availableBalance?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
            GlanceCardStat(stringResource(R.string.home_card_amount_due),
                dueAmount?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable, dueHint?.let(AppDigits::display)),
        ),
        modifier = modifier,
        footnote = stringResource(R.string.home_card_no_data).takeIf { snapshot == null },
        onClick = onClick,
    )
}
