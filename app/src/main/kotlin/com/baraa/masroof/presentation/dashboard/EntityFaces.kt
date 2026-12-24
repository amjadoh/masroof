package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.DailySpendingTrend
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.dashboard.PrepaidCardOverview
import com.baraa.masroof.application.dashboard.cashPosition
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.glance.GlanceCardStat
import com.baraa.masroof.ui.glance.GlanceFace
import com.baraa.masroof.ui.glance.GlanceFaceText
import com.baraa.masroof.ui.glance.glanceMarkSaysName
import com.baraa.masroof.ui.theme.MasroofGlance
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/*
 * The accounts, the cards and the loans on one kind of card (decision 2026-12-24): the same size and the same order of
 * figures as [CreditCardFace], each in its bank's colour. What a face leaves out is on the page it opens.
 */

/** An account: what is in it, and what came in and went out in the period. */
@Composable
internal fun AccountFace(account: OwnedAccountUi, autoAdded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bankName = AppDigits.display(settingsBankLabel(account.bank))
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val movement = account.periodSummary?.cashPosition()
    GlanceFace(MasroofGlance.colours(account.bank.id), account.bank.id, GlanceFaceText(
        initial = bankInitial(bankName),
        name = DashboardRegistryLabels.customName(account.displayName)?.let(AppDigits::display)
            ?: bankName.takeUnless { glanceMarkSaysName(account.bank.id) }.orEmpty(),
        number = "•• " + AppDigits.display(DashboardRegistryLabels.accountLast4(account.maskedNumber)),
        headlineLabel = stringResource(R.string.dashboard_account_balance_title),
        headline = account.balance?.let { AppDigits.display(formatLocalizedMoney(it.balance)) } ?: stringResource(R.string.dashboard_account_balance_unset),
        stats = listOf(
            GlanceCardStat(stringResource(R.string.dashboard_total_inflow), movement?.inflow?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
            GlanceCardStat(stringResource(R.string.dashboard_total_spent), movement?.outflow?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
        ),
        footnote = stringResource(R.string.auto_review_added_automatically).takeIf { autoAdded },
    ), modifier.testTag("account-face"), onClick)
}

/** A loan: what is left of it, its installment, and the next date. Its three dots stay on the card. */
@Composable
internal fun LoanFace(loan: LoanOverview, onClick: () -> Unit, modifier: Modifier = Modifier, actions: OwedItemActions? = null) {
    val bankName = AppDigits.display(settingsBankLabel(loan.bank))
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val today = loan.asOf ?: LocalDate.now()
    val late = loan.dues.orEmpty().filter { it.late }
    val next = loan.dues.orEmpty().filter { !it.markedPaid }.minByOrNull { it.on }
    val installment = next?.amount ?: loan.latestInstallmentAmount
    GlanceFace(MasroofGlance.colours(loan.bank.id), loan.bank.id, GlanceFaceText(
        initial = bankInitial(bankName),
        name = AppDigits.display(loan.label()),
        number = "",
        headlineLabel = stringResource(if (loan.remainingBalance == null && loan.principalLeft != null) R.string.loan_principal_left else R.string.approved_loan_remaining),
        headline = (loan.remainingBalance ?: loan.principalLeft)?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable,
        stats = listOf(
            GlanceCardStat(stringResource(R.string.loan_face_installment), installment?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
            GlanceCardStat(stringResource(if (next == null) R.string.approved_installment_date else R.string.loan_face_next),
                (next?.on ?: loan.latestInstallmentAsOf?.atZone(java.time.ZoneId.systemDefault())?.toLocalDate())
                    ?.let { AppDigits.display(formatLocalizedTransactionDate(it, "d MMMM")) } ?: unavailable,
                next?.let { AppDigits.display(dueCountdown(ChronoUnit.DAYS.between(today, it.on))) }),
        ),
        footnote = when {
            loan.end != null -> stringResource(R.string.schedule_done)
            late.size > 1 -> AppDigits.display(pluralStringResource(R.plurals.loan_late_installments, late.size, late.size))
            loan.needsBalance && loan.principalLeft == null -> stringResource(R.string.loan_balance_unknown)
            else -> null
        },
    ), modifier.testTag("loan-face"), onClick, action = actions?.let { { ink -> LoanMenu(loan, it, tint = ink) } })
}

/** A mada card: what was spent with it this period, with what came back taken off. */
@Composable
internal fun DebitFace(debit: DebitCardOverview, trend: DailySpendingTrend?, ownedCards: List<OwnedCardUi>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bankName = AppDigits.display(settingsBankLabel(debit.bank))
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    GlanceFace(MasroofGlance.colours(debit.bank.id), debit.bank.id, GlanceFaceText(
        initial = bankInitial(bankName),
        name = AppDigits.display(debit.displayLabel(ownedCards)),
        number = "",
        headlineLabel = stringResource(R.string.debit_face_spent),
        headline = AppDigits.display(formatLocalizedMoney(debit.salaryPeriodSpendingNet)),
        stats = listOf(
            GlanceCardStat(stringResource(R.string.dashboard_expenses_before_refunds), trend?.let { AppDigits.display(formatLocalizedMoney(it.totalBeforeRefunds)) } ?: unavailable),
            GlanceCardStat(stringResource(R.string.reference_refunds), trend?.let { AppDigits.display(formatLocalizedMoney(it.totalRefunds)) } ?: unavailable),
        ),
        footnote = (debit.linkedAccountLabel ?: debit.linkedAccountMaskedNumber?.let { com.baraa.masroof.presentation.common.formatCardLast4(it) })
            ?.let { AppDigits.display(stringResource(R.string.dashboard_debit_card_linked_account) + " " + it) },
    ), modifier.testTag("debit-face"), onClick)
}

/** A prepaid card in one of its currencies: the balance its last message stated, and what went in and out of it. */
@Composable
internal fun PrepaidFace(card: PrepaidCardOverview, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bankName = AppDigits.display(settingsBankLabel(card.bank))
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val first = card.currencies.maxByOrNull { it.balanceReceivedAt ?: java.time.Instant.MIN }
    GlanceFace(MasroofGlance.colours(card.bank.id), card.bank.id, GlanceFaceText(
        initial = bankInitial(bankName),
        name = AppDigits.display(card.label()),
        number = "",
        headlineLabel = stringResource(R.string.prepaid_card_observed_balance),
        headline = first?.observedBalance?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable,
        stats = listOf(
            GlanceCardStat(stringResource(R.string.prepaid_card_top_ups), first?.topUps?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
            GlanceCardStat(stringResource(R.string.prepaid_card_spending), first?.spending?.let { AppDigits.display(formatLocalizedMoney(it)) } ?: unavailable),
        ),
        footnote = first?.balanceReceivedAt?.let {
            AppDigits.display(formatLocalizedTransactionDate(it.atZone(java.time.ZoneId.systemDefault()).toLocalDate(), "d MMMM")) },
    ), modifier.testTag("prepaid-face"), onClick)
}
