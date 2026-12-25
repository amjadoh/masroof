package com.baraa.masroof.presentation.navigation

import androidx.compose.foundation.layout.width
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.presentation.common.MasroofAppBar
import com.baraa.masroof.presentation.common.ReviewNotificationIconButton
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.ui.components.coachMarkTarget

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.application.notification.NotificationAction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.dashboard.AccountsSummaryRoute
import com.baraa.masroof.presentation.dashboard.CardOwnershipKey
import com.baraa.masroof.presentation.dashboard.CardsSummaryRoute
import com.baraa.masroof.presentation.dashboard.DashboardRoute
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.dashboard.DashboardViewModel
import com.baraa.masroof.presentation.dashboard.LoanOwnershipKey
import com.baraa.masroof.presentation.dashboard.LoansSummaryRoute
import com.baraa.masroof.presentation.dashboard.MerchantSpendingSummaryRoute
import com.baraa.masroof.presentation.dashboard.TransactionDetailScreen
import com.baraa.masroof.presentation.dashboard.TransactionListScreen
import com.baraa.masroof.presentation.notification.NotificationCenterRoute
import com.baraa.masroof.presentation.notification.NotificationCenterViewModel
import com.baraa.masroof.presentation.notification.notificationCenterExternalState
import com.baraa.masroof.presentation.onboarding.OnboardingRoute
import com.baraa.masroof.presentation.onboarding.OnboardingStep
import com.baraa.masroof.presentation.onboarding.OnboardingViewModel
import com.baraa.masroof.presentation.review.ReviewRoute
import com.baraa.masroof.presentation.review.ReviewViewModel
import com.baraa.masroof.presentation.settings.SettingsRoute
import com.baraa.masroof.presentation.settings.SettingsViewModel
import com.baraa.masroof.presentation.statement.StatementUploadViewModel

/**
 * Minimal root composition: onboarding while incomplete, dashboard + review after HOME.
 * Home screens live on one back stack ([HomeBackStack.kt]); back always returns to the previous visit.
 */
@Composable
fun MasroofRoot(
    onboardingViewModel: OnboardingViewModel,
    dashboardViewModel: DashboardViewModel,
    reviewViewModel: ReviewViewModel,
    settingsViewModel: SettingsViewModel,
    statementUploadViewModel: StatementUploadViewModel,
    notificationCenterViewModel: NotificationCenterViewModel,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onLocaleChanged: () -> Unit,
    onRequestExport: () -> Unit,
    onRequestImport: () -> Unit,
    onRequestExportLogs: () -> Unit,
    onRequestRestoreBackup: () -> Unit,
) {
    val onboarding by onboardingViewModel.uiState.collectAsState()
    val notifications by notificationCenterViewModel.uiState.collectAsState()
    var homeStack by rememberSaveable(stateSaver = HomeBackStackSaver) { mutableStateOf(homeRootStack()) }
    val top = homeStack.top().destination
    // After process death the saved stack may reopen on a Home sub-screen; Home itself would have loaded the dashboard.
    LaunchedEffect(onboarding.step) { if (onboarding.step == OnboardingStep.HOME && top != HomeDestination.Dashboard) dashboardViewModel.ensureLoaded() }
    // Every stack change goes through here, so the rules for the shared ViewModels apply to each push, pop and tab.
    fun navigate(next: HomeBackStack) {
        val leaving = homeStack.top()
        val entering = next.top()
        if (entering.id == leaving.id) return
        // Settings and Review change transactions, so whatever shows next (a list, a detail) must reload.
        if (leaving.destination == HomeDestination.Settings || leaving.destination == HomeDestination.Review) dashboardViewModel.refresh()
        // Review visits share one ViewModel: a new visit opens on the list; a returning visit reopens its own message.
        if (entering.destination == HomeDestination.Review && homeStack.entries.none { it.id == entering.id }) reviewViewModel.closeDetail()
        homeStack = next
    }
    // Tab counters: messages that need a fix (the open review list once loaded, otherwise the dashboard's count),
    // and message patterns waiting for approval (see PendingApprovals for the hook the auto-decision log will use).
    val reviewCount by remember(dashboardViewModel, reviewViewModel) {
        kotlinx.coroutines.flow.combine(
            dashboardViewModel.uiState.map { it.summary?.reviewRequiredCount ?: 0 },
            dashboardViewModel.ledgerWork,
            reviewViewModel.uiState.map { if (!it.loading && it.listMode == com.baraa.masroof.presentation.review.ReviewListMode.PENDING) it.items.size else null },
        ) { fromSummary, work, fromReview -> if (work.countsWait) 0 else fromReview ?: fromSummary }.distinctUntilChanged()
    }.collectAsState(initial = 0)
    val pendingApprovals by remember(settingsViewModel) {
        settingsViewModel.uiState.map { com.baraa.masroof.presentation.patterns.PendingApprovals.count(it.bankCatalog, it.askingPatterns) }.distinctUntilChanged()
    }.collectAsState(initial = 0)
    val tourTargets = remember { com.baraa.masroof.ui.components.MasroofCoachMarkTargets() }
    val dashboardLoading by remember(dashboardViewModel) {
        dashboardViewModel.uiState.map { it.loading }.distinctUntilChanged()
    }.collectAsState(initial = true)
    androidx.compose.runtime.CompositionLocalProvider(com.baraa.masroof.presentation.dashboard.LocalChartDataWorkflow provides dashboardViewModel.chartDataWorkflow,
        com.baraa.masroof.presentation.analytics.LocalAnalyticsWorkflow provides dashboardViewModel.analytics,
        com.baraa.masroof.ui.components.LocalMasroofCoachMarkTargets provides tourTargets) {
    // One page for each thing the owner asks about. What needs fixing lives inside Transactions, so its count rides on that tab;
    // Settings is opened now and then, so it is a gear in the header instead of a tab.
    val entries = listOf(
        Triple(HomeDestination.Dashboard, R.string.approved_nav_home, MasroofIcons.dashboard),
        Triple(HomeDestination.CardsSummary, R.string.nav_visa, MasroofIcons.cardPayment),
        Triple(HomeDestination.CommitmentsSummary, R.string.approved_commitments, MasroofIcons.calendar),
        Triple(HomeDestination.AllTransactions, R.string.approved_nav_transactions, MasroofIcons.recentTransactions),
        Triple(HomeDestination.Analysis, R.string.nav_analysis, MasroofIcons.analysis),
    )
    Box(Modifier.fillMaxSize()) {
    com.baraa.masroof.presentation.common.MasroofFrame(
        tabs = if (onboarding.step != OnboardingStep.HOME) emptyList() else entries.map { (destination, label, icon) ->
            com.baraa.masroof.presentation.common.MasroofNavigationItem(stringResource(label), icon,
                top.tab() == destination,
                tourId = HomeTour.tabId(destination),
                badge = if (destination == HomeDestination.AllTransactions) reviewCount else 0)
        },
        onSelectTab = { index -> if (!settingsViewModel.uiState.value.importingSms) navigate(switchHomeTab(homeStack, entries[index].first)) },
        header = { insets ->
            MasroofAppBar(title = stringResource(R.string.app_name), insets = insets) {
                if (onboarding.step == OnboardingStep.HOME) {
                    com.baraa.masroof.presentation.common.AmountPrivacyIconButton()
                    androidx.compose.foundation.layout.Spacer(Modifier.width(com.baraa.masroof.ui.theme.MasroofSpacing.sectionHeaderGap))
                }
                if (onboarding.step == OnboardingStep.HOME) ReviewNotificationIconButton(reviewCount = notifications.unreadCount + com.baraa.masroof.presentation.analytics.unreadAnalysisAlerts(dashboardViewModel.analytics),
                    onClick = { navigate(pushHome(homeStack, HomeDestination.NotificationCenter)) })
                if (onboarding.step == OnboardingStep.HOME) {
                    androidx.compose.foundation.layout.Spacer(Modifier.width(com.baraa.masroof.ui.theme.MasroofSpacing.sectionHeaderGap))
                    com.baraa.masroof.presentation.common.SettingsIconButton(pendingApprovals, Modifier.coachMarkTarget(HomeTour.SETTINGS)) {
                        if (!settingsViewModel.uiState.value.importingSms) navigate(switchHomeTab(homeStack, HomeDestination.Settings))
                    }
                }
            }
        },
    ) {
            MasroofContent(
                onboardingViewModel = onboardingViewModel,
                dashboardViewModel = dashboardViewModel,
                reviewViewModel = reviewViewModel,
                settingsViewModel = settingsViewModel,
                statementUploadViewModel = statementUploadViewModel,
                notificationCenterViewModel = notificationCenterViewModel,
                onRequestPermissions = onRequestPermissions,
                onOpenAppSettings = onOpenAppSettings,
                onLocaleChanged = onLocaleChanged,
                onRequestExport = onRequestExport,
                onRequestImport = onRequestImport,
                onRequestExportLogs = onRequestExportLogs,
                onRequestRestoreBackup = onRequestRestoreBackup,
                stack = homeStack,
                onStackChange = ::navigate,
            )
    }
    if (HomeTour.autoStart && onboarding.step == OnboardingStep.HOME && !onboarding.homeGuideSeen &&
        top == HomeDestination.Dashboard && !dashboardLoading) {
        val finish = { onboardingViewModel.setHomeGuideSeen(true) }
        BackHandler(onBack = finish)
        HomeTour(tourTargets, finish)
    }
    }
}

}

@Composable
private fun MasroofContent(
    onboardingViewModel: OnboardingViewModel,
    dashboardViewModel: DashboardViewModel,
    reviewViewModel: ReviewViewModel,
    settingsViewModel: SettingsViewModel,
    statementUploadViewModel: StatementUploadViewModel,
    notificationCenterViewModel: NotificationCenterViewModel,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onLocaleChanged: () -> Unit,
    onRequestExport: () -> Unit,
    onRequestImport: () -> Unit,
    onRequestExportLogs: () -> Unit,
    onRequestRestoreBackup: () -> Unit,
    stack: HomeBackStack,
    onStackChange: (HomeBackStack) -> Unit,
) {
    val onboardingState by onboardingViewModel.uiState.collectAsState()
    val reviewState by reviewViewModel.uiState.collectAsState()
    val dashboardState by dashboardViewModel.uiState.collectAsState()
    val settingsState by settingsViewModel.uiState.collectAsState()
    val ledgerWork by dashboardViewModel.ledgerWork.collectAsState()
    val reviewCount = if (ledgerWork.countsWait) 0 else if (!reviewState.loading && reviewState.listMode == com.baraa.masroof.presentation.review.ReviewListMode.PENDING)
        reviewState.items.size else dashboardState.summary?.reviewRequiredCount ?: 0
    val top = stack.top()
    // Each visit keeps its own saved state (settings stack, selected card, scroll) while covered by another screen.
    val destinationStateHolder = rememberSaveableStateHolder()
    var liveEntryIds by rememberSaveable { mutableStateOf(stack.entries.map { it.id }) }
    // The visit that opened the transaction detail; the detail shows only while that visit is on top.
    var transactionDetailOwner by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingSettingsLaunch by remember { mutableStateOf<SettingsLaunchRequest?>(null) }
    LaunchedEffect(stack) {
        val ids = stack.entries.map { it.id }
        (liveEntryIds - ids.toSet()).forEach(destinationStateHolder::removeState)
        liveEntryIds = ids
        if (transactionDetailOwner != null && transactionDetailOwner !in ids) {
            transactionDetailOwner = null
            dashboardViewModel.closeTransactionDetail()
        }
        // A launch still waiting for Settings to load must not land in a later, unrelated Settings visit.
        if (top.destination != HomeDestination.Settings) pendingSettingsLaunch = null
    }
    var pendingAccountsBankId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOwedGroup by rememberSaveable { mutableStateOf<com.baraa.masroof.application.dashboard.OwedGroup?>(null) }
    var pendingLoansSummaryLoanKey by rememberSaveable { mutableStateOf<String?>(null) }
    var loansSummaryDetailExitsSummary by rememberSaveable { mutableStateOf(false) }
    var pendingCardsSummaryCardKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCardsSummaryDebitKey by rememberSaveable { mutableStateOf<String?>(null) }
    var cardsSummaryDetailExitsSummary by rememberSaveable { mutableStateOf(false) }

    fun push(destination: HomeDestination) = onStackChange(pushHome(stack, destination))

    fun pop() { popHome(stack)?.let(onStackChange) }

    fun openTransaction(id: String) {
        transactionDetailOwner = top.id
        dashboardViewModel.openTransactionDetail(id)
    }

    // While a write for the open transaction runs, the detail stays open; a pending alert waits until it closes.
    fun closeTransactionDetailUnlessBusy() {
        if (!dashboardState.reclassifying && !dashboardState.ignoring && !dashboardState.markingCommitment) {
            dashboardViewModel.closeTransactionDetail()
        }
    }

    // An alert or the purchase limit asked for the analysis page; a detail lying over it would hide what was asked for.
    val analysisTarget by AnalyticsNavigation.target.collectAsState()
    LaunchedEffect(analysisTarget, onboardingState.step) {
        if (analysisTarget == null || onboardingState.step != OnboardingStep.HOME) return@LaunchedEffect
        if (top.destination == HomeDestination.Analysis) closeTransactionDetailUnlessBusy() else push(HomeDestination.Analysis)
    }

    // The payment notification asked for the cards or for what is owed.
    val paymentPage by PaymentNavigation.target.collectAsState()
    LaunchedEffect(paymentPage, onboardingState.step) {
        val page = paymentPage ?: return@LaunchedEffect
        if (onboardingState.step != OnboardingStep.HOME) return@LaunchedEffect
        PaymentNavigation.clear()
        closeTransactionDetailUnlessBusy()
        if (top.destination != page) onStackChange(switchHomeTab(stack, page))
    }

    // A detail opened straight from another screen backs out of the summary, not to its list.
    fun openAccounts(bank: String? = null) {
        pendingAccountsBankId = bank
        push(HomeDestination.AccountsSummary)
    }

    fun openCards(card: String? = null, debit: String? = null, exitsSummary: Boolean = card != null || debit != null) {
        pendingCardsSummaryCardKey = card
        pendingCardsSummaryDebitKey = debit
        cardsSummaryDetailExitsSummary = exitsSummary
        push(HomeDestination.CardsSummary)
    }

    fun openLoans(loan: String? = null, exitsSummary: Boolean = loan != null) {
        pendingLoansSummaryLoanKey = loan
        loansSummaryDetailExitsSummary = exitsSummary
        push(HomeDestination.LoansSummary)
    }

    // [launch] replaces the Settings stack of this fresh visit so the first back returns to the caller.
    fun openSettings(launch: SettingsLaunchRequest? = null) {
        pendingSettingsLaunch = launch
        push(HomeDestination.Settings)
    }

    // Statements shared from another app open their own page, wherever the owner was.
    val statementsReceived by statementUploadViewModel.received.collectAsState()
    LaunchedEffect(statementsReceived, onboardingState.step) {
        if (onboardingState.step != OnboardingStep.HOME || !statementsReceived) return@LaunchedEffect
        statementUploadViewModel.onOpened()
        openSettings(launch = SettingsLaunchRequest(SettingsDestination.StatementReconciliation))
    }
    val statementState by statementUploadViewModel.uiState.collectAsState()
    LaunchedEffect(dashboardState.glance) { statementUploadViewModel.refresh() }

    val notificationExternalState = notificationCenterExternalState(
        dashboardState = dashboardState,
        settingsState = settingsState,
    )

    LaunchedEffect(notificationExternalState) {
        notificationCenterViewModel.refresh(notificationExternalState)
    }

    if (onboardingState.step == OnboardingStep.HOME) {
        // A closed detail has no owner; a detail opened without one (deep link, direct ViewModel call) belongs to the visible screen.
        LaunchedEffect(dashboardState.selectedTransactionId) { if (dashboardState.selectedTransactionId == null) transactionDetailOwner = null }
        val detailOnTop = dashboardState.selectedTransactionId != null && (transactionDetailOwner ?: top.id) == top.id
        val closeTransactionDetail = { closeTransactionDetailUnlessBusy() }
        BackHandler {
            when {
                detailOnTop -> closeTransactionDetail()
                top.destination == HomeDestination.Review && reviewState.selectedDetail != null -> reviewViewModel.closeDetail()
                // pop() does nothing at the root, so system back never exits the app.
                else -> pop()
            }
        }

        // The list and the analysis stay composed under the detail, so they come back where they were.
        if (detailOnTop && top.destination != HomeDestination.AllTransactions && top.destination != HomeDestination.Analysis) {
            if (showTransactionDetail(
                    dashboardState = dashboardState,
                    onBack = closeTransactionDetail,
                    onReclassify = dashboardViewModel::reclassifySelectedTransaction,
                    onIgnore = dashboardViewModel::ignoreSelectedTransaction,
                    onMarkAsCommitment = dashboardViewModel::markSelectedTransactionAsCommitment,
                    onUndoReclassify = dashboardViewModel::undoLastReclassify,
                )
            ) {
                return
            }
        }

        // Bank display names come from the pattern catalog, so home screens never show raw ids (BANK_STC).
        LaunchedEffect(Unit) { settingsViewModel.loadBankCatalog() }
        androidx.compose.runtime.CompositionLocalProvider(com.baraa.masroof.presentation.settings.LocalSettingsBankNames provides
            settingsState.bankCatalog?.banks.orEmpty().mapNotNull { bank -> bank.displayName?.let { bank.bankId to it } }.toMap()) {
        // What a payment is of, opened from the home or from the page of them all: Back returns to where it was tapped.
        val openDue: (com.baraa.masroof.application.dashboard.CommitmentDashboardRow) -> Unit = { row ->
            when (row.source) {
                com.baraa.masroof.application.dashboard.CommitmentDashboardSource.CREDIT_CARD ->
                    openCards(card = row.creditFacilityKey, exitsSummary = true)
                com.baraa.masroof.application.dashboard.CommitmentDashboardSource.LOAN ->
                    openLoans(loan = row.loanKey, exitsSummary = true)
                com.baraa.masroof.application.dashboard.CommitmentDashboardSource.ACCOUNT_OVERDRAFT ->
                    openAccounts(bank = row.accountKey?.substringBefore(':'))
                com.baraa.masroof.application.dashboard.CommitmentDashboardSource.SCHEDULE ->
                    openSettings(launch = SettingsLaunchRequest(SettingsDestination.MyCommitments))
                com.baraa.masroof.application.dashboard.CommitmentDashboardSource.USER -> row.userCommitmentId?.let { id ->
                    openSettings(launch = SettingsLaunchRequest(SettingsDestination.CommitmentDetail(id)))
                }
            }
        }
        destinationStateHolder.SaveableStateProvider(top.id) {
        when (top.destination) {
            HomeDestination.Dashboard -> androidx.compose.runtime.CompositionLocalProvider(
                com.baraa.masroof.presentation.statement.LocalStatementAsk provides remember(statementState.drifted, statementState.prepaid, ledgerWork, stack) {
                    com.baraa.masroof.presentation.statement.StatementAsk(
                        // Figures that still move are not compared with the bank's.
                        statementState.drifted.firstOrNull().takeUnless { ledgerWork.countsWait }, statementState.prepaid) {
                        openSettings(launch = SettingsLaunchRequest(SettingsDestination.StatementReconciliation))
                    }
                },
            ) {
                DashboardRoute(
                viewModel = dashboardViewModel,
                onOpenAllTransactions = { push(HomeDestination.AllTransactions) },
                onOpenTransaction = ::openTransaction,
                onOpenSettings = { openSettings() },
                onImportSms = { openSettings(launch = SettingsLaunchRequest(SettingsDestination.SmsImport())) },
                onOpenAnalysis = { push(HomeDestination.Analysis) },
                onOpenDue = openDue,
                onOpenCommitments = { group -> pendingOwedGroup = group; push(HomeDestination.CommitmentsSummary) },
                onManageCardsInSettings = {
                    openSettings(
                        launch = resolveManageSettingsLaunch(
                            state = settingsState,
                            target = ManageSettingsTarget.Cards,
                        ),
                    )
                },
                onOpenAccountsSummary = { openAccounts() },
                onOpenBankAccounts = { openAccounts(bank = it) },
                onOpenCardsSummary = { openCards() },
                onOpenLoansSummary = { openLoans() },
                onOpenMerchantsSummary = { push(HomeDestination.MerchantsSummary) },
                onOpenLoanDetail = { loan -> openLoans(loan = LoanOwnershipKey.of(loan)) },
                onOpenCardDetail = { card -> openCards(card = CardOwnershipKey.of(card)) },
                onOpenDebitDetail = { debit -> openCards(debit = CardOwnershipKey.of(debit)) },
                onRequestSmsPermission = onRequestPermissions,
                onOpenAppSettings = onOpenAppSettings,
                pendingApprovals = com.baraa.masroof.presentation.patterns.PendingApprovals.count(settingsState.bankCatalog, settingsState.askingPatterns) + reviewCount,
                onOpenPendingApprovals = {
                    // The strip counts patterns and review items; open whichever one actually has something.
                    if (com.baraa.masroof.presentation.patterns.PendingApprovals.count(settingsState.bankCatalog, settingsState.askingPatterns) > 0)
                        openSettings(launch = SettingsLaunchRequest(SettingsDestination.PendingApprovals))
                    else push(HomeDestination.Review)
                },
            )
            }
            HomeDestination.Analysis -> Box(Modifier.fillMaxSize()) {
                com.baraa.masroof.presentation.analytics.AnalyticsRoute(
                    onBack = ::pop,
                    onOpenTransaction = ::openTransaction,
                    onOpenReview = { push(HomeDestination.Review) },
                    onRequestSmsPermission = onRequestPermissions,
                    onRescan = { openSettings(launch = SettingsLaunchRequest(SettingsDestination.SmsImport())) },
                    // The page is about the current period; the days of the one the home page was turned back to are not its days.
                    daily = { dashboardState.takeIf { it.isCurrentPeriod }?.spendingTrends?.let { com.baraa.masroof.presentation.dashboard.HomeSpendingTrendSection(it) } },
                    showBack = false,
                )
                if (detailOnTop) Box(Modifier.fillMaxSize().testTag("lab-analytics-transaction-detail")) {
                    BackHandler(onBack = closeTransactionDetail)
                    showTransactionDetail(dashboardState, closeTransactionDetail,
                        dashboardViewModel::reclassifySelectedTransaction, dashboardViewModel::ignoreSelectedTransaction,
                        dashboardViewModel::markSelectedTransactionAsCommitment, overlayOnList = true,
                        onUndoReclassify = dashboardViewModel::undoLastReclassify)
                }
            }
            HomeDestination.AccountsSummary -> AccountsSummaryRoute(
                viewModel = dashboardViewModel,
                initialBankId = pendingAccountsBankId,
                onBack = ::pop,
                onOpenTransaction = ::openTransaction,
            )
            HomeDestination.CardsSummary -> CardsSummaryRoute(
                viewModel = dashboardViewModel,
                initialSelectedCardKey = pendingCardsSummaryCardKey,
                initialSelectedDebitKey = pendingCardsSummaryDebitKey,
                detailBackExitsSummary = rememberSaveable { cardsSummaryDetailExitsSummary },
                onInitialSelectionConsumed = {
                    pendingCardsSummaryCardKey = null
                    pendingCardsSummaryDebitKey = null
                },
                onBack = ::pop,
                onOpenTransaction = ::openTransaction,
                onManageCard = { bank ->
                    openSettings(launch = SettingsLaunchRequest(com.baraa.masroof.presentation.navigation.SettingsDestination.BankCards(bank.id)))
                },
                showBack = false,
            )
            HomeDestination.LoansSummary -> LoansSummaryRoute(
                viewModel = dashboardViewModel,
                initialSelectedLoanKey = pendingLoansSummaryLoanKey,
                detailBackExitsSummary = rememberSaveable { loansSummaryDetailExitsSummary },
                onInitialSelectionConsumed = { pendingLoansSummaryLoanKey = null },
                onBack = ::pop,
                onOpenTransaction = ::openTransaction,
            )
            HomeDestination.MerchantsSummary -> MerchantSpendingSummaryRoute(
                viewModel = dashboardViewModel,
                onBack = ::pop,
                onOpenDaily = { push(HomeDestination.DailyExpenses) },
                onOpenTransaction = ::openTransaction,
            )
            HomeDestination.CommitmentsSummary -> com.baraa.masroof.presentation.dashboard.CommitmentsSummaryScreen(
                dashboardState, ::pop, openDue, onOpenPayment = ::openTransaction, actions = dashboardViewModel.owedActions,
                onOpenLoan = { loan -> openLoans(loan = LoanOwnershipKey.of(loan), exitsSummary = true) }, showBack = false,
                openAt = pendingOwedGroup, onOpenedAt = { pendingOwedGroup = null })
            HomeDestination.DailyExpenses -> com.baraa.masroof.presentation.dashboard.DailyExpensesScreen(
                state = dashboardState, onBack = ::pop,
                onOpenTransaction = ::openTransaction)
            HomeDestination.NotificationCenter -> NotificationCenterRoute(
                viewModel = notificationCenterViewModel,
                externalState = notificationExternalState,
                onBack = ::pop,
                onNavigate = { action ->
                    handleNotificationAction(
                        action = action,
                        settingsState = settingsState,
                        onRequestPermissions = onRequestPermissions,
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenReview = { push(HomeDestination.Review) },
                        onOpenSettings = { launch -> openSettings(launch = launch) },
                    )
                },
            )
            HomeDestination.Review -> ReviewRoute(
                viewModel = reviewViewModel,
                onBack = ::pop,
                onShowAllTransactions = { onStackChange(replaceTopHome(stack, HomeDestination.AllTransactions)) },
            )
            HomeDestination.AllTransactions -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    TransactionListScreen(
                        periodLabel = dashboardState.periodLabel,
                        transactions = dashboardState.allTransactions,
                        projection = dashboardState.transactionListProjection,
                        onFilterChanged = dashboardViewModel::setTransactionListQuery,
                        onBack = ::pop,
                        onOpenTransaction = ::openTransaction,
                        ownedCards = dashboardState.ownedCards,
                        ownedAccounts = dashboardState.ownedAccounts,
                        onAllMonthsChange = dashboardViewModel::setTransactionListAllMonths,
                        poolLoading = dashboardState.searchPoolLoading,
                        poolMonths = dashboardState.searchPoolMonths,
                        reviewCount = reviewCount,
                        onOpenReview = { onStackChange(replaceTopHome(stack, HomeDestination.Review)) },
                        doubtful = dashboardState.doubtfulMovements,
                        onFixDoubtful = { id ->
                            dashboardViewModel.undoAutoDecision(id) { onStackChange(replaceTopHome(stack, HomeDestination.Review)) }
                        },
                    )
                    if (detailOnTop) showTransactionDetail(
                        dashboardState = dashboardState,
                        onBack = closeTransactionDetail,
                        onReclassify = dashboardViewModel::reclassifySelectedTransaction,
                        onIgnore = dashboardViewModel::ignoreSelectedTransaction,
                        onMarkAsCommitment = dashboardViewModel::markSelectedTransactionAsCommitment,
                        overlayOnList = true,
                        onUndoReclassify = dashboardViewModel::undoLastReclassify,
                    )
                }
            }
            HomeDestination.Settings -> SettingsRoute(
                viewModel = settingsViewModel,
                // The home guide only shows on the dashboard, so this clears history like the Home tab.
                onShowGuideAgain = { onboardingViewModel.setHomeGuideSeen(false); onStackChange(switchHomeTab(stack, HomeDestination.Dashboard)) },
                statementUploadViewModel = statementUploadViewModel,
                reviewRequiredCount = dashboardState.summary?.reviewRequiredCount ?: 0,
                pendingLaunch = pendingSettingsLaunch,
                onPendingLaunchConsumed = { pendingSettingsLaunch = null },
                onBack = ::pop,
                onOpenReview = { push(HomeDestination.Review) },
                onOpenAccounts = { openAccounts() },
                onOpenReviewExample = { id ->
                    push(HomeDestination.Review)
                    reviewViewModel.setListMode(com.baraa.masroof.presentation.review.ReviewListMode.PENDING)
                    reviewViewModel.openDetail(id)
                },
                onLocaleChanged = onLocaleChanged,
                onRequestExport = onRequestExport,
                onRequestImport = onRequestImport,
                onRequestExportLogs = onRequestExportLogs,
                onRequestSmsPermission = onRequestPermissions,
                onOpenAppSettings = onOpenAppSettings,
            )
        }
        }
        }
    } else {
        OnboardingRoute(
            viewModel = onboardingViewModel,
            settingsViewModel = settingsViewModel,
            onRequestPermissions = onRequestPermissions,
            onOpenAppSettings = onOpenAppSettings,
            onRequestRestoreBackup = onRequestRestoreBackup,
        )
    }
}

/**
 * Shows transaction detail when a selection exists.
 *
 * Returns true when the caller should stop composing sibling destinations (full-screen detail).
 * Returns false when nothing is shown, or when detail is rendered as an overlay sibling.
 */
@Composable
private fun showTransactionDetail(
    dashboardState: DashboardUiState,
    onBack: () -> Unit,
    onReclassify: (FinancialTransactionType) -> Unit,
    onIgnore: () -> Unit,
    onMarkAsCommitment: () -> Unit,
    overlayOnList: Boolean = false,
    onUndoReclassify: () -> Unit = {},
): Boolean {
    val selectedId = dashboardState.selectedTransactionId ?: return false
    val selected = dashboardState.allTransactions.find { it.id == selectedId }
        ?: dashboardState.recentTransactions.find { it.id == selectedId }
        ?: dashboardState.labSelectedTransaction
    if (selected != null) {
        val detailContent: @Composable () -> Unit = {
            TransactionDetailScreen(
                transaction = selected,
                smsEvidence = dashboardState.selectedTransactionSms,
                smsLoading = dashboardState.selectedTransactionSmsLoading,
                reclassifying = dashboardState.reclassifying,
                reclassifySuccess = dashboardState.reclassifySuccess,
                ignoring = dashboardState.ignoring,
                markingCommitment = dashboardState.markingCommitment,
                isCommitted = selected.id in dashboardState.committedSourceTransactionIds,
                markCommitmentSuccess = dashboardState.markCommitmentSuccess,
                error = dashboardState.reclassifyError ?: dashboardState.ignoreError ?: dashboardState.markCommitmentError,
                onBack = onBack,
                onReclassify = onReclassify,
                onIgnore = onIgnore,
                onMarkAsCommitment = onMarkAsCommitment,
                ownedCards = dashboardState.ownedCards,
                undo = dashboardState.lastReclassify,
                onUndo = onUndoReclassify,
            )
        }
        if (overlayOnList) {
            MasroofScreenBackground(modifier = Modifier.fillMaxSize(), content = detailContent)
        } else {
            detailContent()
        }
        return true
    }
    if (overlayOnList) {
        com.baraa.masroof.presentation.analytics.AnalysisEvidenceDetailFallback(dashboardState.selectedTransactionSmsLoading, onBack)
        return true
    }
    // Keep the detail destination while a refresh reloads rows for the same period.
    return dashboardState.loading
}

private fun handleNotificationAction(
    action: NotificationAction,
    settingsState: com.baraa.masroof.presentation.settings.SettingsUiState,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenSettings: (SettingsLaunchRequest) -> Unit,
) {
    when (action) {
        NotificationAction.REQUEST_SMS_PERMISSION -> onRequestPermissions()
        NotificationAction.OPEN_APP_SETTINGS -> onOpenAppSettings()
        NotificationAction.OPEN_REVIEW -> onOpenReview()
        NotificationAction.OPEN_SETTINGS_CARDS,
        NotificationAction.OPEN_SETTINGS_ACCOUNTS,
        NotificationAction.OPEN_SETTINGS_ABOUT,
        -> resolveNotificationSettingsLaunch(action, settingsState)?.let(onOpenSettings)

        NotificationAction.DISMISS_RESCAN,
        NotificationAction.MARK_READ_ONLY -> Unit
    }
}
