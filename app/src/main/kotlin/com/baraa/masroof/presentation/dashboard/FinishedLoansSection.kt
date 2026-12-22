package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofCardAccent
import com.baraa.masroof.presentation.common.MasroofManagementAction
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.common.MasroofTextButton
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/** A titled card that opens and closes: what is over stays reachable without taking room. Nothing when it is empty. */
@Composable
internal fun FinishedSection(title: String, tag: String, startExpanded: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(startExpanded) }
    MasroofCard(Modifier.testTag(tag)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = MasroofGlance.touchTarget).testTag("$tag-toggle"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
            MasroofText(AppDigits.display(title), Modifier.weight(1f), style = MasroofGlance.eyebrow)
            MasroofText(stringResource(if (expanded) R.string.finished_hide else R.string.finished_show),
                style = MasroofGlance.captionStrong, color = MaterialTheme.colorScheme.primary)
        }
        if (expanded) content()
    }
}

/** One finished loan or schedule: its name, what the app saw paid, and when it ended. */
@Composable
internal fun FinishedRow(name: String, paid: String, endedOn: java.time.LocalDate, undo: (() -> Unit)? = null) {
    HorizontalDivider(color = MasroofThemeExtras.extendedColors.cardBorder)
    Column(Modifier.fillMaxWidth().padding(vertical = MasroofGlance.innerGap), verticalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
            MasroofText(AppDigits.display(name), Modifier.weight(1f), style = MasroofGlance.figureSmall)
            MasroofText(AppDigits.display(paid), style = MasroofGlance.figureSmall)
        }
        MasroofText(AppDigits.display(stringResource(R.string.finished_ended_on, formatLocalizedTransactionDate(endedOn, "d MMM yyyy"))),
            style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (undo != null) MasroofTextButton(undo, Modifier.testTag("finished-undo")) { MasroofText(stringResource(R.string.loan_paid_off_undo)) }
    }
}

@Composable
internal fun FinishedLoansSection(loans: List<LoanOverview>, onUndo: (LoanOverview) -> Unit, startExpanded: Boolean = false) {
    if (loans.isEmpty()) return
    FinishedSection(stringResource(R.string.loans_finished_title, loans.size), "loans-finished", startExpanded) {
        com.baraa.masroof.presentation.common.MasroofGuidanceLabel(stringResource(R.string.finished_paid_label), stringResource(R.string.finished_paid_hint),
            style = MasroofGlance.caption)
        loans.forEach { loan ->
            val end = loan.end ?: return@forEach
            FinishedRow(loan.displayLabel + " · " + com.baraa.masroof.presentation.settings.settingsBankLabel(loan.bank),
                loan.recordedPaid?.let { formatLocalizedMoney(it) }.orEmpty(), end.on,
                undo = if (end.reason == LoanEndReason.OWNER_SAID) ({ onUndo(loan) }) else null)
        }
    }
}

/** «سددته كامل» while the loan runs, with a question first; once it is over, what ended it and the way back. */
@Composable
internal fun LoanPaidOffCard(loan: LoanOverview, onPaidOff: () -> Unit, onUndo: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) AlertDialog(onDismissRequest = { asking = false },
        title = { MasroofText(stringResource(R.string.loan_paid_off_ask_title)) },
        text = { MasroofText(stringResource(R.string.loan_paid_off_ask_body)) },
        confirmButton = { MasroofTextButton({ asking = false; onPaidOff() }, Modifier.testTag("loan-paid-off-confirm")) {
            MasroofText(stringResource(R.string.loan_paid_off_action)) } },
        dismissButton = { MasroofTextButton({ asking = false }) { MasroofText(stringResource(R.string.settings_cancel)) } })
    val end = loan.end
    if (end == null) {
        MasroofManagementAction(stringResource(R.string.loan_paid_off_action), { asking = true }, Modifier.testTag("loan-paid-off-action"))
        return
    }
    MasroofCard(Modifier.testTag("loan-ended")) {
        MasroofBadge(stringResource(R.string.schedule_done), MasroofCardAccent.Inflow)
        MasroofText(AppDigits.display(stringResource(if (end.reason == LoanEndReason.OWNER_SAID) R.string.loan_ended_owner else R.string.loan_ended_bank,
            formatLocalizedTransactionDate(end.on, "d MMM yyyy"))), style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (end.reason == LoanEndReason.OWNER_SAID) MasroofTextButton(onUndo, Modifier.testTag("loan-paid-off-undo")) {
            MasroofText(stringResource(R.string.loan_paid_off_undo)) }
    }
}
