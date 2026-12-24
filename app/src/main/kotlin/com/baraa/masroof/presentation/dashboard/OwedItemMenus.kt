package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.LocalUndoBar
import com.baraa.masroof.presentation.common.MasroofBottomSheet
import com.baraa.masroof.presentation.common.MasroofFormField
import com.baraa.masroof.presentation.common.MasroofItemMenu
import com.baraa.masroof.presentation.common.MasroofMenuItem
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.settings.parseCommitmentAmount
import java.time.LocalDate

/** The three dots of a loan. A running loan and one that is over offer different things, and only what applies. */
@Composable
internal fun LoanMenu(loan: LoanOverview, actions: OwedItemActions?, modifier: Modifier = Modifier, dueOn: LocalDate? = null,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    if (actions == null) return
    val undo = LocalUndoBar.current
    val balanceSaved = stringResource(R.string.loan_balance_done)
    var writing by rememberSaveable { mutableStateOf(false) }
    if (writing) LoanBalanceSheet(loan, onDismiss = { writing = false }) { amount ->
        writing = false
        undo.apply(balanceSaved) { actions.loanBalance(loan, amount) }
    }
    val paidOff = stringResource(R.string.loan_paid_off_done)
    val installment = stringResource(R.string.loan_installment_done)
    val stopped = stringResource(R.string.owed_stopped_done)
    val reopened = stringResource(R.string.loan_reopened_done)
    val items = if (loan.end != null) listOf(
        MasroofMenuItem(stringResource(R.string.loan_reopen), "menu-reopen") { undo.apply(reopened) { actions.reopenLoan(loan) } },
    ) else buildList {
        add(MasroofMenuItem(stringResource(R.string.loan_paid_off_action), "menu-paid-off") { undo.apply(paidOff) { actions.loanPaidOff(loan) } })
        // The oldest date still unpaid is the one a payment settles.
        (dueOn ?: loan.dues?.filter { !it.markedPaid }?.minOfOrNull { it.on })?.let { due ->
            add(MasroofMenuItem(stringResource(R.string.loan_installment_action), "menu-installment-paid") {
                undo.apply(installment) { actions.loanInstallmentPaid(loan, due) } })
        }
        add(MasroofMenuItem(stringResource(R.string.loan_write_balance), "menu-write-balance") { writing = true })
        add(MasroofMenuItem(stringResource(R.string.owed_stop), "menu-stop") { undo.apply(stopped) { actions.stopLoan(loan) } })
    }
    MasroofItemMenu(loan.label(), items, modifier, tint)
}

@Composable
private fun LoanBalanceSheet(loan: LoanOverview, onDismiss: () -> Unit, onSave: (Money) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val currency = loan.salaryPeriodPayment.currency
    val amount = parseCommitmentAmount(text)?.takeIf { it.signum() > 0 && it.scale() <= Money.SCALE }
    MasroofBottomSheet(title = stringResource(R.string.loan_write_balance), subtitle = stringResource(R.string.loan_write_balance_hint),
        onDismiss = onDismiss, onApply = { amount?.let { onSave(Money.of(it, currency)) } }, canApply = amount != null,
        applyLabel = stringResource(R.string.schedule_save)) {
        MasroofFormField(text, { text = it }, Modifier.testTag("loan-balance-field"), label = { MasroofText(stringResource(R.string.approved_loan_remaining)) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
}

/** The three dots of a row on the commitments page. Card statements and overdrawn accounts have no choices of their own. */
@Composable
internal fun CommitmentRowMenu(row: CommitmentDashboardRow, loan: LoanOverview?, actions: OwedItemActions?, onEdit: () -> Unit) {
    if (actions == null) return
    val undo = LocalUndoBar.current
    val unpaid = row.status != CommitmentPaymentStatus.PAID
    val paidOff = stringResource(R.string.loan_paid_off_done)
    val installment = stringResource(R.string.loan_installment_done)
    val stopped = stringResource(R.string.owed_stopped_done)
    when (row.source) {
        CommitmentDashboardSource.LOAN -> if (loan != null) LoanMenu(loan, actions, dueOn = row.expectedDate.takeIf { unpaid })
        CommitmentDashboardSource.SCHEDULE -> {
            val id = row.scheduleId ?: return
            MasroofItemMenu(row.displayName, buildList {
                if (row.scheduleRemaining?.amount?.signum() == 1) add(MasroofMenuItem(stringResource(R.string.loan_paid_off_action), "menu-paid-off") {
                    undo.apply(paidOff) { actions.schedulePaidOff(id, LocalDate.now()) } })
                row.installmentNumber?.takeIf { unpaid }?.let { number ->
                    add(MasroofMenuItem(stringResource(R.string.loan_installment_action), "menu-installment-paid") {
                        undo.apply(installment) { actions.schedulePaymentPaid(id, number, LocalDate.now()) } })
                }
                if (id.startsWith("manual:")) add(MasroofMenuItem(stringResource(R.string.owed_edit), "menu-edit", onEdit))
                add(MasroofMenuItem(stringResource(R.string.owed_stop), "menu-stop") { undo.apply(stopped) { actions.stopSchedule(id) } })
            })
        }
        CommitmentDashboardSource.USER -> {
            val id = row.userCommitmentId ?: return
            MasroofItemMenu(row.displayName, listOf(
                MasroofMenuItem(stringResource(R.string.owed_edit), "menu-edit", onEdit),
                MasroofMenuItem(stringResource(R.string.owed_stop), "menu-stop") { undo.apply(stopped) { actions.stopCommitment(id) } },
            ))
        }
        CommitmentDashboardSource.CREDIT_CARD, CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> Unit
    }
}
