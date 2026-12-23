package com.baraa.masroof.presentation.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.debug.DesignCatalogScreen
import com.baraa.masroof.presentation.navigation.SettingsDestination
import com.baraa.masroof.presentation.navigation.SettingsLaunchRequest
import com.baraa.masroof.presentation.navigation.decodeSettingsDestination
import com.baraa.masroof.presentation.navigation.encode
import com.baraa.masroof.presentation.navigation.popSettingsStack
import com.baraa.masroof.presentation.navigation.pushSettingsDestination
import com.baraa.masroof.presentation.navigation.replaceSettingsStack
import com.baraa.masroof.presentation.navigation.replaceSettingsTop
import com.baraa.masroof.presentation.navigation.resolvePendingDestination
import com.baraa.masroof.presentation.statement.StatementUploadRoute
import com.baraa.masroof.presentation.statement.StatementUploadViewModel

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    statementUploadViewModel: StatementUploadViewModel,
    reviewRequiredCount: Int,
    onBack: () -> Unit,
    onOpenReview: () -> Unit,
    pendingLaunch: SettingsLaunchRequest? = null,
    onPendingLaunchConsumed: () -> Unit = {},
    onLocaleChanged: () -> Unit,
    onRequestExport: () -> Unit,
    onRequestImport: () -> Unit,
    onRequestExportLogs: () -> Unit,
    onRequestSmsPermission: () -> Unit = {},
    onOpenAppSettings: () -> Unit = {},
    onOpenReviewExample: (String) -> Unit = { onOpenReview() },
    onShowGuideAgain: () -> Unit = {},
    onOpenAccounts: (() -> Unit)? = null,
) {
    LaunchedEffect(Unit) {
        viewModel.refresh()
    }
    val state by viewModel.uiState.collectAsState()
    SettingsExternalSpendingSheet(state, viewModel::closeExternalSpending)
    SettingsLoanPaymentSheet(state, viewModel::closeLoanPayment, viewModel::previewLoanPayment,
        viewModel::confirmLoanPayment, viewModel::resetLoanPaymentPreview)
    val deleteActions = remember(viewModel) {
        RegistryDeleteActions(viewModel::requestDelete, viewModel::dismissDelete, viewModel::confirmDelete, viewModel::stopTrackingInsteadOfDelete)
    }
    var manualBankId by rememberSaveable { mutableStateOf<String?>(null) }
    var manualCard by rememberSaveable { mutableStateOf(false) }
    var destinationStack by rememberSaveable {
        mutableStateOf(listOf(SettingsDestination.Hub.encode()))
    }
    val destination = decodeSettingsDestination(
        destinationStack.lastOrNull() ?: SettingsDestination.Hub.encode(),
    )

    fun navigateTo(next: SettingsDestination) {
        destinationStack = pushSettingsDestination(destinationStack, next)
    }

    fun popOrExit() {
        if (state.importingSms) return
        val popped = popSettingsStack(destinationStack)
        if (popped == null) {
            onBack()
        } else {
            destinationStack = popped
        }
    }

    fun openAt(next: SettingsDestination) {
        destinationStack = replaceSettingsStack(next)
    }

    LaunchedEffect(pendingLaunch, state.loading, state.bankSummaries) {
        val launch = pendingLaunch ?: return@LaunchedEffect
        if (launch.destination.needsBankSummaries() && state.loading) return@LaunchedEffect
        openAt(resolvePendingDestination(launch.destination))
        onPendingLaunchConsumed()
    }

    val oldLedger by viewModel.oldLedger.collectAsState()
    LaunchedEffect(destination) {
        if (destination == SettingsDestination.Banks || destination is SettingsDestination.BankHub || destination == SettingsDestination.About) viewModel.refresh()
        if (destination == SettingsDestination.About || destination == SettingsDestination.Logs) {
            viewModel.refreshLogs()
        }
        if (destination == SettingsDestination.DataBackup) {
            viewModel.loadOldLedger()
            viewModel.refreshHistoricalMerchantRateCorrections()
        }
    }

    BackHandler {
        popOrExit()
    }

    val logEntries by viewModel.logEntries.collectAsState()
    val logErrorCount = logEntries.count { it.level == com.baraa.masroof.application.logging.AppLogLevel.ERROR }

    CompositionLocalProvider(LocalSettingsBankNames provides state.bankCatalog?.banks.orEmpty().mapNotNull { bank ->
        bank.displayName?.let { bank.bankId to it }
    }.toMap()) {
    when (val current = destination) {
        SettingsDestination.Hub -> SettingsHubScreen(
            state = state,
            onBack = { popOrExit() },
            onOpenBanks = { navigateTo(SettingsDestination.Banks) },
            onOpenCommitments = { navigateTo(SettingsDestination.MyCommitments) },
            onOpenApp = { navigateTo(SettingsDestination.App) },
            onOpenDataBackup = { navigateTo(SettingsDestination.DataBackup) },
            onOpenAbout = { navigateTo(SettingsDestination.About) },
            onOpenLearning = { navigateTo(SettingsDestination.MessageLearning) },
            onOpenPendingApprovals = { navigateTo(SettingsDestination.PendingApprovals) },
            onOpenUpdates = { navigateTo(SettingsDestination.Updates) },
            onOpenStatement = { navigateTo(SettingsDestination.StatementReconciliation) },
            onOpenPurchaseLimit = { com.baraa.masroof.presentation.navigation.AnalyticsNavigation.open("settings") },
            onOpenSendExpenses = { navigateTo(SettingsDestination.SendExpenses) },
            onOpenLogs = { navigateTo(SettingsDestination.Logs) },
            onOpenDecisions = { navigateTo(SettingsDestination.AutoDecisions) },
            onShowGuide = onShowGuideAgain,
            onSelectTheme = viewModel::setThemeMode,
            onSelectLanguage = { tag -> viewModel.setLanguageTag(tag, onLocaleChanged) },
        )

        SettingsDestination.PendingApprovals -> com.baraa.masroof.presentation.patterns.PendingApprovalsScreen(
            items = com.baraa.masroof.presentation.patterns.PendingApprovals.items(state.bankCatalog, state.askingPatterns),
            onBack = { popOrExit() },
            onOpenBank = { bankId -> navigateTo(SettingsDestination.MessagePatterns(bankId)) },
        )

        SettingsDestination.SendExpenses -> MasroofSecondaryScaffold(
            title = stringResource(R.string.settings_send_expenses_title),
            onBack = { popOrExit() },
            backContentDescription = stringResource(R.string.settings_back),
        ) { contentModifier ->
            Column(contentModifier.fillMaxSize().verticalScroll(rememberScrollState())) { SettingsFinanceSyncCard() }
        }

        SettingsDestination.MyAccounts -> SettingsRegistryCategoryScreen(
            category = SettingsRegistryCategory.Accounts,
            state = state,
            onBack = { popOrExit() },
            onOpenBank = { summary ->
                navigateTo(SettingsDestination.BankAccounts(summary.bank.id))
            },
            onAddSilentBank = { manualBankId = it; manualCard = false },
        )

        SettingsDestination.MyCards -> SettingsRegistryCategoryScreen(
            category = SettingsRegistryCategory.Cards,
            state = state,
            onBack = { popOrExit() },
            onOpenBank = { summary ->
                navigateTo(SettingsDestination.BankCards(summary.bank.id))
            },
        )

        SettingsDestination.MyLoans -> SettingsRegistryCategoryScreen(
            category = SettingsRegistryCategory.Loans,
            state = state,
            onBack = { popOrExit() },
            onOpenBank = { summary ->
                navigateTo(SettingsDestination.BankLoans(summary.bank.id))
            },
        )

        SettingsDestination.MyCommitments -> SettingsCommitmentsScreen(
            state = state,
            onBack = { popOrExit() },
            onOpenCommitment = { commitment ->
                navigateTo(SettingsDestination.CommitmentDetail(commitment.id))
            },
            onOpenCommitmentById = { commitmentId ->
                navigateTo(SettingsDestination.CommitmentDetail(commitmentId))
            },
            onListTabChange = viewModel::setCommitmentsListTab,
            onToggle = { viewModel.toggleCommitmentActive(it.id) },
            onDelete = { viewModel.deleteCommitment(it.id) },
            schedules = { SettingsPaymentSchedulesSection(state.followedAccounts) },
        )

        is SettingsDestination.CommitmentDetail -> {
            val commitment = viewModel.commitmentById(current.commitmentId)
            when {
                commitment != null -> SettingsCommitmentEditorScreen(
                    commitment = commitment,
                    saving = state.savingCommitment,
                    onBack = { popOrExit() },
                    onSave = { draft ->
                        viewModel.saveCommitment(current.commitmentId, draft)
                    },
                    onToggleActive = {
                        viewModel.toggleCommitmentActive(current.commitmentId)
                    },
                    onDelete = {
                        viewModel.deleteCommitment(current.commitmentId) { popOrExit() }
                    },
                )

                state.loading -> SettingsCommitmentsLoadingScreen(onBack = { popOrExit() })

                state.commitmentsLoaded -> {
                    LaunchedEffect(current.commitmentId) {
                        destinationStack = replaceSettingsTop(destinationStack, SettingsDestination.MyCommitments)
                    }
                    SettingsCommitmentsLoadingScreen(onBack = { popOrExit() })
                }

                else -> SettingsCommitmentsLoadingScreen(onBack = { popOrExit() })
            }
        }

        SettingsDestination.Banks -> SettingsBanksScreen(state, { popOrExit() },
            onOpenBank = { navigateTo(SettingsDestination.BankHub(it)) },
            onAddBank = { navigateTo(SettingsDestination.BankEditor()) },
            onImport = { viewModel.clearScopedSmsImportResult(); navigateTo(SettingsDestination.SmsImport()) })

        is SettingsDestination.BankEditor -> {
            val catalog = state.bankCatalog
            val workflow = viewModel.messagePatternsWorkflow
            if (catalog != null && workflow != null) SettingsBankEditorScreen(catalog, current.bankId, workflow,
                onBack = { popOrExit() }, onSaved = { id ->
                    viewModel.refresh()
                    destinationStack = replaceSettingsTop(destinationStack, SettingsDestination.BankHub(id))
                })
            else SettingsBankHubLoadingScreen(Bank(current.bankId ?: Bank.UNKNOWN.id), { popOrExit() },
                failed = !state.loading, onRetry = viewModel::refresh)
        }
        is SettingsDestination.SmsImport -> SettingsSmsImportScreen(state, current.bankId,
            onBack = { popOrExit() }, onImport = viewModel::importSelectedBankSms,
            onClearResult = viewModel::clearScopedSmsImportResult, onRequestPermission = onRequestSmsPermission,
            onRetry = viewModel::refresh,
            onOpenAppSettings = onOpenAppSettings, onOpenBank = {
                destinationStack = replaceSettingsTop(destinationStack, SettingsDestination.BankHub(it))
            }, onOpenPatterns = { destinationStack = replaceSettingsTop(destinationStack, SettingsDestination.MessagePatterns(it)) })

        is SettingsDestination.BankHub -> {
            val bank = Bank(current.bankId)
            val summary = state.bankSummary(current.bankId)
            val patternsWorkflow = viewModel.messagePatternsWorkflow
            var referenceLinks by remember(current.bankId) {
                mutableStateOf(emptyList<com.baraa.masroof.application.patterns.ReferenceLinkSuggestion>())
            }
            var referenceLinkPass by remember(current.bankId) { mutableStateOf(0) }
            val linkScope = androidx.compose.runtime.rememberCoroutineScope()
            LaunchedEffect(current.bankId, referenceLinkPass) {
                referenceLinks = try {
                    patternsWorkflow?.referenceLinkSuggestions(current.bankId).orEmpty()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }
            when {
                summary != null -> SettingsBankScreen(
                    bank = bank,
                    summary = summary,
                    onBack = { popOrExit() },
                    onOpenAccounts = { navigateTo(SettingsDestination.BankAccounts(current.bankId)) },
                    onOpenCards = { navigateTo(SettingsDestination.BankCards(current.bankId)) },
                    onOpenLoans = { navigateTo(SettingsDestination.BankLoans(current.bankId)) },
                    onOpenPatterns = { navigateTo(SettingsDestination.MessagePatterns(current.bankId)) },
                    definition = state.bankCatalog?.banks?.find { it.bankId == current.bankId },
                    onImport = { viewModel.clearScopedSmsImportResult(); navigateTo(SettingsDestination.SmsImport(current.bankId)) },
                    onStatement = { navigateTo(SettingsDestination.BankStatement(current.bankId)) },
                    onEditBank = { navigateTo(SettingsDestination.BankEditor(current.bankId)) },
                    referenceLinks = referenceLinks,
                    onLinkReference = { link ->
                        linkScope.launch {
                            try {
                                patternsWorkflow?.linkReference(current.bankId, link)
                                // Messages already stored read again with the new link.
                                viewModel.reparseStoredMessages()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                            }
                            referenceLinkPass++
                        }
                    },
                )

                state.loading -> SettingsBankHubLoadingScreen(
                    bank = bank,
                    onBack = { popOrExit() },
                )

                else -> {
                    LaunchedEffect(current.bankId) {
                        destinationStack = replaceSettingsTop(
                            destinationStack,
                            SettingsDestination.Banks,
                        )
                    }
                    SettingsBankHubLoadingScreen(
                        bank = bank,
                        onBack = { popOrExit() },
                    )
                }
            }
        }

        is SettingsDestination.BankAccounts -> SettingsBankAccountsScreen(
            bank = Bank(current.bankId),
            state = state,
            onBack = { popOrExit() },
            onOpenBank = { navigateTo(SettingsDestination.BankHub(current.bankId)) },
            onAddManual = { manualBankId = current.bankId; manualCard = false },
            onConfirmOwned = viewModel::confirmAccountOwned,
            onMarkExternal = viewModel::markAccountExternal,
            onRequestStopTracking = viewModel::requestStopAccountTracking,
            onResumeTracking = viewModel::resumeAccountTracking,
            onDismissStopConfirm = viewModel::dismissStopConfirm,
            onConfirmStopTracking = viewModel::confirmStopAccountTracking,
            deleteActions = deleteActions,
            onRenameAccount = viewModel::openRenameAccount,
            onDismissRenameAccount = viewModel::dismissRenameAccount,
            onSaveAccountName = viewModel::saveAccountDisplayName,
            onPickAccountType = viewModel::openAccountTypePicker,
            onDismissAccountType = viewModel::dismissAccountTypePicker,
            onSelectAccountType = viewModel::setAccountTypeFromPicker,
            onViewExternalSpending = viewModel::openExternalSpending,
            balanceActions = AccountBalanceActions(viewModel::openAccountBalance, viewModel::dismissAccountBalance,
                viewModel::saveAccountBalance, viewModel::adoptStatedAccountBalance, viewModel::clearAccountBalance),
        )

        is SettingsDestination.BankCards -> SettingsBankCardsScreen(
            bank = Bank(current.bankId),
            state = state,
            onBack = { popOrExit() },
            onOpenBank = { navigateTo(SettingsDestination.BankHub(current.bankId)) },
            onAddManual = { manualBankId = current.bankId; manualCard = true },
            onConfirmOwned = viewModel::confirmCardOwned,
            onMarkExternal = viewModel::markCardExternal,
            onRequestStopTracking = viewModel::requestStopTracking,
            onResumeTracking = viewModel::resumeTracking,
            onDismissStopConfirm = viewModel::dismissStopConfirm,
            onConfirmStopTracking = viewModel::confirmStopTracking,
            deleteActions = deleteActions,
            onRenameCard = viewModel::openRenameCard,
            onDismissRenameCard = viewModel::dismissRenameCard,
            onSaveCardName = viewModel::saveCardDisplayName,
            onPickCardNetwork = viewModel::openCardNetworkPicker,
            onDismissCardNetwork = viewModel::dismissCardNetworkPicker,
            onSaveCardSetup = viewModel::saveCardSetup,
        )

        is SettingsDestination.BankLoans -> SettingsBankLoansScreen(
            bank = Bank(current.bankId),
            state = state,
            onBack = { popOrExit() },
            onDefineLoanPayment = viewModel::openLoanPayment,
            onOpenBank = { navigateTo(SettingsDestination.BankHub(current.bankId)) },
            onConfirmOwned = viewModel::confirmLoanOwned,
            onMarkExternal = viewModel::markLoanExternal,
            onRequestStopTracking = viewModel::requestStopLoanTracking,
            onResumeTracking = viewModel::resumeLoanTracking,
            onDismissStopConfirm = viewModel::dismissStopConfirm,
            onConfirmStopTracking = viewModel::confirmStopLoanTracking,
            deleteActions = deleteActions,
        )

        SettingsDestination.App -> SettingsAppScreen(
            languageTag = state.languageTag,
            themeMode = state.themeMode,
            onBack = { popOrExit() },
            onSelectLanguage = { tag ->
                viewModel.setLanguageTag(tag, onLocaleChanged)
            },
            onSelectTheme = viewModel::setThemeMode,
        )

        // The statement itself says whose it is, so it is the same page from Settings and from a bank's page.
        SettingsDestination.StatementReconciliation, is SettingsDestination.BankStatement -> StatementUploadRoute(statementUploadViewModel, onBack = { popOrExit() })

        SettingsDestination.DataBackup, SettingsDestination.ExportBackup, SettingsDestination.RestoreBackup, SettingsDestination.DataTools -> SettingsDataBackupScreen(
            state = state,
            onBack = { popOrExit() },
            page = when (current) {
                SettingsDestination.ExportBackup -> BackupPage.Export
                SettingsDestination.RestoreBackup -> BackupPage.Restore
                SettingsDestination.DataTools -> BackupPage.Tools
                else -> BackupPage.Hub
            },
            onOpenPage = { page -> navigateTo(when (page) {
                BackupPage.Export -> SettingsDestination.ExportBackup
                BackupPage.Restore -> SettingsDestination.RestoreBackup
                BackupPage.Tools -> SettingsDestination.DataTools
                BackupPage.Hub -> SettingsDestination.DataBackup
            }) },
            onReparseStored = viewModel::reparseStoredMessages,
            onExportPassphraseChange = viewModel::onExportPassphraseChange,
            onImportPassphraseChange = viewModel::onImportPassphraseChange,
            onRequestExport = onRequestExport,
            onRequestImport = onRequestImport,
            onConfirmPendingImport = viewModel::confirmPendingImport,
            onVerifyPendingImport = viewModel::verifyPendingImport,
            onCancelPendingImport = viewModel::cancelPendingImport,
            onClearBackupMessage = viewModel::clearBackupMessage,
            onRequestFxRateCorrection = viewModel::requestHistoricalMerchantRateCorrection,
            onConfirmFxRateCorrection = viewModel::confirmHistoricalMerchantRateCorrections,
            onDismissFxRateCorrection = viewModel::dismissHistoricalMerchantRateCorrection,
            onOpenStatement = { navigateTo(SettingsDestination.StatementReconciliation) },
            oldLedger = oldLedger,
            onReturnToOldLedger = viewModel::returnToOldLedger,
        )

        SettingsDestination.About -> SettingsAboutScreen(
            appVersion = state.appVersion,
            onShowGuideAgain = onShowGuideAgain,
            bankCatalog = state.bankCatalog,
            onOpenBanks = { navigateTo(SettingsDestination.Banks) },
            isNightlyBuild = state.isNightlyBuild,
            updateChannel = state.updateChannel,
            githubTokenConfigured = state.githubTokenConfigured,
            updateState = state.updateState,
            updateMessage = state.updateMessage,
            logErrorCount = logErrorCount,
            onBack = { popOrExit() },
            onOpenLogs = { navigateTo(SettingsDestination.Logs) },
            onOpenUpdates = { navigateTo(SettingsDestination.Updates) },
            onOpenDesignCatalog = { navigateTo(SettingsDestination.DesignCatalog) },
            onSaveGithubToken = viewModel::saveGithubToken,
            onClearGithubToken = viewModel::clearGithubToken,
            onSelectUpdateChannel = viewModel::setUpdateChannel,
            onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
            onDownloadUpdate = viewModel::downloadUpdate,
            onInstallUpdate = viewModel::installPendingUpdate,
            onClearUpdateMessage = viewModel::clearUpdateMessage,
        )

        SettingsDestination.Updates -> SettingsUpdatesScreen(
            appVersion = state.appVersion,
            updateChannel = state.updateChannel, githubTokenConfigured = state.githubTokenConfigured,
            updateState = state.updateState, updateMessage = state.updateMessage,
            onBack = { popOrExit() }, onSelectUpdateChannel = viewModel::setUpdateChannel,
            onSaveGithubToken = viewModel::saveGithubToken, onClearGithubToken = viewModel::clearGithubToken,
            onCheckForUpdates = { viewModel.checkForUpdates(silent = false) },
            onDownloadUpdate = viewModel::downloadUpdate, onInstallUpdate = viewModel::installPendingUpdate,
            onClearUpdateMessage = viewModel::clearUpdateMessage)

        SettingsDestination.AutoDecisions -> AutoDecisionsRoute(viewModel, onBack = { popOrExit() })

        SettingsDestination.Logs -> SettingsLogsScreen(
            viewModel = viewModel,
            onBack = { popOrExit() },
            onRequestExport = onRequestExportLogs,
        )

        is SettingsDestination.MessagePatterns -> viewModel.messagePatternsWorkflow?.let { workflow ->
            if (current.bankId == null) SettingsBanksScreen(state, { popOrExit() },
                { navigateTo(SettingsDestination.MessagePatterns(it)) }, title = stringResource(R.string.settings_bank_teaching))
            else com.baraa.masroof.presentation.patterns.MessagePatternsScreen(workflow, current.bankId,
                onOpenReview = onOpenReviewExample, onBack = { popOrExit() },
                onImportBank = { navigateTo(SettingsDestination.SmsImport(it)) }, onOpenAccounts = onOpenAccounts)
        }
        SettingsDestination.MessageLearning -> com.baraa.masroof.presentation.analytics.MessageLearningSettingsScreen(
            onBack = { popOrExit() }, onOpenExample = onOpenReviewExample,
            onOpenPatterns = { navigateTo(SettingsDestination.MessagePatterns()) })
        SettingsDestination.DesignCatalog -> DesignCatalogScreen(
            onBack = { popOrExit() },
        )

    }
    manualBankId?.let { bankId -> SettingsManualRegistrySheet(bankId, manualCard, state,
        onDismiss = { if (!state.updating) manualBankId = null },
        onSaveAccount = { last4, name -> viewModel.addManualAccount(bankId, last4, name) { manualBankId = null } },
        onSaveExternalAccount = { last4, name -> viewModel.addManualAccount(bankId, last4, name, owned = false) { manualBankId = null } },
        onSaveCard = { last4, name, configuration -> viewModel.addManualCard(bankId, last4, name, configuration) { manualBankId = null } }) }
    }
}

private fun SettingsDestination.needsBankSummaries(): Boolean =
    when (this) {
        SettingsDestination.MyAccounts,
        SettingsDestination.MyCards,
        SettingsDestination.MyLoans,
        SettingsDestination.Banks,
        is SettingsDestination.BankAccounts,
        is SettingsDestination.BankCards,
        is SettingsDestination.BankLoans,
        is SettingsDestination.BankHub,
        -> true

        else -> false
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsBankHubLoadingScreen(
    bank: Bank,
    onBack: () -> Unit,
    failed: Boolean = false,
    onRetry: () -> Unit = {},
) {
    MasroofSecondaryScaffold(
        title = settingsBankLabel(bank),
        onBack = onBack,
        backContentDescription = stringResource(R.string.settings_back),
    ) { contentModifier ->
        Column(
            modifier = contentModifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (failed) {
                Text(stringResource(R.string.settings_update_failed), color = MaterialTheme.colorScheme.error)
                com.baraa.masroof.presentation.common.MasroofOutlinedButton(onRetry) { Text(stringResource(R.string.dashboard_retry)) }
            } else CircularProgressIndicator()
        }
    }
}
