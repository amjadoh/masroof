package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.baraa.masroof.presentation.common.MasroofSectionHeader


import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.Bank

@Composable
fun AccountsSummaryRoute(
    viewModel: DashboardViewModel,
    /** Set when a bank tile was tapped: that bank's only account opens directly, several are listed alone. */
    initialBankId: String? = null,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val balanceCheck by viewModel.balanceCheck.collectAsState()
    var selectedAccountKey by rememberSaveable { mutableStateOf<String?>(null) }

    // Kept per visit: a later visit without a bank must not change this one.
    val bankId by rememberSaveable { mutableStateOf(initialBankId) }
    val bankAccounts = state.ownedAccounts.filter { it.bank.id == bankId }
    // Once the bank's list was used, it stays a list, even when taking an account back leaves only one.
    var listed by rememberSaveable { mutableStateOf(false) }
    val selectedAccount = openedAccount(state.ownedAccounts, bankId.takeUnless { listed }, selectedAccountKey)
    val closeAccount = { if (selectedAccountKey != null) selectedAccountKey = null else onBack() }

    BackHandler {
        when {
            selectedAccount != null -> closeAccount()
            else -> onBack()
        }
    }

    when {
        selectedAccount != null -> {
            AccountDetailScreen(
                account = selectedAccount,
                state = state,
                onBack = closeAccount,
                onOpenTransaction = onOpenTransaction,
                balanceCheck = if (viewModel.canCheckBalance) BalanceCheckActions(
                    result = balanceCheck,
                    onCheck = { viewModel.checkBalance(selectedAccount, it) },
                    onAdopt = { viewModel.adoptBankBalance(selectedAccount, it) },
                    onDismiss = viewModel::dismissBalanceCheck,
                ) else null,
                onTakeBackAutoAdded = state.autoAddedAccounts[ownedAccountKey(selectedAccount)]?.let { decisionId ->
                    { viewModel.undoAutoDecision(decisionId) { closeAccount() } }
                },
            )
        }

        else -> {
            AccountsSummaryScreen(
                state = state,
                onBack = onBack,
                onOpenAccount = { account -> listed = true; selectedAccountKey = ownedAccountKey(account) },
                bankId = bankId?.takeIf { bankAccounts.isNotEmpty() },
            )
        }
    }
}

/** The account to show: the one picked from the list, else the only account of the bank whose tile was tapped. */
internal fun openedAccount(accounts: List<OwnedAccountUi>, bankId: String?, pickedKey: String?): OwnedAccountUi? =
    pickedKey?.let { key -> accounts.find { ownedAccountKey(it) == key } } ?: accounts.filter { it.bank.id == bankId }.singleOrNull()

internal fun ownedAccountKey(account: OwnedAccountUi): String =
    "${account.bank.id}:${account.maskedNumber}"

@Composable
fun AccountsSummaryScreen(
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenAccount: (OwnedAccountUi) -> Unit,
    /** Lists this bank's accounts alone, without the totals of all banks. */
    bankId: String? = null,
) {
    val shown = if (bankId == null) state.ownedAccounts else state.ownedAccounts.filter { it.bank.id == bankId }
    DashboardSummaryScaffold(
        title = shown.firstOrNull()?.takeIf { bankId != null }?.let { com.baraa.masroof.presentation.settings.settingsBankLabel(it.bank) }
            ?: stringResource(R.string.dashboard_accounts_summary_screen_title),
        state = state,
        onBack = onBack,
        columns = true,
    ) {
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
        // The figure that was tapped on the home page: all the cash, or one bank's.
        (if (bankId == null) state.glance?.cashTotal else state.glance?.banks?.firstOrNull { it.bank.id == bankId }?.total)?.let { cash ->
            com.baraa.masroof.ui.glance.GlanceSumLine(stringResource(R.string.home_cash_title), Modifier.testTag("accounts-cash"), amount = tileMoney(cash))
        }
        MasroofSectionHeader(title = stringResource(R.string.reference_followed_accounts))

        val hierarchy = state.bankHierarchy
        when {
            shown.isEmpty() -> {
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
                        resolveOwnedAccountUi(shown, bank, maskedNumber)?.let { account ->
                            AccountFace(account, ownedAccountKey(account) in state.autoAddedAccounts, { onOpenAccount(account) }, Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            else -> {
                shown.forEach { account ->
                    AccountFace(account, ownedAccountKey(account) in state.autoAddedAccounts, { onOpenAccount(account) }, Modifier.fillMaxWidth())
                }
            }
        }
        }
        // The accounts first; what they add up to and their days come after.
        if (bankId == null) com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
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
        }
    }
}

private fun resolveOwnedAccountUi(
    ownedAccounts: List<OwnedAccountUi>,
    bank: Bank,
    maskedNumber: String,
): OwnedAccountUi? = ownedAccounts.find { it.bank == bank && it.maskedNumber == maskedNumber }

/** The small mark on an account the app added by itself, from a transfer carrying the owner's own name. */
@Composable
internal fun AutoAddedBadge(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    com.baraa.masroof.presentation.common.MasroofBadge(stringResource(R.string.auto_review_added_automatically),
        com.baraa.masroof.presentation.common.MasroofCardAccent.Account, modifier.testTag("account-auto-added"))
}
