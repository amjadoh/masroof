package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentMatchIssue
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofCardAccent
import com.baraa.masroof.presentation.common.MasroofHeroCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofReferenceMoney
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.common.MasroofTextButton
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.glance.GlanceDueRuler
import com.baraa.masroof.ui.glance.GlanceDueTimeline
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofHeroRole
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.format.DateTimeFormatter

@Composable
fun CommitmentsSummaryScreen(state: DashboardUiState, onBack: () -> Unit,
    onOpenCommitment: (CommitmentDashboardRow) -> Unit, onOpenPayment: ((String) -> Unit)? = null,
    actions: com.baraa.masroof.application.commitment.OwedItemActions? = null) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val overview = state.commitmentsOverview
    val date = DateTimeFormatter.ofPattern("d MMM", LocalConfiguration.current.locales[0])
    val colors = MasroofThemeExtras.extendedColors
    DashboardSummaryScaffold(stringResource(R.string.approved_commitments), state, onBack, columns = true) {
        fun loanOf(row: CommitmentDashboardRow) = row.loanKey?.let { key -> state.loansOverview?.loans?.firstOrNull { LoanOwnershipKey.of(it) == key } }
        // Late ones come first and by themselves; an overdrawn account has no date to be late by.
        val rowsByKey = overview.rows.associateBy { it.key }
        val late = state.glance?.upcoming.orEmpty().filter { it.state == com.baraa.masroof.application.dashboard.DueState.OVERDUE &&
            it.source != CommitmentDashboardSource.ACCOUNT_OVERDRAFT && it.key in rowsByKey }
        val lateKeys = late.mapTo(hashSetOf()) { it.key }
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
        MasroofHeroCard(stringResource(R.string.dashboard_commitments_remaining), formatLocalizedMoney(overview.remaining),
            stringResource(R.string.dashboard_commitments_total) + " " + formatLocalizedMoney(overview.total) + " · " +
                stringResource(R.string.dashboard_commitments_paid) + " " + formatLocalizedMoney(overview.paid), role = MasroofHeroRole.Liability)
        if (late.isNotEmpty()) MasroofCard(Modifier.testTag("commitments-late")) {
            MasroofText(stringResource(R.string.commitments_late_title), style = MaterialTheme.typography.titleSmall, color = colors.outflow)
            late.forEach { due ->
                val row = rowsByKey.getValue(due.key)
                Row(Modifier.fillMaxWidth().clickable { onOpenCommitment(row) }.padding(vertical = MasroofGlance.tightGap),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofReference.rowGap)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.inlineGap)) {
                        MasroofText(commitmentRowLabel(row), style = MasroofReference.pair)
                        MasroofText(com.baraa.masroof.application.locale.AppDigits.display(listOfNotNull(due.dueDate?.let(date::format),
                            due.daysUntil?.let { dueCountdown(it) }).joinToString(" · ")), style = MaterialTheme.typography.labelSmall, color = colors.outflow)
                    }
                    MasroofReferenceMoney(formatLocalizedMoney(due.amount), style = MaterialTheme.typography.titleSmall)
                    CommitmentRowMenu(row, loanOf(row), actions, onEdit = { onOpenCommitment(row) })
                }
            }
        }
        state.glance?.let { glance ->
            val coming = glance.dueWithin().filter { it.key !in lateKeys }
            MasroofCard(Modifier.testTag("commitments-ahead")) {
                MasroofText(stringResource(R.string.commitments_next_30_title), style = MaterialTheme.typography.titleSmall)
                if (coming.isEmpty()) {
                    MasroofText(stringResource(R.string.commitments_all_clear), Modifier.padding(top = MasroofSpacing.smallGap),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    // A due from the next cycle has no row on this page yet: it is shown, but it is not a button.
                    val known = overview.rows.map { it.key }.toSet()
                    val shapes = coming.map { dueShape(it).copy(canOpen = it.key in known) }
                    GlanceDueRuler(shapes, stringResource(R.string.home_due_today), stringResource(R.string.home_upcoming_day30))
                    HorizontalDivider(Modifier.padding(vertical = MasroofGlance.innerGap), color = colors.cardBorder)
                    GlanceDueTimeline(shapes, onOpen = { due -> overview.rows.firstOrNull { it.key == due.key }?.let(onOpenCommitment) })
                }
            }
        }
        }
        com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
        MasroofCard {
            overview.rows.filter { it.key !in lateKeys }.forEach { row ->
                val paid = row.status == CommitmentPaymentStatus.PAID
                val unseen = row.status == CommitmentPaymentStatus.UNSEEN
                val tint = if (paid) colors.inflow else if (unseen) MaterialTheme.colorScheme.onSurfaceVariant else colors.liability
                Row(Modifier.fillMaxWidth().clickable { onOpenCommitment(row) }.padding(vertical = MasroofReference.rowVertical),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MasroofReference.rowGap)) {
                    Surface(shape = MasroofShapes.small, color = if (paid) colors.inflowSoft else if (unseen) MaterialTheme.colorScheme.surfaceContainer else colors.liabilitySoft) {
                        Box(Modifier.size(MasroofReference.iconBox), contentAlignment = Alignment.Center) {
                            Icon(if (paid) MasroofIcons.success else MasroofIcons.calendar, null,
                                Modifier.size(MasroofReference.icon), tint = tint)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.inlineGap)) {
                        MasroofText(commitmentRowLabel(row), style = MasroofReference.pair)
                        row.expectedDate?.let { due ->
                            val days = row.daysUntil(java.time.LocalDate.now()).takeIf { !paid && !unseen }
                            val inGrace = row.source == CommitmentDashboardSource.LOAN || row.source == CommitmentDashboardSource.SCHEDULE
                            MasroofText(date.format(due) + (days?.let { " · " + if (it < 0 && inGrace) stringResource(R.string.home_due_waiting) else dueCountdown(it) } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (days != null && days < 0 && !inGrace) colors.liability else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // One payment of a schedule (typed in, Tamara, Tabby): what is left of the whole after it.
                        row.scheduleRemaining?.takeIf { !paid && !unseen || it.amount.signum() > 0 }?.let { left ->
                            MasroofText(com.baraa.masroof.application.locale.AppDigits.display(
                                stringResource(R.string.home_due_schedule_remaining, formatLocalizedMoney(left)) +
                                    if (row.scheduleConfirmed) "" else " · " + stringResource(R.string.data_state_expected)),
                                Modifier.testTag("commitment-schedule-remaining"),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        row.previousAmount?.let { before ->
                            MasroofText(stringResource(R.string.commitment_price_changed, formatLocalizedMoney(before)),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        MasroofBadge(stringResource(if (row.paidOff) R.string.schedule_done else if (paid) R.string.dashboard_commitments_status_paid
                            else if (unseen) R.string.schedule_unseen else R.string.dashboard_commitments_status_unpaid),
                            if (paid) MasroofCardAccent.Inflow else if (unseen) MasroofCardAccent.Account else MasroofCardAccent.Liability)
                        row.paymentMatchIssue?.let { issue ->
                            MasroofText(stringResource(when (issue) {
                                CommitmentMatchIssue.AMBIGUOUS_PAYMENT -> R.string.commitment_payment_ambiguous
                                CommitmentMatchIssue.MISSING_SOURCE -> R.string.commitment_payment_missing_source
                            }), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        row.paymentTransactionId?.let { id ->
                            if (onOpenPayment != null) MasroofTextButton(onClick = { onOpenPayment(id) }) {
                                MasroofText(stringResource(R.string.commitment_open_payment))
                            }
                        }
                    }
                    MasroofReferenceMoney(formatLocalizedMoney(row.amount), style = MaterialTheme.typography.titleSmall)
                    CommitmentRowMenu(row, loanOf(row), actions, onEdit = { onOpenCommitment(row) })
                }
                HorizontalDivider(color = colors.cardBorder)
            }
            if (overview.rows.isEmpty()) MasroofText(stringResource(R.string.reference_no_commitments))
        }
        }
        }
    }
}
