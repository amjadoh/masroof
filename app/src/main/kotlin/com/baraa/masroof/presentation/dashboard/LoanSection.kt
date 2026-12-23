package com.baraa.masroof.presentation.dashboard

import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.LoanOverview
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofHeroCard
import com.baraa.masroof.presentation.common.MasroofDetailRow
import com.baraa.masroof.ui.theme.MasroofHeroRole
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun LoanSummaryTile(loan: LoanOverview, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    menu: (@Composable () -> Unit)? = null) {
    val date = DateTimeFormatter.ofPattern("d MMM", LocalConfiguration.current.locales[0])
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    EntitySummaryCard(loan.label(), "", MasroofIcons.moneyMovement,
        MasroofThemeExtras.extendedColors.liability, modifier, onClick, actionLabel = stringResource(R.string.reference_loan_details), bankLabel = com.baraa.masroof.presentation.settings.settingsBankLabel(loan.bank), menu = menu,
        bankColor = com.baraa.masroof.ui.theme.MasroofGlance.bankMark(loan.bank.id)) {
        LoanLateLines(loan)
        if (loan.end != null) MasroofBadge(stringResource(R.string.schedule_done), com.baraa.masroof.presentation.common.MasroofCardAccent.Inflow,
            Modifier.testTag("loan-paid-off"))
        MasroofDetailRow(stringResource(R.string.approved_loan_remaining), loan.remainingBalance?.let { formatLocalizedMoney(it) } ?: unavailable, dense = true)
        loan.principalLeft?.let { MasroofDetailRow(stringResource(R.string.loan_principal_left), formatLocalizedMoney(it), dense = true) }
        if (loan.needsBalance) com.baraa.masroof.presentation.common.MasroofText(stringResource(R.string.loan_balance_unknown),
            Modifier.testTag("loan-needs-balance"), style = com.baraa.masroof.ui.theme.MasroofGlance.caption,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
        MasroofDetailRow(stringResource(R.string.approved_last_installment), loan.latestInstallmentAmount?.let { formatLocalizedMoney(it) } ?: unavailable, valueColor = MasroofThemeExtras.extendedColors.liability, dense = true)
        MasroofDetailRow(stringResource(R.string.approved_installment_date), loan.latestInstallmentAsOf?.let { date.format(it.atZone(ZoneId.systemDefault())) } ?: unavailable, dense = true)
        MasroofDetailRow(stringResource(R.string.approved_balance_date), loan.remainingBalanceAsOf?.let { date.format(it.atZone(ZoneId.systemDefault())) } ?: unavailable, dense = true)
    }
}

/** Each late installment on its own line: its day, how many days late, and its amount. */
@Composable
private fun LoanLateLines(loan: LoanOverview) {
    val late = loan.dues.orEmpty().filter { it.late }
    if (late.isEmpty()) return
    val today = loan.asOf ?: java.time.LocalDate.now()
    val coral = MasroofThemeExtras.extendedColors.outflow
    Column(Modifier.testTag("loan-late")) {
        MasroofBadge(com.baraa.masroof.application.locale.AppDigits.display(androidx.compose.ui.res.pluralStringResource(
            R.plurals.loan_late_installments, late.size, late.size)), com.baraa.masroof.presentation.common.MasroofCardAccent.Outflow)
        late.forEach { due ->
            MasroofDetailRow(com.baraa.masroof.application.locale.AppDigits.display(com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate(due.on, "d MMM") +
                " · " + dueCountdown(java.time.temporal.ChronoUnit.DAYS.between(today, due.on))), formatLocalizedMoney(due.amount), valueColor = coral, dense = true)
        }
    }
}

@Composable
fun LoanDetailSummaryCard(
    loan: LoanOverview,
    modifier: Modifier = Modifier,
    zoneId: ZoneId = ZoneId.systemDefault(),
    menu: (@Composable () -> Unit)? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = DateTimeFormatter.ofPattern("d MMM", locale)
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        MasroofHeroCard(loan.label() + " · " + stringResource(R.string.approved_loan_remaining),
            loan.remainingBalance?.let { formatLocalizedMoney(it) } ?: unavailable,
            subtitle = com.baraa.masroof.presentation.settings.settingsBankLabel(loan.bank), role = MasroofHeroRole.Liability,
            bankId = loan.bank.id)
        MasroofCard {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                com.baraa.masroof.presentation.common.MasroofText(stringResource(R.string.reference_loan_data), Modifier.weight(1f),
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                menu?.invoke()
            }
            LoanLateLines(loan)
            MasroofDetailRow(stringResource(R.string.reference_loan_type), stringResource(when (loan.loanType) {
                com.baraa.masroof.domain.model.LoanType.PERSONAL -> R.string.settings_loan_type_personal
                com.baraa.masroof.domain.model.LoanType.AUTO -> R.string.settings_loan_type_auto
                com.baraa.masroof.domain.model.LoanType.MORTGAGE -> R.string.settings_loan_type_mortgage
            }))
            loan.principalLeft?.let { MasroofDetailRow(stringResource(R.string.loan_principal_left), formatLocalizedMoney(it)) }
            MasroofDetailRow(stringResource(R.string.approved_last_installment), loan.latestInstallmentAmount?.let { formatLocalizedMoney(it) } ?: unavailable, valueColor = MasroofThemeExtras.extendedColors.liability)
            MasroofDetailRow(stringResource(R.string.approved_installment_date), loan.latestInstallmentAsOf?.let { date.format(it.atZone(zoneId)) } ?: unavailable)
            MasroofDetailRow(stringResource(R.string.approved_balance_date), loan.remainingBalanceAsOf?.let { date.format(it.atZone(zoneId)) } ?: unavailable)
        }
    }
}
