package com.baraa.masroof

import com.baraa.masroof.presentation.navigation.AnalyticsNavigation

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.baraa.masroof.presentation.startup.rememberStartupMaintenanceOutcome
import com.baraa.masroof.presentation.security.hideFromRecents
import com.baraa.masroof.presentation.startup.StartupBlockedScreen
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import androidx.core.content.ContextCompat
import com.baraa.masroof.application.backup.BackupPackageFormat
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.application.theme.ThemeMode
import com.baraa.masroof.application.update.InstallPermissionHelper
import com.baraa.masroof.presentation.navigation.MasroofRoot
import com.baraa.masroof.presentation.dashboard.DashboardViewModel
import com.baraa.masroof.presentation.dashboard.dashboardViewModelFactory
import com.baraa.masroof.presentation.onboarding.OnboardingPermissionPolicy
import com.baraa.masroof.presentation.onboarding.OnboardingViewModel
import com.baraa.masroof.presentation.onboarding.onboardingViewModelFactory
import com.baraa.masroof.presentation.notification.NotificationCenterViewModel
import com.baraa.masroof.presentation.notification.notificationCenterViewModelFactory
import com.baraa.masroof.presentation.review.ReviewViewModel
import com.baraa.masroof.presentation.review.reviewViewModelFactory
import com.baraa.masroof.presentation.settings.BackupPage
import com.baraa.masroof.presentation.settings.SettingsDataBackupScreen
import com.baraa.masroof.presentation.settings.SettingsViewModel
import com.baraa.masroof.presentation.settings.settingsViewModelFactory
import com.baraa.masroof.presentation.statement.StatementUploadViewModel
import com.baraa.masroof.presentation.statement.picked
import com.baraa.masroof.presentation.statement.statementUploadViewModelFactory
import com.baraa.masroof.ui.theme.MasroofTheme
import com.baraa.masroof.presentation.locale.AppLocaleContext
import kotlinx.coroutines.launch

/**
 * Launcher: P10 onboarding until complete, then P11 monthly dashboard.
 */
class MainActivity : FragmentActivity() {
    private val container by lazy { (application as MasroofApplication).container }
    private val appLock by lazy {
        com.baraa.masroof.presentation.security.AppLockController(
            preferences = container.appLockPreferencesRepository,
            canAuthenticate = ::canUseAppLock,
            authenticate = ::authenticateUser,
        )
    }
    private var startupFinancialReady: Boolean = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("lab_analysis_alert")?.let { AnalyticsNavigation.open(it) }
        intent.getStringExtra(com.baraa.masroof.application.credit.CommitmentPaymentAlerts.EXTRA_PAGE)?.let { com.baraa.masroof.presentation.navigation.PaymentNavigation.open(it) }
        sharedStatements = statementsIn(intent)
    }

    /** Statements another app shared, until the ledger is ready and the lock is open. */
    private var sharedStatements by mutableStateOf<List<Uri>>(emptyList())

    /** Only content another app lent us; a path to a file of ours or of the phone is not taken. */
    private fun statementsIn(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }.filter { it.scheme == android.content.ContentResolver.SCHEME_CONTENT && it.authority?.substringAfterLast('@')?.startsWith(packageName) != true }.take(MAX_SHARED)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(
            AppLocaleContext.wrap(newBase, AppLocaleContext.readStoredLanguageTag(newBase)),
        )
    }

    private val onboardingViewModel: OnboardingViewModel by viewModels {
        onboardingViewModelFactory(
            container = container,
            onboardingPreferencesRepository = container.onboardingPreferencesRepository,
            permissionStateProvider = { hasSmsPermissions() },
        )
    }

    private val dashboardViewModel: DashboardViewModel by viewModels {
        dashboardViewModelFactory(
            container = container,
            permissionStateProvider = { hasSmsPermissions() },
        )
    }

    private val reviewViewModel: ReviewViewModel by viewModels {
        reviewViewModelFactory(container = container)
    }

    private val settingsViewModel: SettingsViewModel by viewModels {
        settingsViewModelFactory(
            container = container,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            permissionStateProvider = { hasSmsPermissions() },
            onRequestInstallPermission = {
                startActivity(InstallPermissionHelper.buildManageUnknownSourcesIntent(this))
            },
        )
    }

    private val statementUploadViewModel: StatementUploadViewModel by viewModels {
        statementUploadViewModelFactory(container.statementUploads, learn = container::learnFromStatement, drift = { container.balanceDrift.find() }, figures = container::figuresNow)
    }

    private val cardCompanionViewModel: com.baraa.masroof.presentation.dashboard.CardCompanionViewModel by viewModels {
        com.baraa.masroof.presentation.dashboard.cardCompanionViewModelFactory(container.cardCompanionWorkflow)
    }

    private val notificationCenterViewModel: NotificationCenterViewModel by viewModels {
        notificationCenterViewModelFactory(
            container = container,
            permissionStateProvider = { hasSmsPermissions() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.baraa.masroof.ui.components.MasroofAmountPrivacy.hidden = container.appLockPreferencesRepository.isAmountsHidden()
        // A recreated activity (rotation, language) gets the same launch intent again; the alert was already opened.
        if (savedInstanceState == null) intent?.getStringExtra("lab_analysis_alert")?.let { AnalyticsNavigation.open(it) }
        if (savedInstanceState == null) intent?.getStringExtra(com.baraa.masroof.application.credit.CommitmentPaymentAlerts.EXTRA_PAGE)?.let { com.baraa.masroof.presentation.navigation.PaymentNavigation.open(it) }
        if (savedInstanceState == null) intent?.let { sharedStatements = statementsIn(it) }
        if (intent.getBooleanExtra(com.baraa.masroof.application.backup.DatabaseBackupService.EXTRA_RESTORE_FAILED, false)) {
            intent.removeExtra(com.baraa.masroof.application.backup.DatabaseBackupService.EXTRA_RESTORE_FAILED)
            android.widget.Toast.makeText(this, R.string.settings_import_failed, android.widget.Toast.LENGTH_LONG).show()
        }
        setContent {
            androidx.compose.runtime.LaunchedEffect(appLock.enabled) { hideFromRecents(appLock.enabled) }
            var startupOutcome by rememberStartupMaintenanceOutcome(container::awaitStartupMaintenance) { outcome ->
                startupFinancialReady = outcome == StartupMaintenanceOutcome.READY
                if (startupFinancialReady) container.scheduleMissedSmsCatchUp()
            }
            var startupRetrying by remember { mutableStateOf(false) }
            var startupRestoreOpen by remember { mutableStateOf(false) }
            val startupScope = rememberCoroutineScope()
            if (startupOutcome != StartupMaintenanceOutcome.READY) {
                MasroofTheme(darkTheme = isSystemInDarkTheme()) {
                    MasroofScreenBackground(modifier = Modifier.fillMaxSize()) {
                        if (startupOutcome == null || startupRetrying) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        } else if (startupRestoreOpen) {
                            // Restore replaces the database and restarts; this page shows no financial data.
                            val blockedSettingsState by settingsViewModel.uiState.collectAsState()
                            val blockedImportLauncher = rememberLauncherForActivityResult(
                                contract = ActivityResultContracts.OpenDocument(),
                            ) { uri: Uri? -> if (uri != null) settingsViewModel.offerImport(uri) }
                            SettingsDataBackupScreen(
                                state = blockedSettingsState,
                                onBack = { startupRestoreOpen = false },
                                onReparseStored = {},
                                onExportPassphraseChange = {},
                                onImportPassphraseChange = settingsViewModel::onImportPassphraseChange,
                                onRequestExport = {},
                                onRequestImport = { blockedImportLauncher.launch(arrayOf("*/*")) },
                                onConfirmPendingImport = settingsViewModel::confirmPendingImport,
                                onCancelPendingImport = settingsViewModel::cancelPendingImport,
                                onClearBackupMessage = settingsViewModel::clearBackupMessage,
                                onRequestFxRateCorrection = {},
                                onConfirmFxRateCorrection = {},
                                onDismissFxRateCorrection = {},
                                page = BackupPage.Restore,
                                onVerifyPendingImport = settingsViewModel::verifyPendingImport,
                            )
                        } else {
                            StartupBlockedScreen(
                                onRetry = {
                                    startupRetrying = true
                                    startupScope.launch {
                                        startupOutcome = container.retryStartupMaintenance()
                                        startupFinancialReady =
                                            startupOutcome == StartupMaintenanceOutcome.READY
                                        if (startupFinancialReady) container.scheduleMissedSmsCatchUp()
                                        startupRetrying = false
                                    }
                                },
                                onRestoreBackup = { startupRestoreOpen = true },
                            )
                        }
                    }
                }
                return@setContent
            }
            androidx.compose.runtime.LaunchedEffect(sharedStatements, appLock.locked) {
                if (sharedStatements.isEmpty() || appLock.locked) return@LaunchedEffect
                statementUploadViewModel.receive(sharedStatements.picked(contentResolver, shared = true))
                sharedStatements = emptyList()
            }
            val settingsState by settingsViewModel.uiState.collectAsState()
            val themeMode = settingsState.themeMode
            val darkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            MasroofTheme(darkTheme = darkTheme) {
                MasroofScreenBackground(modifier = Modifier.fillMaxSize(), edgeToEdge = true) {
                    val permissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions(),
                    ) { _ ->
                        val granted = hasSmsPermissions()
                        onboardingViewModel.onPermissionResult(granted)
                        settingsViewModel.refreshSmsPermissionState()
                        if (container.onboardingPreferencesRepository.isOnboardingCompleted()) {
                            dashboardViewModel.refresh()
                        }
                    }

                    val exportLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument(BackupPackageFormat.MIME_TYPE),
                    ) { uri: Uri? ->
                        if (uri != null) {
                            settingsViewModel.exportBackup(uri)
                        } else {
                            settingsViewModel.abandonPreparedExport()
                        }
                    }

                    val importLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument(),
                    ) { uri: Uri? ->
                        if (uri != null) {
                            settingsViewModel.offerImport(uri)
                        }
                    }

                    val onboardingImportLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument(),
                    ) { uri: Uri? ->
                        if (uri != null) {
                            onboardingViewModel.restoreBackup(uri)
                        }
                    }

                    val openSettings = {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null),
                            ),
                        )
                    }

                    val logExportLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument("text/plain"),
                    ) { uri: Uri? ->
                        if (uri != null) {
                            settingsViewModel.exportLogs(uri)
                        }
                    }

                    androidx.compose.runtime.CompositionLocalProvider(
                        com.baraa.masroof.presentation.security.LocalAppLockController provides appLock,
                        com.baraa.masroof.presentation.dashboard.LocalCardCompanionViewModel provides cardCompanionViewModel,
                        com.baraa.masroof.presentation.common.LocalAmountPrivacyToggle provides { hidden ->
                            com.baraa.masroof.ui.components.MasroofAmountPrivacy.hidden = hidden
                            container.appLockPreferencesRepository.setAmountsHidden(hidden)
                            // Some rows carry amount labels prepared by ViewModels; rebuild them in the new mode.
                            dashboardViewModel.refresh()
                            reviewViewModel.refresh()
                        },
                    ) {
                    com.baraa.masroof.presentation.common.UndoBarHost { MasroofRoot(
                        onboardingViewModel = onboardingViewModel,
                        dashboardViewModel = dashboardViewModel,
                        reviewViewModel = reviewViewModel,
                        settingsViewModel = settingsViewModel,
                        statementUploadViewModel = statementUploadViewModel,
                        notificationCenterViewModel = notificationCenterViewModel,
                        onRequestPermissions = {
                            permissionLauncher.launch(OnboardingPermissionPolicy.REQUIRED_SMS_PERMISSIONS)
                        },
                        onOpenAppSettings = openSettings,
                        onLocaleChanged = {
                            dashboardViewModel.refresh()
                            reviewViewModel.refresh()
                            settingsViewModel.refresh()
                            recreate()
                        },
                        onRequestExport = {
                            if (settingsViewModel.prepareExport()) {
                                val name = BackupPackageFormat.defaultExportFileName(System.currentTimeMillis())
                                exportLauncher.launch(name)
                            }
                        },
                        onRequestImport = {
                            importLauncher.launch(arrayOf("*/*"))
                        },
                        onRequestExportLogs = {
                            val name = container.appLogService.exportFileName()
                            logExportLauncher.launch(name)
                        },
                        onRequestRestoreBackup = {
                            onboardingImportLauncher.launch(arrayOf("*/*"))
                        },
                    ) }
                    }
                    if (appLock.locked) {
                        com.baraa.masroof.presentation.security.AppLockOverlay(appLock)
                    }
                }
            }
        }
    }


    override fun onStart() {
        super.onStart()
        container.retryHistoryCorrection()
        appLock.onForeground(System.currentTimeMillis())
    }

    override fun onStop() {
        appLock.onBackground(System.currentTimeMillis())
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        onboardingViewModel.reloadFromCurrentState()
        settingsViewModel.retryInstallAfterPermissionGranted()
        settingsViewModel.refreshSmsPermissionState()
        if (startupFinancialReady &&
            container.onboardingPreferencesRepository.isOnboardingCompleted()
        ) {
            dashboardViewModel.onAppResumed()
            reviewViewModel.refresh()
            settingsViewModel.checkForUpdatesIfStale(silent = true)
        }
    }

    private fun canUseAppLock(): Boolean =
        BiometricManager.from(this).canAuthenticate(APP_LOCK_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    private fun authenticateUser(onResult: (Boolean) -> Unit) {
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onResult(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onResult(false)
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.app_lock_prompt_title))
            .setAllowedAuthenticators(APP_LOCK_AUTHENTICATORS)
            .build()
        prompt.authenticate(info)
    }

    private fun hasSmsPermissions(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val MAX_SHARED: Int = 50
        const val APP_LOCK_AUTHENTICATORS: Int =
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }
}
