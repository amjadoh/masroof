package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.layout.Arrangement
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
    if (adding) AddScheduleSheet(accounts, today, onDismiss = { adding = false }) { name, amount, firstDue, count, accountKey ->
        book.addManual(name, amount, firstDue, count, accountKey)
        adding = false
        version++
    }
    MasroofCard {
        MasroofText(stringResource(R.string.schedules_title), style = MaterialTheme.typography.titleMedium)
        MasroofHintBox(stringResource(R.string.schedules_hint))
        MasroofManagementAction(stringResource(R.string.schedules_add), { adding = true })
    }
    states.groupBy { it.schedule.id }.values.forEach { payments ->
        val schedule = payments.first().schedule
        val unpaid = payments.filterNot { it.paid }.sortedBy { it.payment.dueDate }
        val next = unpaid.firstOrNull()
        MasroofCard {
            MasroofText(schedule.name, style = MaterialTheme.typography.titleMedium)
            MasroofText(AppDigits.display(stringResource(R.string.schedule_progress, payments.size - unpaid.size, payments.size)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MasroofDetailRow(stringResource(R.string.schedule_remaining), formatLocalizedMoney(payments.first().remaining))
            if (next == null) MasroofText(stringResource(R.string.schedule_done), style = MaterialTheme.typography.bodySmall)
            else MasroofDetailRow(
                stringResource(if (next.payment.dueDate.isBefore(today)) R.string.schedule_late else R.string.schedule_next),
                formatLocalizedMoney(next.amount) + " · " + formatLocalizedTransactionDate(next.payment.dueDate, "d MMM yyyy") +
                    if (schedule.confirmed) "" else " · " + stringResource(R.string.schedule_expected))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
                // Only a payment whose date has come can be said to be taken.
                if (next != null && !next.payment.dueDate.isAfter(today)) {
                    MasroofManagementAction(stringResource(R.string.schedule_mark_paid), {
                        book.markPaid(schedule.id, next.payment.number, today)
                        version++
                    })
                }
                MasroofManagementAction(stringResource(R.string.reference_delete), {
                    book.delete(schedule.id)
                    version++
                }, danger = true)
            }
        }
    }
}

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
