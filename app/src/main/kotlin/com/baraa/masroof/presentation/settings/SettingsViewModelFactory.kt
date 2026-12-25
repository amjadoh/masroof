package com.baraa.masroof.presentation.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.update.InstallPermissionHelper
fun settingsViewModelFactory(
    container: AppContainer,
    appVersion: String,
    permissionStateProvider: () -> Boolean,
    onRequestInstallPermission: () -> Unit = {},
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        SettingsViewModel(
            messagePatternsWorkflow = container.messagePatternsWorkflow,
            askingPatterns = { container.autoReviewReader.needsYou().askingFormats },
            activeSchedules = { container.paymentScheduleBook.activeCount(java.time.LocalDate.now()) },
            autoReview = container.autoReviewReader,
            olderLedger = { container.olderLedger()?.let { OlderLedgerUi(it.keptAt.atZone(java.time.ZoneId.systemDefault()).toLocalDate(), it.movementsSince) } },
            returnToOldLedger = container::returnToLedgerBeforeCorrection,
            confirmedLoanPaymentsWorkflow = container.confirmedLoanPaymentsWorkflow,
            bankSmsImportWorkflow = container.bankSmsImportWorkflow,
            settingsRegistryWorkflow = container.settingsRegistryWorkflow,
            settingsCommitmentsWorkflow = container.settingsCommitmentsWorkflow,
            appLocaleRepository = container.appLocaleRepository,
            themePreferencesRepository = container.themePreferencesRepository,
            databaseBackupService = container.databaseBackupService,
            refreshReviewQueue = { container.refreshReviewQueue() },
            reconcileOwnershipChange = { change ->
                container.reviewWorkflowService.reconcileOwnershipChange(change)
            },
            reparseStoredEvents = { container.reparseAllStoredEvents() },
            permissionStateProvider = permissionStateProvider,
            appVersion = appVersion,
            appUpdateService = container.appUpdateService,
            updateCheckCoordinator = container.updateCheckCoordinator,
            appLogService = container.appLogService,
            apkInstaller = container.apkInstaller,
            canInstallPackages = {
                InstallPermissionHelper.canInstallPackages(container.applicationContext)
            },
            onRequestInstallPermission = onRequestInstallPermission,
            historicalMerchantRateCorrectionWorkflow = container.historicalMerchantRateCorrectionWorkflow,
            accountBalanceSettingsWorkflow = container.accountBalanceSettingsWorkflow,
        )
    }
}
