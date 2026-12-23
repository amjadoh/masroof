package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.LoanEnd
import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofCardAccent
import com.baraa.masroof.presentation.common.MasroofText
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
internal fun FinishedRow(name: String, paid: String, endedOn: java.time.LocalDate, note: String? = null, menu: (@Composable () -> Unit)? = null) {
    HorizontalDivider(color = MasroofThemeExtras.extendedColors.cardBorder)
    Column(Modifier.fillMaxWidth().padding(vertical = MasroofGlance.innerGap), verticalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
            MasroofText(AppDigits.display(name), Modifier.weight(1f), style = MasroofGlance.figureSmall)
            MasroofText(AppDigits.display(paid), style = MasroofGlance.figureSmall)
            menu?.invoke()
        }
        MasroofText(AppDigits.display(note ?: stringResource(R.string.finished_ended_on, formatLocalizedTransactionDate(endedOn, "d MMM yyyy"))),
            style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What ended a loan and when, in one plain sentence. */
@Composable
private fun endedBy(end: LoanEnd): String = AppDigits.display(stringResource(when (end.reason) {
    LoanEndReason.BANK_SAID_ZERO -> R.string.loan_ended_bank
    LoanEndReason.BANK_SAID_CLOSED -> R.string.loan_ended_bank_closed
    LoanEndReason.PAID_DOWN -> R.string.loan_ended_paid_down
    LoanEndReason.OWNER_SAID -> R.string.loan_ended_owner
    LoanEndReason.OWNER_STOPPED -> R.string.loan_ended_stopped
    LoanEndReason.WENT_SILENT -> R.string.loan_ended_silent
}, formatLocalizedTransactionDate(end.on, "d MMM yyyy")))

@Composable
internal fun FinishedLoansSection(loans: List<LoanOverview>, actions: OwedItemActions?, startExpanded: Boolean = false) {
    if (loans.isEmpty()) return
    FinishedSection(stringResource(R.string.loans_finished_title, loans.size), "loans-finished", startExpanded) {
        com.baraa.masroof.presentation.common.MasroofGuidanceLabel(stringResource(R.string.finished_paid_label), stringResource(R.string.finished_paid_hint),
            style = MasroofGlance.caption)
        loans.forEach { loan ->
            val end = loan.end ?: return@forEach
            FinishedRow(loan.displayLabel + " · " + com.baraa.masroof.presentation.settings.settingsBankLabel(loan.bank),
                loan.recordedPaid?.let { formatLocalizedMoney(it) }.orEmpty(), end.on, endedBy(end)) { LoanMenu(loan, actions) }
        }
    }
}

/** In the period a loan ended: that it is over, and what showed it. */
@Composable
internal fun LoanEndedCard(loan: LoanOverview) {
    val end = loan.end ?: return
    MasroofCard(Modifier.testTag("loan-ended")) {
        // That no message comes is no word that it was paid.
        if (end.reason != LoanEndReason.WENT_SILENT) MasroofBadge(stringResource(R.string.schedule_done), MasroofCardAccent.Inflow)
        MasroofText(endedBy(end), style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
