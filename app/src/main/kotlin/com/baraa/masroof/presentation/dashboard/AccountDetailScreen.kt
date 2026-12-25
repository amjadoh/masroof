package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.application.settings.BalanceCheckResult
import java.math.BigDecimal

/** The account page's balance check, bound to one account by the route. */
class BalanceCheckActions(
    val result: BalanceCheckResult?,
    val onCheck: (BigDecimal) -> Unit,
    val onAdopt: (BigDecimal) -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
fun AccountDetailScreen(
    account: OwnedAccountUi,
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    balanceCheck: BalanceCheckActions? = null,
    /** Set when the app added this account by itself: takes that decision back. */
    onTakeBackAutoAdded: (() -> Unit)? = null,
) {
    val summary = account.periodSummary
    val accountTransactions = DashboardSummaryTransactionFilter.forAccount(
        transactions = state.allTransactions,
        bank = account.bank,
        maskedNumber = account.maskedNumber,
        involvementByTransactionId = state.transactionAccountInvolvement,
    )
    val title = account.displayLabel()

    DashboardSummaryScaffold(
        title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_account_detail_title),
        state = state,
        onBack = onBack,
    ) {
        AccountFace(account, autoAdded = false, onClick = null, modifier = androidx.compose.ui.Modifier.fillMaxWidth())
        if (onTakeBackAutoAdded != null) {
            com.baraa.masroof.presentation.common.MasroofCard(androidx.compose.ui.Modifier.testTag("account-auto-added-card")) {
                AutoAddedBadge()
                com.baraa.masroof.presentation.common.MasroofText(
                    androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.account_auto_added_why),
                    style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant)
                com.baraa.masroof.presentation.common.MasroofOutlinedButton(onClick = onTakeBackAutoAdded,
                    modifier = androidx.compose.ui.Modifier.testTag("account-auto-added-undo")) {
                    com.baraa.masroof.presentation.common.MasroofText(androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.account_auto_added_undo))
                }
            }
        }
        if (summary != null) {
            AccountPeriodSummaryCard(
                summary = summary,
                title = title,
                trend = state.spendingTrends?.byAccount?.get("${account.bank.id}:${account.maskedNumber}"),
                chartKey = "account:${account.bank.id}:${account.maskedNumber}",
                balance = account.balance,
                bankId = account.bank.id,
                canSetBalance = balanceCheck != null,
            )
        }

        if (balanceCheck != null) {
            var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
            com.baraa.masroof.presentation.common.MasroofOutlinedButton(
                onClick = { open = true },
                modifier = androidx.compose.ui.Modifier.fillMaxWidth().testTag("account-balance-check"),
            ) { com.baraa.masroof.presentation.common.MasroofText(androidx.compose.ui.res.stringResource(
                if (account.balance == null) com.baraa.masroof.R.string.balance_set_action else com.baraa.masroof.R.string.balance_check_action)) }
            if (open) {
                AccountBalanceCheckDialog(
                    accountLabel = title,
                    result = balanceCheck.result,
                    onCheck = balanceCheck.onCheck,
                    onAdoptBankBalance = { balanceCheck.onAdopt(it); open = false },
                    onDismiss = { balanceCheck.onDismiss(); open = false },
                )
            }
        }

        DashboardSummaryTransactionsSection(
            transactions = accountTransactions,
            onOpenTransaction = onOpenTransaction,
            ownedCards = state.ownedCards,
            title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_account_movements),
        )
    }
}
