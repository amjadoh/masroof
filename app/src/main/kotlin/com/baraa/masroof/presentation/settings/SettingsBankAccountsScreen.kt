
package com.baraa.masroof.presentation.settings

import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.common.MasroofTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.AccountType
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.AccountOwnershipInlinePrompt
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBankAccountsScreen(
    bank: Bank,
    state: SettingsUiState,
    onBack: () -> Unit,
    onConfirmOwned: (ManagedAccountUi) -> Unit,
    onMarkExternal: (ManagedAccountUi) -> Unit,
    onRequestStopTracking: (ManagedAccountUi) -> Unit,
    onResumeTracking: (ManagedAccountUi) -> Unit,
    onDismissStopConfirm: () -> Unit,
    onConfirmStopTracking: () -> Unit,
    onRenameAccount: (ManagedAccountUi) -> Unit,
    onDismissRenameAccount: () -> Unit,
    onSaveAccountName: (String) -> Unit,
    onPickAccountType: (ManagedAccountUi) -> Unit,
    onDismissAccountType: () -> Unit,
    onSelectAccountType: (com.baraa.masroof.domain.model.AccountType) -> Unit,
    deleteActions: RegistryDeleteActions,
    onOpenBank: (() -> Unit)? = null,
    onAddManual: (() -> Unit)? = null,
    onViewExternalSpending: (ManagedAccountUi) -> Unit = {},
    balanceActions: AccountBalanceActions? = null,
) {
    var referenceTab by rememberSaveable { mutableStateOf("followed") }

    val unregisteredAccounts = state.unregisteredAccounts.filter { it.bank == bank }
    val followedAccounts = state.followedAccounts.filter { it.bank == bank }
    val stoppedAccounts = state.stoppedAccounts.filter { it.bank == bank }
    val bankTree = state.bankTree(bank.id)

    state.stopConfirmAccountTarget?.let { target ->
        SettingsStopConfirmDialog(
            title = stringResource(R.string.settings_stop_account_confirm_title),
            body = stringResource(R.string.settings_stop_account_confirm_body, target.maskedNumber),
            updating = state.updating,
            onDismiss = onDismissStopConfirm,
            onConfirm = onConfirmStopTracking,
        )
    }
    SettingsDeleteDialogHost(state, deleteActions) { (it as? StopTrackingTarget.Account)?.account?.let { account -> registryLabel(account) } }
    SettingsRenameAccountDialog(
        target = state.renameAccountTarget,
        updating = state.updating,
        onDismiss = onDismissRenameAccount,
        onSave = onSaveAccountName,
    )
    SettingsAccountTypeDialog(
        target = state.accountTypeTarget,
        updating = state.updating,
        onDismiss = onDismissAccountType,
        onSelect = onSelectAccountType,
    )
    balanceActions?.let { SettingsAccountBalanceDialog(state.balanceEditor, it) }

    MasroofSecondaryScaffold(
        title = stringResource(R.string.reference_manage_accounts),
        onBack = onBack,
        backContentDescription = stringResource(R.string.settings_back),
    ) { contentModifier ->
        Column(
            modifier = contentModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(SettingsSpacing.sectionGap),
        ) {
            onAddManual?.let { action -> com.baraa.masroof.presentation.common.MasroofOutlinedButton(action,
                enabled = !state.updating, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_add_account_manual))
            } }
            SettingsScreenHeader(
                bank = bank,
                hint = stringResource(R.string.settings_accounts_hint),
                onOpenBank = onOpenBank,
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap), verticalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap)) {
                listOf("followed" to R.string.reference_followed, "unconfirmed" to R.string.reference_unconfirmed,
                    "stopped" to R.string.reference_stopped).forEach { (key, label) ->
                    com.baraa.masroof.presentation.common.MasroofChoice(stringResource(label), referenceTab == key, { referenceTab = key })
                }
            }


            if (followedAccounts.isEmpty() && unregisteredAccounts.isEmpty() && stoppedAccounts.isEmpty()) {
                Text(
                    stringResource(R.string.settings_accounts_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (when (referenceTab) { "followed" -> followedAccounts; "unconfirmed" -> unregisteredAccounts; else -> stoppedAccounts }.isEmpty()) {
                Text(stringResource(R.string.settings_nothing_here), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (referenceTab == "unconfirmed" && unregisteredAccounts.isNotEmpty()) {
                SettingsGroupTitle(stringResource(R.string.reference_unconfirmed))
                unregisteredAccounts.forEach { account ->
                    SettingsRegistryItemCard(
                        icon = MasroofIcons.externalIn,
                        bank = account.bank,
                        title = registryLabel(account),
                        showBankLabel = false,
                        footer = {
                            AccountOwnershipInlinePrompt(
                                enabled = !state.updating,
                                onConfirmOwned = { onConfirmOwned(account) },
                                onMarkExternal = { onMarkExternal(account) },
                            )
                            SettingsDeleteAction({ deleteActions.onRequest(StopTrackingTarget.Account(account)) }, !state.updating,
                                Modifier.padding(top = MasroofSpacing.cardInnerGap))
                        },
                    )
                }
            }

            if (referenceTab == "followed" && followedAccounts.isNotEmpty()) {

                if (bankTree != null) {
                    bankTree.currentAccountNodes.forEach { node ->
                        SettingsRegistryAccountRow(
                            account = node.account,
                            debitCards = node.debitCards,
                            updating = state.updating,
                            onRequestStopTracking = onRequestStopTracking,
                            onRenameAccount = onRenameAccount,
                            onPickAccountType = onPickAccountType,
                            onSetBalance = balanceActions?.onOpen,
                            onRequestDelete = { deleteActions.onRequest(StopTrackingTarget.Account(it)) },
                        )
                    }
                    bankTree.savingsAccounts.forEach { account ->
                        SettingsRegistryAccountRow(
                            account = account,
                            updating = state.updating,
                            onRequestStopTracking = onRequestStopTracking,
                            onRenameAccount = onRenameAccount,
                            onPickAccountType = onPickAccountType,
                            onSetBalance = balanceActions?.onOpen,
                            onRequestDelete = { deleteActions.onRequest(StopTrackingTarget.Account(it)) },
                        )
                    }
                    bankTree.walletAccounts.forEach { account ->
                        SettingsRegistryAccountRow(
                            account = account,
                            updating = state.updating,
                            onRequestStopTracking = onRequestStopTracking,
                            onRenameAccount = onRenameAccount,
                            onPickAccountType = onPickAccountType,
                            onSetBalance = balanceActions?.onOpen,
                            onRequestDelete = { deleteActions.onRequest(StopTrackingTarget.Account(it)) },
                        )
                    }
                } else {
                    followedAccounts.forEach { account ->
                        SettingsRegistryAccountRow(
                            account = account,
                            updating = state.updating,
                            onRequestStopTracking = onRequestStopTracking,
                            onRenameAccount = onRenameAccount,
                            onPickAccountType = onPickAccountType,
                            onSetBalance = balanceActions?.onOpen,
                            onRequestDelete = { deleteActions.onRequest(StopTrackingTarget.Account(it)) },
                        )
                    }
                }
            }

            if (referenceTab == "stopped" && stoppedAccounts.isNotEmpty()) {
                SettingsGroupTitle(stringResource(R.string.reference_stopped))
                stoppedAccounts.forEach { account ->
                    SettingsRegistryItemCard(
                        icon = MasroofIcons.externalIn,
                        bank = account.bank,
                        title = registryLabel(account),
                        showBankLabel = false,
                        footer = {
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap),
                                verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap),
                            ) {
                                com.baraa.masroof.presentation.common.MasroofManagementAction(
                                    stringResource(R.string.settings_action_rename), { onRenameAccount(account) }, enabled = !state.updating,
                                )
                                com.baraa.masroof.presentation.common.MasroofManagementAction(
                                    stringResource(R.string.settings_external_spending), { onViewExternalSpending(account) }, enabled = !state.updating,
                                )
                            }
                        },
                        endAction = {
                            com.baraa.masroof.presentation.common.MasroofManagementAction(
                                label = stringResource(R.string.settings_external_account_is_mine),
                                onClick = { onResumeTracking(account) },
                                enabled = !state.updating,
                            )
                            androidx.compose.foundation.layout.Spacer(Modifier.width(com.baraa.masroof.ui.theme.MasroofSpacing.smallGap))
                            SettingsDeleteAction({ deleteActions.onRequest(StopTrackingTarget.Account(account)) }, !state.updating)
                        },
                    )
                }
            }

            state.error?.let {
                Text(
                    stringResource(R.string.settings_accounts_update_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
internal fun SettingsRegistryAccountRow(
    account: ManagedAccountUi,
    debitCards: List<ManagedCardUi> = emptyList(),
    updating: Boolean,
    onRequestStopTracking: (ManagedAccountUi) -> Unit,
    onRenameAccount: (ManagedAccountUi) -> Unit,
    onPickAccountType: (ManagedAccountUi) -> Unit,
    onRequestDelete: (ManagedAccountUi) -> Unit,
    onSetBalance: ((ManagedAccountUi) -> Unit)? = null,
) {
    SettingsRegistryItemCard(MasroofIcons.moneyMovement, account.bank, registryLabel(account), showBankLabel = false,
        footer = {
            Text(accountTypeLabel(account.accountType), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = MasroofSpacing.sectionGap))
            debitCards.forEach { debit -> Text(stringResource(R.string.dashboard_account_linked_mada_label, registryLabel(debit)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = MasroofSpacing.sectionGap), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
                com.baraa.masroof.presentation.common.MasroofManagementAction(stringResource(R.string.settings_action_rename), { onRenameAccount(account) }, enabled = !updating)
                com.baraa.masroof.presentation.common.MasroofManagementAction(stringResource(R.string.settings_account_type_title), { onPickAccountType(account) }, enabled = !updating)
                onSetBalance?.let { open -> com.baraa.masroof.presentation.common.MasroofManagementAction(stringResource(R.string.settings_account_balance_action), { open(account) }, enabled = !updating) }
                com.baraa.masroof.presentation.common.MasroofManagementAction(stringResource(R.string.reference_stop_tracking), { onRequestStopTracking(account) }, enabled = !updating, warning = true)
                SettingsDeleteAction({ onRequestDelete(account) }, !updating)
            }
        })
}
