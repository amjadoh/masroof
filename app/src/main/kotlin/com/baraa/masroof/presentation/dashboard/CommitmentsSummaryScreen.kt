package com.baraa.masroof.presentation.dashboard

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.OwedGroup
import com.baraa.masroof.application.dashboard.aggregateRemainingBalance
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.MasroofColumnPart
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.components.MasroofColumns
import com.baraa.masroof.ui.glance.GlanceShareBar
import com.baraa.masroof.ui.glance.GlanceSumLine
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.glance.GlanceWideTile
import com.baraa.masroof.ui.glance.glanceBankColours
import com.baraa.masroof.ui.glance.glancePlainColours
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.math.RoundingMode
import java.time.LocalDate

/*
 * Commitments and loans on one page (decision 2026-12-24). Each half says the figure its card on the home page says, and
 * the cards under it are exactly what adds up to it, late ones first. What comes after that day stands apart, under its
 * own line, and what was paid is folded away.
 */

@Composable
fun CommitmentsSummaryScreen(state: DashboardUiState, onBack: () -> Unit,
    onOpenCommitment: (CommitmentDashboardRow) -> Unit, onOpenPayment: ((String) -> Unit)? = null,
    actions: OwedItemActions? = null, onOpenLoan: (LoanOverview) -> Unit = {},
    /** False on the page the bar at the bottom opens. */
    showBack: Boolean = true, finishedExpanded: Boolean = false) {
    BackHandler(onBack = onBack)
    val today = LocalDate.now()
    val glance = state.glance
    val rows = state.commitmentsOverview.rows
    val dueTile: @Composable (CommitmentDue) -> Unit = { due ->
        val row = state.commitmentRow(due.key)
        CommitmentTile(due, row, onOpen = row?.let { { onOpenCommitment(it) } },
            menu = row?.takeIf { actions != null && it.hasMenu() }?.let { { CommitmentRowMenu(it, null, actions, onEdit = { onOpenCommitment(it) }) } })
    }
    DashboardSummaryScaffold(stringResource(R.string.owed_page_title), state, onBack.takeIf { showBack }, showPeriod = false, columns = true) {
        MasroofColumns {
            MasroofColumnPart {
                val dues = glance?.upcoming.orEmpty().filter { OwedGroup.of(it.source) == OwedGroup.COMMITMENTS }
                OwedHeading(R.string.approved_commitments, OwedGroup.COMMITMENTS, glance, today)
                if (dues.isEmpty()) Quiet(stringResource(R.string.reference_no_commitments))
                OwedInTurn(glance, dues, { it }, dueTile)
                val unseen = rows.filter { it.status == CommitmentPaymentStatus.UNSEEN && it.source != CommitmentDashboardSource.LOAN }
                if (unseen.isNotEmpty()) {
                    Quiet(stringResource(R.string.schedule_unseen))
                    Tiles(unseen) { row -> UnseenTile(row, { onOpenCommitment(row) }) { CommitmentRowMenu(row, null, actions, onEdit = { onOpenCommitment(row) }) } }
                }
                PaidSection(rows.filter { it.status == CommitmentPaymentStatus.PAID && it.source != CommitmentDashboardSource.CREDIT_CARD },
                    finishedExpanded, onOpenCommitment, onOpenPayment)
            }
            MasroofColumnPart(second = true) {
                val loans = state.followedLoansOverview()
                val dues = glance?.upcoming.orEmpty().filter { OwedGroup.of(it.source) == OwedGroup.LOANS }
                // A loan that ended stays in view until its period does.
                val (over, running) = loans?.loans.orEmpty().partition { it.end != null }
                val inTurn = running.sortedWith(compareBy(nullsLast<LocalDate>()) { loan -> state.duesOf(loan).firstOrNull()?.dueDate })
                val listed = running.map { LoanOwnershipKey.of(it) }.toSet()
                OwedHeading(R.string.dashboard_loans_summary_screen_title, OwedGroup.LOANS, glance, today)
                if (running.isEmpty()) Quiet(stringResource(R.string.loans_none_running))
                OwedInTurn(glance, inTurn, { loan -> state.duesOf(loan).firstOrNull() }) { loan -> LoanTile(loan, state.duesOf(loan), glance, today, { onOpenLoan(loan) }, actions) }
                // An installment whose loan is not on the page still counts in the figure above, so it is still shown.
                OwedInTurn(glance, dues.filter { state.commitmentRow(it.key)?.loanKey !in listed }, { it }, dueTile)
                Tiles(over) { loan -> LoanTile(loan, emptyList(), glance, today, { onOpenLoan(loan) }, actions) }
                // Every one of them has a figure, or their sum says nothing.
                if (running.size > 1) loans?.copy(loans = running)?.aggregateRemainingBalance()?.let { left ->
                    GlanceSumLine(stringResource(R.string.loans_left_in_all), Modifier.testTag("loans-left-in-all"), amount = tileMoney(left))
                }
                loans?.let { FinishedLoansSection(it.finished, actions, finishedExpanded) }
            }
        }
    }
}

/** The section's name with the sum of the cards under it, by the same day as the home page. */
@Composable
private fun OwedHeading(name: Int, group: OwedGroup, glance: MoneyAtAGlance?, today: LocalDate) = GlanceSumLine(
    stringResource(name), Modifier.testTag("owed-${group.name.lowercase()}"),
    label = glance?.owedUntil?.let { AppDigits.display(stringResource(R.string.owed_until_short, dayAndMonth(it))) },
    amount = glance?.takeIf { it.owedUntil != null }?.let { tileMoney(it.owedTotal(group, today)) },
    amountColor = owedColours(group).figure)

/** The cards that make up the section's figure, then a line, then the ones that come after its day. */
@Composable
private fun <T> OwedInTurn(glance: MoneyAtAGlance?, items: List<T>, due: (T) -> CommitmentDue?, tile: @Composable (T) -> Unit) {
    val until = glance?.owedUntil
    val (now, after) = items.partition { item ->
        val asked = due(item)
        until == null || asked != null && (asked.state == DueState.OVERDUE || asked.dueDate?.isAfter(until) == false)
    }
    Tiles(now, tile)
    if (after.isNotEmpty()) {
        until?.let { Quiet(AppDigits.display(stringResource(R.string.owed_after, dayAndMonth(it))), Modifier.testTag("owed-after")) }
        Tiles(after, tile)
    }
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
internal fun CommitmentTile(due: CommitmentDue, row: CommitmentDashboardRow?, onOpen: (() -> Unit)?, menu: (@Composable () -> Unit)?) {
    val shape = dueShape(due)
    val colors = MasroofThemeExtras.extendedColors
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val late = shape.tone == GlanceTone.Late
    val number = due.installmentNumber
    val count = due.installmentCount
    val paymentOf = if (number != null && count != null) stringResource(R.string.owed_payment_of, number, count) else null
    val remark = row?.paymentMatchIssue?.let { stringResource(when (it) {
        CommitmentMatchIssue.AMBIGUOUS_PAYMENT -> R.string.commitment_payment_ambiguous
        CommitmentMatchIssue.MISSING_SOURCE -> R.string.commitment_payment_missing_source
    }) } ?: due.causedBy?.let { stringResource(R.string.home_due_caused_by, it) }
    val end = row?.previousAmount?.let { stringResource(R.string.commitment_price_changed, tileMoney(it).text) }
        ?: due.scheduleRemaining?.takeIf { it.amount.signum() > 0 }?.let { stringResource(R.string.owed_left, tileMoney(it).text) }
    GlanceWideTile(
        mark = markOf(row, due.source),
        amount = tileMoney(due.amount),
        note = shape.meta,
        title = AppDigits.display(due.name).replace("•• ", "••\u00A0"),
        colours = glancePlainColours(if (late) colors.outflow else colors.liability),
        modifier = Modifier.testTag("owed-tile"),
        noteColor = if (late) colors.outflow else if (shape.tone == GlanceTone.Soon) colors.liability else muted,
        start = AppDigits.display(listOfNotNull(due.dueDate?.let { dayAndMonth(it) }, paymentOf).joinToString(" · ")),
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
        start = if (number != null && count != null) AppDigits.display(stringResource(R.string.owed_payment_of, number, count)) else null,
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
    val askedKeys = glance?.owedIn(OwedGroup.LOANS, today).orEmpty().map { it.key }.toSet()
    val asked = dues.filter { it.key in askedKeys }.map { it.amount }
    val first = dues.firstOrNull()
    val late = dues.count { it.state == DueState.OVERDUE }
    val installment = first?.amount ?: loan.latestInstallmentAmount
    val amount = if (loan.end != null) loan.recordedPaid ?: installment else asked.reduceOrNull { a, b -> a + b } ?: installment
    val left = loan.remainingBalance ?: loan.principalLeft
    val payments = loan.remainingBalance?.takeIf { loan.end == null && it.amount.signum() > 0 }?.let { remaining ->
        installment?.takeIf { it.currency == remaining.currency && it.amount.signum() > 0 }
            ?.let { remaining.amount.divide(it.amount, 0, RoundingMode.CEILING).toInt() }
    }
    GlanceWideTile(
        mark = MasroofGlance.bankShortMark(loan.bank.id) ?: bankName,
        amount = amount?.let { tileMoney(it) } ?: AnnotatedString(unavailable),
        note = when {
            loan.end != null -> stringResource(R.string.schedule_done)
            late > 1 -> AppDigits.display(pluralStringResource(R.plurals.loan_late_installments, late, late))
            first != null -> dueShape(first).meta
            else -> stringResource(R.string.home_due_no_date)
        },
        title = AppDigits.display(loan.label()),
        colours = colours,
        modifier = Modifier.testTag("loan-tile"),
        start = first?.dueDate?.let { AppDigits.display(stringResource(R.string.loan_installment_on, dayAndMonth(it))) },
        end = payments?.let { AnnotatedString(AppDigits.display(pluralStringResource(R.plurals.loan_installments_left, it, it))) },
        onClick = onOpen,
        action = actions?.let { offered -> @Composable { ink: Color -> LoanMenu(loan, offered, tint = ink) } },
        middle = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                Text(stringResource(if (loan.remainingBalance == null && loan.principalLeft != null) R.string.loan_principal_left_short else R.string.loan_left_label),
                    style = MasroofGlance.caption, color = colours.inkMuted)
                if (left != null) Text(tileMoney(left), style = MasroofGlance.figure, color = colours.ink, maxLines = 1)
                else Text(unavailable, style = MasroofGlance.captionStrong, color = colours.ink)
            }
        },
    )
}

/** What was paid this period, folded: each opens its own movement when there is one. */
@Composable
private fun PaidSection(paid: List<CommitmentDashboardRow>, startExpanded: Boolean, onOpenCommitment: (CommitmentDashboardRow) -> Unit, onOpenPayment: ((String) -> Unit)?) {
    if (paid.isEmpty()) return
    val total = paid.filter { it.amount.currency == Currency.SAR }.fold(Money.zero(Currency.SAR)) { sum, row -> sum + row.amount }
    FinishedSection(stringResource(R.string.owed_paid_title, paid.size, formatLocalizedMoney(total)), "commitments-paid", startExpanded) {
        paid.forEach { row ->
            val payment = row.paymentTransactionId
            val state = stringResource(if (row.paidOff) R.string.schedule_done else R.string.dashboard_commitments_status_paid)
            Column(Modifier.fillMaxWidth().clickable { if (payment != null && onOpenPayment != null) onOpenPayment(payment) else onOpenCommitment(row) }) {
                FinishedRow(commitmentRowLabel(row), formatLocalizedMoney(row.amount), row.expectedDate ?: LocalDate.now(),
                    note = row.expectedDate?.let { stringResource(R.string.owed_on, state, dayAndMonth(it)) } ?: state)
            }
        }
    }
}
