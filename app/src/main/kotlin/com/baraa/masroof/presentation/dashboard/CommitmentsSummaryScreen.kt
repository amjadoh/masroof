package com.baraa.masroof.presentation.dashboard

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CommitmentMatchIssue
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.OwedGroup
import com.baraa.masroof.application.dashboard.OwedStand
import com.baraa.masroof.application.dashboard.PaidInPeriod
import com.baraa.masroof.application.dashboard.aggregateRemainingBalance
import com.baraa.masroof.application.dashboard.installmentsLeft
import com.baraa.masroof.application.dashboard.loanAsk
import com.baraa.masroof.application.dashboard.paidInPeriod
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.common.MasroofColumnPart
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.components.MasroofColumns
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.glance.GlanceShareBar
import com.baraa.masroof.ui.glance.GlanceSumLine
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.glance.GlanceWideTile
import com.baraa.masroof.ui.glance.glanceBankColours
import com.baraa.masroof.ui.glance.glancePlainColours
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.LocalDate
import kotlinx.coroutines.delay

/*
 * Commitments and loans on one page (decision 2026-12-24). Each half opens with its card on the home page, and
 * the cards under it are exactly what adds up to it, late ones first. What comes after that day stands apart, under its
 * own line, and so does what the figure leaves out because the app is not sure of it. What was paid is folded away.
 */

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CommitmentsSummaryScreen(state: DashboardUiState, onBack: () -> Unit,
    onOpenCommitment: (CommitmentDashboardRow) -> Unit, onOpenPayment: ((String) -> Unit)? = null,
    actions: OwedItemActions? = null, onOpenLoan: (LoanOverview) -> Unit = {},
    /** False on the page the bar at the bottom opens. */
    showBack: Boolean = true, finishedExpanded: Boolean = false,
    /** The half whose card was tapped on the home page: the page starts at it, once. */
    openAt: OwedGroup? = null, onOpenedAt: () -> Unit = {}) {
    BackHandler(onBack = onBack)
    val today = LocalDate.now()
    val glance = state.glance
    val rows = state.commitmentsOverview.rows
    val loansHead = remember { BringIntoViewRequester() }
    val screen = with(LocalDensity.current) { LocalConfiguration.current.screenHeightDp * density }
    LaunchedEffect(openAt) {
        if (openAt == OwedGroup.LOANS) {
            delay(100)
            // Taller than the screen, so its top is what comes to the top.
            loansHead.bringIntoView(Rect(0f, 0f, 1f, screen * 2))
        }
        if (openAt != null) onOpenedAt()
    }
    val dueTile: @Composable (CommitmentDue) -> Unit = { due ->
        val row = state.commitmentRow(due.key)
        CommitmentTile(due, row, onOpen = row?.let { { onOpenCommitment(it) } },
            menu = row?.takeIf { actions != null && it.hasMenu() }?.let { { CommitmentRowMenu(it, null, actions, onEdit = { onOpenCommitment(it) }) } },
            asked = glance?.owedUntil != null)
    }
    // Only a period that is not the current one says which it is: there the headings have no figure and nothing is late.
    DashboardSummaryScaffold(stringResource(R.string.owed_page_title), state, onBack.takeIf { showBack }, showPeriod = !state.isCurrentPeriod, columns = true) {
        MasroofColumns {
            MasroofColumnPart {
                val dues = glance?.upcoming.orEmpty().filter { OwedGroup.of(it.source) == OwedGroup.COMMITMENTS }
                val paid = paidInPeriod(rows.filter { it.source != CommitmentDashboardSource.CREDIT_CARD })
                OwedHeader(OwedGroup.COMMITMENTS, glance)
                if (dues.isEmpty() && paid.rows.isEmpty()) Quiet(stringResource(R.string.reference_no_commitments))
                OwedInTurn(glance, dues, { it }, tile = dueTile)
                val unseen = rows.filter { it.status == CommitmentPaymentStatus.UNSEEN && it.source != CommitmentDashboardSource.LOAN }
                if (unseen.isNotEmpty()) {
                    Quiet(stringResource(R.string.schedule_unseen))
                    Tiles(unseen) { row -> UnseenTile(row, { onOpenCommitment(row) }) { CommitmentRowMenu(row, null, actions, onEdit = { onOpenCommitment(row) }) } }
                }
                PaidSection(paid, finishedExpanded, onOpenCommitment, onOpenPayment, actions)
            }
            MasroofColumnPart(second = true) {
                val loans = state.followedLoansOverview()
                val dues = glance?.upcoming.orEmpty().filter { OwedGroup.of(it.source) == OwedGroup.LOANS }
                // A loan that ended stays in view until its period does.
                val (over, running) = loans?.loans.orEmpty().partition { it.end != null }
                val inTurn = running.sortedWith(compareBy(nullsLast<LocalDate>()) { loan -> state.duesOf(loan).firstOrNull()?.dueDate })
                val listed = running.map { LoanOwnershipKey.of(it) }.toSet()
                OwedHeader(OwedGroup.LOANS, glance, Modifier.bringIntoViewRequester(loansHead))
                if (running.isEmpty()) Quiet(stringResource(R.string.loans_none_running))
                // Asked for with the overdrawn account it is part of: that is no loan without a date.
                val (inside, apart) = inTurn.partition { loan -> state.duesOf(loan).let { it.isEmpty() && loanAsk(glance, it, LoanOwnershipKey.of(loan), today).insideAccount } }
                val loanTile: @Composable (LoanOverview) -> Unit = { loan -> LoanTile(loan, state.duesOf(loan), glance, today, { onOpenLoan(loan) }, actions) }
                // An installment whose loan is not on the page still counts in the figure above, so it is still shown.
                val alone = dues.filter { state.commitmentRow(it.key)?.loanKey !in listed }
                OwedInTurn(glance, apart.map { LoanOrDue(it, state.duesOf(it).firstOrNull()) } + alone.map { LoanOrDue(null, it) }, { it.due },
                    afterAsked = {
                        if (inside.isNotEmpty()) {
                            Quiet(stringResource(R.string.loan_inside_account), Modifier.testTag("owed-inside"))
                            Tiles(inside, loanTile)
                        }
                        if (over.isNotEmpty()) {
                            Quiet(stringResource(R.string.schedule_done), Modifier.testTag("owed-over"))
                            Tiles(over, loanTile)
                        }
                    }) { one -> if (one.loan != null) loanTile(one.loan) else if (one.due != null) dueTile(one.due) }
                // Every one of them has a figure, or their sum says nothing.
                if (running.size > 1) loans?.copy(loans = running)?.aggregateRemainingBalance()?.let { left ->
                    GlanceSumLine(stringResource(R.string.loans_left_in_all), Modifier.testTag("loans-left-in-all"), amount = tileMoney(left))
                }
                loans?.let { FinishedLoansSection(it.finished, actions, finishedExpanded) }
            }
        }
    }
}

/** A running loan with its nearest installment, or an installment whose loan is not on the page. */
private class LoanOrDue(val loan: LoanOverview?, val due: CommitmentDue?)

/**
 * The cards that make up the section's figure, then each kind it leaves out under a line that says why ([OwedStand]).
 * [afterAsked] stands right after the ones in the figure, so nothing of it falls under a line that is not about it.
 */
@Composable
private fun <T> OwedInTurn(glance: MoneyAtAGlance?, items: List<T>, due: (T) -> CommitmentDue?, afterAsked: @Composable () -> Unit = {}, tile: @Composable (T) -> Unit) {
    val today = LocalDate.now()
    val stands = items.groupBy { glance?.standOf(due(it), today) ?: OwedStand.ASKED }
    OwedStand.entries.forEach { stand ->
        stands[stand]?.let { here ->
            owedStandLine(stand, glance?.owedUntil)?.let { Quiet(it, Modifier.testTag("owed-" + stand.name.lowercase())) }
            Tiles(here, tile)
        }
        if (stand == OwedStand.ASKED) afterAsked()
    }
}

/** The words over the dues that stand outside the figure; null over the ones that are in it. */
@Composable
internal fun owedStandLine(stand: OwedStand, until: LocalDate?): String? = when (stand) {
    OwedStand.ASKED -> null
    OwedStand.AFTER -> until?.let { AppDigits.display(stringResource(R.string.owed_after, dayAndMonth(it))) }
    OwedStand.UNDATED -> stringResource(R.string.owed_undated)
    OwedStand.OTHER_CURRENCY -> stringResource(R.string.owed_other_currency)
    OwedStand.UNSURE -> stringResource(R.string.owed_unsure)
}

@Composable
private fun <T> Tiles(items: List<T>, tile: @Composable (T) -> Unit) {
    if (items.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) { items.forEach { tile(it) } }
}

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) = MasroofText(text, modifier, style = MasroofGlance.eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** The installments the app expects for this loan, the nearest first. */
internal fun DashboardUiState.duesOf(loan: LoanOverview): List<CommitmentDue> {
    val key = LoanOwnershipKey.of(loan)
    return glance?.upcoming.orEmpty().filter { OwedGroup.of(it.source) == OwedGroup.LOANS && commitmentRow(it.key)?.loanKey == key }
}

/** The day and its month never part. */
@Composable
internal fun dayAndMonth(day: LocalDate): String = AppDigits.display(formatLocalizedTransactionDate(day, "d MMMM").replace(' ', '\u00A0'))

/** «2 من 4», which never parts either. */
@Composable
private fun ofHowMany(number: Int, count: Int): String = stringResource(R.string.owed_payment_of, number, count).replace(' ', '\u00A0')

/** Who it is with, when the app knows, else what kind of thing it is. */
@Composable
private fun markOf(row: CommitmentDashboardRow?, source: CommitmentDashboardSource): String = stringResource(when {
    row?.scheduleId?.startsWith("tamara:") == true -> R.string.schedule_origin_tamara
    row?.scheduleId?.startsWith("tabby:") == true -> R.string.schedule_origin_tabby
    source == CommitmentDashboardSource.SCHEDULE -> R.string.owed_mark_schedule
    source == CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> R.string.owed_mark_account
    else -> R.string.owed_mark_user
})

/** Whether [CommitmentRowMenu] has anything to offer for it. */
private fun CommitmentDashboardRow.hasMenu(): Boolean = source == CommitmentDashboardSource.SCHEDULE && scheduleId != null ||
    source == CommitmentDashboardSource.USER && userCommitmentId != null

/** One payment: how much and in how many days, whose it is, how much of it is behind, and what stays after it. */
@Composable
internal fun CommitmentTile(due: CommitmentDue, row: CommitmentDashboardRow?, onOpen: (() -> Unit)?, menu: (@Composable () -> Unit)?,
    /** False in a period that is not the current one: nothing on it is late or near. */
    asked: Boolean = true) {
    val shape = dueShape(due)
    val colors = MasroofThemeExtras.extendedColors
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val late = asked && shape.tone == GlanceTone.Late
    val number = due.installmentNumber
    val count = due.installmentCount
    val paymentOf = if (number != null && count != null) ofHowMany(number, count) else null
    val remark = row?.paymentMatchIssue?.let { stringResource(when (it) {
        CommitmentMatchIssue.AMBIGUOUS_PAYMENT -> R.string.commitment_payment_ambiguous
        CommitmentMatchIssue.MISSING_SOURCE -> R.string.commitment_payment_missing_source
    }) } ?: due.causedBy?.let { stringResource(R.string.home_due_caused_by, it) }
    val end = row?.previousAmount?.let { stringResource(R.string.commitment_price_changed, tileMoney(it).text) }
        ?: due.scheduleRemaining?.takeIf { it.amount.signum() > 0 }?.let { stringResource(R.string.owed_left, tileMoney(it).text) }
    GlanceWideTile(
        mark = markOf(row, due.source),
        amount = tileMoney(due.amount),
        note = when {
            !asked -> ""
            shape.stateNeedsLook -> shape.meta + " · " + shape.state
            else -> shape.meta
        },
        title = AppDigits.display(due.name).replace("•• ", "••\u00A0"),
        colours = glancePlainColours(if (late) colors.outflow else colors.liability),
        modifier = Modifier.testTag("owed-tile"),
        noteColor = if (late) colors.outflow else if (asked && shape.tone == GlanceTone.Soon) colors.liability else muted,
        start = AppDigits.display(listOfNotNull(due.dueDate?.let { dayAndMonth(it) }, paymentOf).joinToString(" · ")).takeIf { it.isNotEmpty() },
        end = end?.let { AnnotatedString(AppDigits.display(it)) },
        onClick = onOpen,
        action = menu?.let { dots -> @Composable { _: Color -> dots() } },
        middle = {
            if (remark != null) MasroofText(AppDigits.display(remark), style = MasroofGlance.caption, color = muted)
            // What is behind the owner: the payment asked for now is not.
            else if (number != null && count != null && count > 0) GlanceShareBar((number - 1f) / count, colors.liability)
        },
    )
}

/** A payment whose date passed with no message of it: neither late nor paid, only unknown. */
@Composable
private fun UnseenTile(row: CommitmentDashboardRow, onOpen: () -> Unit, menu: @Composable () -> Unit) {
    val number = row.installmentNumber
    val count = row.installmentCount
    GlanceWideTile(
        mark = markOf(row, row.source), amount = tileMoney(row.amount), note = row.expectedDate?.let { dayAndMonth(it) }.orEmpty(),
        title = AppDigits.display(row.displayName), colours = glancePlainColours(MaterialTheme.colorScheme.onSurfaceVariant),
        modifier = Modifier.testTag("owed-unseen-tile"),
        start = if (number != null && count != null) AppDigits.display(ofHowMany(number, count)) else null,
        end = row.scheduleRemaining?.takeIf { it.amount.signum() > 0 }?.let { AnnotatedString(AppDigits.display(stringResource(R.string.owed_left, tileMoney(it).text))) },
        onClick = onOpen, action = if (row.hasMenu()) (@Composable { _: Color -> menu() }) else null)
}

/**
 * A running loan in its bank's colour: what it asks for by the heading's day (or its next installment, for the ones after
 * it), and what is left of the whole.
 */
@Composable
internal fun LoanTile(loan: LoanOverview, dues: List<CommitmentDue>, glance: MoneyAtAGlance?, today: LocalDate, onOpen: (() -> Unit)?, actions: OwedItemActions?) {
    val bankName = AppDigits.display(settingsBankLabel(loan.bank))
    val colours = glanceBankColours(loan.bank.id)
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val ask = loanAsk(glance, dues, LoanOwnershipKey.of(loan), today)
    val first = dues.firstOrNull()
    val end = loan.end
    val installment = first?.amount ?: loan.latestInstallmentAmount
    val amount = if (end != null) loan.recordedPaid ?: installment else ask.amount ?: installment
    val left = loan.remainingBalance ?: loan.principalLeft
    val payments = loan.installmentsLeft(installment)
    val days = ask.installments.mapNotNull { it.dueDate }.map { dayAndMonth(it) }
    GlanceWideTile(
        mark = MasroofGlance.bankShortMark(loan.bank.id) ?: bankName,
        amount = amount?.let { tileMoney(it) } ?: AnnotatedString(unavailable),
        note = when {
            // That no message comes is no word that it was paid.
            end?.reason == LoanEndReason.WENT_SILENT -> AppDigits.display(stringResource(R.string.loan_ended_silent, dayAndMonth(end.on)))
            end != null -> stringResource(R.string.schedule_done)
            // A period that is not the current one asks for nothing: that it holds no day says nothing about the loan.
            glance != null && glance.owedUntil == null -> ""
            ask.insideAccount -> stringResource(R.string.loan_inside_account)
            // The figure is the sum of them all, so no one day or lateness stands beside it as if it were that one's.
            days.size > 1 -> AppDigits.display(listOfNotNull(pluralStringResource(R.plurals.owed_payments, days.size, days.size),
                stringResource(R.string.owed_has_late).takeIf { ask.late > 0 }).joinToString(" · "))
            ask.late > 1 -> AppDigits.display(pluralStringResource(R.plurals.loan_late_installments, ask.late, ask.late))
            first != null -> dueShape(first).meta
            else -> stringResource(R.string.home_due_no_date)
        },
        title = AppDigits.display(loan.label()),
        colours = colours,
        modifier = Modifier.testTag("loan-tile"),
        start = when {
            end != null -> stringResource(R.string.loan_paid_seen).takeIf { loan.recordedPaid != null }
            days.size > 1 -> days.joinToString(" · ")
            else -> first?.dueDate?.let { AppDigits.display(stringResource(R.string.loan_installment_on, dayAndMonth(it))) }
        },
        end = payments?.takeIf { days.size < 2 }?.let { AnnotatedString(AppDigits.display(pluralStringResource(R.plurals.loan_installments_left, it, it))) },
        onClick = onOpen,
        action = actions?.let { offered -> @Composable { ink: Color -> LoanMenu(loan, offered, tint = ink) } },
        middle = {
            // The owner can write it himself from the menu, so why it is not there is said.
            if (left == null && loan.needsBalance) MasroofFitText(stringResource(R.string.loan_balance_unknown), MasroofGlance.caption, Modifier.fillMaxWidth(), colours.inkMuted)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                MasroofText(stringResource(if (loan.remainingBalance == null && loan.principalLeft != null) R.string.loan_principal_left_short else R.string.loan_left_label),
                    style = MasroofGlance.caption, color = colours.inkMuted)
                if (left != null) MasroofFitText(tileMoney(left), MasroofGlance.figure, Modifier.weight(1f), colours.ink)
                else MasroofText(unavailable, style = MasroofGlance.captionStrong, color = colours.ink)
            }
        },
    )
}

/** What was paid this period, folded: each opens its own movement when there is one, and what the owner can do with it is in its three dots. */
@Composable
internal fun PaidSection(paid: PaidInPeriod, startExpanded: Boolean, onOpenCommitment: (CommitmentDashboardRow) -> Unit, onOpenPayment: ((String) -> Unit)?,
    actions: OwedItemActions? = null) {
    if (paid.rows.isEmpty()) return
    FinishedSection(stringResource(R.string.owed_paid_title, paid.rows.size, formatLocalizedMoney(paid.total)), "commitments-paid", startExpanded) {
        paid.rows.forEach { row ->
            val payment = row.paymentTransactionId
            val state = stringResource(if (row.paidOff) R.string.schedule_done else R.string.dashboard_commitments_status_paid)
            Column(Modifier.fillMaxWidth().clickable { if (payment != null && onOpenPayment != null) onOpenPayment(payment) else onOpenCommitment(row) }) {
                FinishedRow(commitmentRowLabel(row), formatLocalizedMoney(row.amount), row.expectedDate ?: LocalDate.now(),
                    note = row.expectedDate?.let { stringResource(R.string.owed_on, state, dayAndMonth(it)) } ?: state,
                    menu = if (actions != null && row.hasMenu()) ({ CommitmentRowMenu(row, null, actions, onEdit = { onOpenCommitment(row) }) }) else null)
            }
        }
    }
}
