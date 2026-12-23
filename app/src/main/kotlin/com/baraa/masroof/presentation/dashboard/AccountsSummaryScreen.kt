package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.baraa.masroof.presentation.common.MasroofSectionHeader


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.cashPosition
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.theme.MasroofThemeExtras

@Composable
fun AccountsSummaryRoute(
    viewModel: DashboardViewModel,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val balanceCheck by viewModel.balanceCheck.collectAsState()
    var selectedAccountKey by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedAccount = selectedAccountKey?.let { key ->
        state.ownedAccounts.find { ownedAccountKey(it) == key }
    }

    BackHandler {
        when {
            selectedAccount != null -> selectedAccountKey = null
            else -> onBack()
        }
    }

    when {
        selectedAccount != null -> {
            AccountDetailScreen(
                account = selectedAccount,
                state = state,
                onBack = { selectedAccountKey = null },
                onOpenTransaction = onOpenTransaction,
                balanceCheck = if (viewModel.canCheckBalance) BalanceCheckActions(
                    result = balanceCheck,
                    onCheck = { viewModel.checkBalance(selectedAccount, it) },
                    onAdopt = { viewModel.adoptBankBalance(selectedAccount, it) },
                    onDismiss = viewModel::dismissBalanceCheck,
                ) else null,
                onTakeBackAutoAdded = state.autoAddedAccounts[ownedAccountKey(selectedAccount)]?.let { decisionId ->
                    { viewModel.undoAutoDecision(decisionId) { selectedAccountKey = null } }
                },
            )
        }

        else -> {
            AccountsSummaryScreen(
                state = state,
                onBack = onBack,
                onOpenAccount = { account -> selectedAccountKey = ownedAccountKey(account) },
            )
        }
    }
}

private fun ownedAccountKey(account: OwnedAccountUi): String =
    "${account.bank.id}:${account.maskedNumber}"

@Composable
fun AccountsSummaryScreen(
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenAccount: (OwnedAccountUi) -> Unit,
) {
    DashboardSummaryScaffold(
        title = stringResource(R.string.dashboard_accounts_summary_screen_title),
        state = state,
        onBack = onBack,
        columns = true,
    ) {
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
        DashboardSummaryHeroCard(
            spec = accountsSummaryHeroSpec(
                fleet = resolveDashboardAccountsFleet(
                    ownedAccounts = state.ownedAccounts,
                    fleet = state.accountsFleet,
                ),
            ),
        )

        SpendingTrendSection(state.spendingTrends?.accounts, stringResource(R.string.approved_accounts_daily),
            explanation = stringResource(R.string.reference_accounts_scope), role = com.baraa.masroof.ui.theme.MasroofHeroRole.Account, chartKey = "accounts")
        }
        com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
        MasroofSectionHeader(title = stringResource(R.string.reference_followed_accounts))

        val hierarchy = state.bankHierarchy
        when {
            state.ownedAccounts.isEmpty() -> {
                Text(
                    stringResource(R.string.dashboard_accounts_summary_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            hierarchy != null && hierarchy.hasContent -> {
                hierarchy.banks.forEach { bankTree ->
                    val accounts = (bankTree.savingsAccounts + bankTree.walletAccounts)
                        .map { it.bank to it.maskedNumber } +
                        bankTree.currentAccounts.map { it.bank to it.maskedNumber }
                    accounts.forEach { (bank, maskedNumber) ->
                        resolveOwnedAccountUi(state.ownedAccounts, bank, maskedNumber)?.let { account ->
                            AccountsSummaryAccountCard(
                                account = account,
                                onlyAccountInBank = state.ownedAccounts.count { it.bank == account.bank } == 1,
                        autoAdded = ownedAccountKey(account) in state.autoAddedAccounts,
                                onClick = { onOpenAccount(account) },
                            )
                        }
                    }
                }
            }

            else -> {
                state.ownedAccounts.forEach { account ->
                    AccountsSummaryAccountCard(
                        account = account,
                        onlyAccountInBank = state.ownedAccounts.count { it.bank == account.bank } == 1,
                        autoAdded = ownedAccountKey(account) in state.autoAddedAccounts,
                        onClick = { onOpenAccount(account) },
                    )
                }
            }
        }
        }
        }
    }
}

private fun resolveOwnedAccountUi(
    ownedAccounts: List<OwnedAccountUi>,
    bank: Bank,
    maskedNumber: String,
): OwnedAccountUi? = ownedAccounts.find { it.bank == bank && it.maskedNumber == maskedNumber }

@Composable
private fun AccountsSummaryAccountCard(account: OwnedAccountUi, onlyAccountInBank: Boolean, autoAdded: Boolean, onClick: () -> Unit) {
    val movement = account.periodSummary?.cashPosition()
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val balance = account.balance
    val guidance = stringResource(R.string.dashboard_account_remaining_calculated_hint)
    EntitySummaryCard(account.summaryTitle(onlyAccountInBank), "",
        MasroofIcons.moneyMovement, MasroofThemeExtras.extendedColors.account, onClick = onClick,
        guidance = guidance, actionLabel = stringResource(R.string.reference_account_details),
        bankLabel = com.baraa.masroof.presentation.settings.settingsBankLabel(account.bank) + " • " +
            com.baraa.masroof.application.locale.AppDigits.display(DashboardRegistryLabels.accountLast4(account.maskedNumber)),
        bankColor = com.baraa.masroof.ui.theme.MasroofGlance.bankMark(account.bank.id)) {
        if (autoAdded) AutoAddedBadge()
        com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.dashboard_account_balance_title),
            balance?.let { formatLocalizedMoney(it.balance) } ?: stringResource(R.string.dashboard_account_balance_unset), dense = true)
        com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.dashboard_remaining_title), movement?.remaining?.let { formatLocalizedMoney(it) } ?: unavailable, dense = true)
        com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.dashboard_total_inflow), movement?.inflow?.let { formatLocalizedMoney(it) } ?: unavailable, dense = true)
        com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.dashboard_total_spent), movement?.outflow?.let { formatLocalizedMoney(it) } ?: unavailable, dense = true)
    }
}

/** The small mark on an account the app added by itself, from a transfer carrying the owner's own name. */
@Composable
internal fun AutoAddedBadge(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    com.baraa.masroof.presentation.common.MasroofBadge(stringResource(R.string.auto_review_added_automatically),
        com.baraa.masroof.presentation.common.MasroofCardAccent.Account, modifier.testTag("account-auto-added"))
}
