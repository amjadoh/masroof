package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.baraa.masroof.application.commitment.PaymentScheduleOrigin
import com.baraa.masroof.presentation.common.MasroofBadge
import com.baraa.masroof.presentation.common.MasroofButton
import com.baraa.masroof.presentation.common.MasroofCardAccent
import com.baraa.masroof.presentation.common.MasroofTextButton
import com.baraa.masroof.ui.glance.GlanceDue
import com.baraa.masroof.ui.glance.GlanceDueTimeline
import com.baraa.masroof.ui.glance.GlanceStatPair
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.baraa.masroof.MasroofApplication
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.PaymentScheduleBook
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.application.commitment.ScheduledPaymentState
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.MasroofBottomSheet
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofDetailRow
import com.baraa.masroof.presentation.common.MasroofFormField
import com.baraa.masroof.presentation.common.MasroofHintBox
import com.baraa.masroof.presentation.common.MasroofManagementAction
import com.baraa.masroof.presentation.common.MasroofSelect
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.ui.theme.MasroofSpacing
import java.time.LocalDate

/**
 * Payment schedules on the commitments screen: the ones read from Tamara and Tabby, and the ones typed in for a
 * financing whose bank sends no messages (amount, first date, number of payments, the account it is taken from).
 */
@Composable
internal fun SettingsPaymentSchedulesSection(accounts: List<ManagedAccountUi>) {
    val book = (LocalContext.current.applicationContext as? MasroofApplication)?.container?.paymentScheduleBook ?: return
    PaymentSchedulesSection(book, accounts, LocalDate.now())
}

@Composable
private fun PaymentSchedulesSection(book: PaymentScheduleBook, accounts: List<ManagedAccountUi>, today: LocalDate) {
    var version by remember { mutableIntStateOf(0) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val states by produceState(emptyList<ScheduledPaymentState>(), version) {
        value = runCatching { book.states(today) }
            .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }
    }
    val periodStart = com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(today).startDate
    val finished by produceState(emptyList<com.baraa.masroof.application.commitment.FinishedSchedule>(), version) {
        value = runCatching { book.finished(today, before = periodStart) }
            .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it else emptyList() }
    }
    if (adding) AddScheduleSheet(accounts, today, onDismiss = { adding = false }) { name, amount, firstDue, count, accountKey ->
        book.addManual(name, amount, firstDue, count, accountKey)
        adding = false
        version++
    }
    // What ended before this period is in the archive below, not among what is still to pay.
    val over = finished.mapTo(hashSetOf()) { it.schedule.id }
    PaymentSchedulesCards(states.filter { it.schedule.id !in over }, today, onAdd = { adding = true },
        onMarkPaid = { scheduleId, number -> book.markPaid(scheduleId, number, today); version++ },
        onDelete = { scheduleId -> book.delete(scheduleId); version++ })
    FinishedSchedulesSection(finished)
}

@Composable
internal fun FinishedSchedulesSection(finished: List<com.baraa.masroof.application.commitment.FinishedSchedule>, startExpanded: Boolean = false) {
    if (finished.isEmpty()) return
    com.baraa.masroof.presentation.dashboard.FinishedSection(stringResource(R.string.schedules_finished_title, finished.size), "schedules-finished", startExpanded) {
        finished.forEach { com.baraa.masroof.presentation.dashboard.FinishedRow(it.schedule.name, formatLocalizedMoney(it.paid), it.endedOn) }
    }
}

/**
 * The schedules as cards in the home's own shapes: a bar of the payments made, what is left beside the next payment,
 * and that payment on the dues timeline (dashed while it is only expected, coral once its date passed with no debit).
 * Draws what it is given; the route above reads and writes the book.
 */
@Composable
internal fun PaymentSchedulesCards(states: List<ScheduledPaymentState>, today: LocalDate, onAdd: () -> Unit,
    onMarkPaid: (String, Int) -> Unit, onDelete: (String) -> Unit) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    deleting?.let { id ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { deleting = null },
            title = { MasroofText(stringResource(R.string.schedule_delete_title)) },
            text = { MasroofText(stringResource(R.string.schedule_delete_body)) },
            confirmButton = { MasroofTextButton({ deleting = null; onDelete(id) }) { MasroofText(stringResource(R.string.reference_delete)) } },
            dismissButton = { MasroofTextButton({ deleting = null }) { MasroofText(stringResource(R.string.settings_cancel)) } })
    }
    MasroofCard(Modifier.testTag("schedules-card")) {
        MasroofText(stringResource(R.string.schedules_title), style = MaterialTheme.typography.titleMedium)
        MasroofHintBox(stringResource(R.string.schedules_hint))
        MasroofManagementAction(stringResource(R.string.schedules_add), onAdd, Modifier.testTag("schedule-add"))
    }
    states.groupBy { it.schedule.id }.values.forEach { payments ->
        val schedule = payments.first().schedule
        val unpaid = payments.filterNot { it.paid }.sortedBy { it.payment.dueDate }
        val next = unpaid.firstOrNull()
        val paidCount = payments.size - unpaid.size
        val extended = MasroofThemeExtras.extendedColors
        MasroofCard(Modifier.testTag("schedule-${schedule.id}")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                MasroofText(AppDigits.display(schedule.name), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                MasroofBadge(stringResource(when (schedule.origin) {
                    PaymentScheduleOrigin.MANUAL -> R.string.schedule_origin_manual
                    PaymentScheduleOrigin.TAMARA -> R.string.schedule_origin_tamara
                    PaymentScheduleOrigin.TABBY -> R.string.schedule_origin_tabby
                }), MasroofCardAccent.Account)
            }
            // One segment per payment when they fit; a long financing gets one bar by share.
            Row(Modifier.fillMaxWidth().height(MasroofGlance.splitBarHeight).clearAndSetSemantics { },
                horizontalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
                val shape = RoundedCornerShape(MasroofGlance.splitBarRadius)
                if (payments.size <= MAX_SEGMENTS) repeat(payments.size) { index ->
                    Box(Modifier.weight(1f).height(MasroofGlance.splitBarHeight)
                        .background(if (index < paidCount) MasroofGlance.flowIn() else MaterialTheme.colorScheme.surfaceContainer, shape))
                } else {
                    if (paidCount > 0) Box(Modifier.weight(paidCount.toFloat()).height(MasroofGlance.splitBarHeight).background(MasroofGlance.flowIn(), shape))
                    if (unpaid.isNotEmpty()) Box(Modifier.weight(unpaid.size.toFloat()).height(MasroofGlance.splitBarHeight)
                        .background(MaterialTheme.colorScheme.surfaceContainer, shape))
                }
            }
            MasroofText(AppDigits.display(stringResource(R.string.schedule_progress, paidCount, payments.size)),
                style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (next == null) {
                MasroofBadge(stringResource(R.string.schedule_done), MasroofCardAccent.Inflow)
            } else {
                val late = next.payment.dueDate.isBefore(today)
                val days = java.time.temporal.ChronoUnit.DAYS.between(today, next.payment.dueDate)
                GlanceStatPair(stringResource(R.string.schedule_remaining), AppDigits.display(formatLocalizedMoney(payments.first().remaining)),
                    stringResource(if (late) R.string.schedule_late else R.string.schedule_next), AppDigits.display(formatLocalizedMoney(next.amount)))
                HorizontalDivider(color = extended.cardBorder)
                GlanceDueTimeline(listOf(GlanceDue(
                    key = "schedule:${schedule.id}#${next.payment.number}",
                    day = next.payment.dueDate.dayOfMonth.toString(),
                    month = AppDigits.display(formatLocalizedTransactionDate(next.payment.dueDate, "MMM")),
                    title = AppDigits.display(stringResource(R.string.schedule_payment_of, next.payment.number, payments.size)),
                    meta = AppDigits.display(com.baraa.masroof.presentation.dashboard.dueCountdown(days)),
                    state = stringResource(if (schedule.confirmed) R.string.data_state_confirmed else R.string.data_state_expected),
                    confirmed = schedule.confirmed,
                    amount = AppDigits.display(formatLocalizedMoney(next.amount)),
                    tone = when { late -> GlanceTone.Late; days <= SOON_DAYS -> GlanceTone.Soon; else -> GlanceTone.Calm },
                    canOpen = false,
                )))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
                // Only a payment whose date has come can be said to be taken.
                if (next != null && !next.payment.dueDate.isAfter(today)) {
                    MasroofButton(onClick = { onMarkPaid(schedule.id, next.payment.number) }, modifier = Modifier.testTag("schedule-mark-paid")) {
                        MasroofText(stringResource(R.string.schedule_mark_paid))
                    }
                }
                MasroofManagementAction(stringResource(R.string.reference_delete), { deleting = schedule.id }, danger = true)
            }
        }
    }
}

private const val MAX_SEGMENTS = 12
private const val SOON_DAYS = 3L

@Composable
private fun AddScheduleSheet(accounts: List<ManagedAccountUi>, today: LocalDate, onDismiss: () -> Unit,
    onSave: (String, Money, LocalDate, Int, String?) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var amountText by rememberSaveable { mutableStateOf("") }
    var countText by rememberSaveable { mutableStateOf("") }
    var firstDueDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    var accountIndex by rememberSaveable { mutableIntStateOf(0) }
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    val firstDue = LocalDate.ofEpochDay(firstDueDay)
    val amount = parseCommitmentAmount(amountText)?.takeIf { it.signum() > 0 && it.scale() <= Money.SCALE }
    val count = com.baraa.masroof.application.analytics.normalizeAnalysisNumber(countText).toIntOrNull()
        ?.takeIf { it in 1..PaymentSchedules.MAX_PAYMENTS }
    val none = stringResource(R.string.schedule_account_none)
    val choices = listOf(none) + accounts.map { "${settingsBankLabel(it.bank)} ••${it.maskedNumber.takeLast(4)}" }
    if (pickingDate) CommitmentDatePickerDialog(firstDue, { pickingDate = false }) { firstDueDay = it.toEpochDay() }
    MasroofBottomSheet(
        title = stringResource(R.string.schedules_add), onDismiss = onDismiss,
        onApply = {
            if (amount != null && count != null) onSave(name, Money.of(amount, Currency.SAR), firstDue, count,
                accounts.getOrNull(accountIndex - 1)?.let { "${it.bank.id}:${it.maskedNumber}" })
        },
        canApply = name.isNotBlank() && amount != null && count != null,
        applyLabel = stringResource(R.string.schedule_save),
    ) {
        MasroofFormField(name, { name = it }, label = { MasroofText(stringResource(R.string.schedule_name)) }, singleLine = true)
        MasroofFormField(amountText, { amountText = it }, label = { MasroofText(stringResource(R.string.schedule_amount)) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        MasroofFormField(countText, { countText = it }, label = { MasroofText(stringResource(R.string.schedule_count)) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        MasroofDetailRow(stringResource(R.string.schedule_first_date), formatLocalizedTransactionDate(firstDue, "d MMM yyyy"))
        MasroofManagementAction(stringResource(R.string.schedule_pick_date), { pickingDate = true })
        MasroofSelect(choices.getOrElse(accountIndex) { none }, choices, { accountIndex = it }, label = stringResource(R.string.schedule_account))
    }
}
