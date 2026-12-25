package com.baraa.masroof.presentation.dashboard

import android.content.Context
import androidx.lifecycle.ViewModel
import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.application.locale.AppLocaleRepository
import com.baraa.masroof.application.logging.AppLogCategories
import com.baraa.masroof.application.logging.AppLogService
import androidx.lifecycle.viewModelScope
import com.baraa.masroof.application.commitment.CommitmentCreationResult
import com.baraa.masroof.application.dashboard.DashboardCommitmentsWorkflow
import com.baraa.masroof.application.dashboard.DashboardPeriodWorkflow
import com.baraa.masroof.application.dashboard.DashboardRegistryWorkflow
import com.baraa.masroof.application.dashboard.DashboardSalaryPeriod
import com.baraa.masroof.application.dashboard.CommitmentsOverview
import com.baraa.masroof.application.dashboard.DashboardLayoutPreferencesRepository
import com.baraa.masroof.application.dashboard.DashboardLayoutSnapshot
import com.baraa.masroof.application.dashboard.DashboardOverviewLoader
import com.baraa.masroof.application.dashboard.DashboardSectionId
import com.baraa.masroof.application.dashboard.DashboardTransactionFacts
import com.baraa.masroof.application.dashboard.TransactionSmsEvidenceLoader
import com.baraa.masroof.application.transaction.IgnoreResult
import com.baraa.masroof.application.transaction.ReclassificationResult
import com.baraa.masroof.application.transaction.TransactionIgnoreService
import com.baraa.masroof.application.transaction.TransactionReclassificationService
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.baraa.masroof.presentation.common.launchLogged
import com.baraa.masroof.presentation.locale.AppLocaleContext
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class DashboardViewModel(
    private val overviewLoader: DashboardOverviewLoader,
    private val dashboardRegistryWorkflow: DashboardRegistryWorkflow,
    private val dashboardPeriodWorkflow: DashboardPeriodWorkflow,
    private val layoutPreferencesRepository: DashboardLayoutPreferencesRepository,
    private val reclassificationService: TransactionReclassificationService,
    private val ignoreService: TransactionIgnoreService,
    private val dashboardCommitmentsWorkflow: DashboardCommitmentsWorkflow,
    private val smsEvidenceLoader: TransactionSmsEvidenceLoader,
    private val permissionStateProvider: () -> Boolean,
    private val appContext: Context,
    private val appLocaleRepository: AppLocaleRepository,
    private val appLogService: AppLogService? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    maintenanceCompletions: Flow<Unit> = emptyFlow(),
    val chartDataWorkflow: com.baraa.masroof.application.dashboard.ChartDataWorkflow =
        com.baraa.masroof.application.dashboard.ChartDataWorkflow(com.baraa.masroof.application.dashboard.InMemoryChartDataPreferencesRepository()),
    val analytics: com.baraa.masroof.application.analytics.AnalyticsWorkflow? = null,
    private val balanceCheckWorkflow: com.baraa.masroof.application.settings.AccountBalanceCheckWorkflow? = null,
    /** The automatic decisions log: which accounts were added by the app, and the way to take a decision back. */
    private val autoReview: com.baraa.masroof.application.review.auto.AutoReviewReader? = null,
    /** What the three-dots menus of loans, schedules and commitments do; null where nothing can be changed. */
    val owedActions: com.baraa.masroof.application.commitment.OwedItemActions? = null,
    /** Whether movements already recorded are being corrected after an update. */
    val ledgerWork: kotlinx.coroutines.flow.StateFlow<com.baraa.masroof.application.maintenance.LedgerWork> =
        MutableStateFlow(com.baraa.masroof.application.maintenance.LedgerWork.NONE),
) : ViewModel() {
    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _balanceCheck = MutableStateFlow<com.baraa.masroof.application.settings.BalanceCheckResult?>(null)
    /** Result of the open balance check; null while the user types the bank's figure. */
    val balanceCheck: StateFlow<com.baraa.masroof.application.settings.BalanceCheckResult?> = _balanceCheck.asStateFlow()

    val canCheckBalance: Boolean get() = balanceCheckWorkflow != null

    fun checkBalance(account: OwnedAccountUi, bankBalance: java.math.BigDecimal) {
        val workflow = balanceCheckWorkflow ?: return
        launchLogged(appLogService, AppLogCategories.DASHBOARD, "Dashboard checkBalance") {
            val result = workflow.check(
                com.baraa.masroof.domain.model.AccountReference(account.bank, account.maskedNumber),
                account.balance,
                bankBalance,
            )
            _balanceCheck.value = result
            if (result !is com.baraa.masroof.application.settings.BalanceCheckResult.Differs) refresh()
        }
    }

    fun adoptBankBalance(account: OwnedAccountUi, bankBalance: java.math.BigDecimal) {
        val workflow = balanceCheckWorkflow ?: return
        workflow.adoptBankBalance(com.baraa.masroof.domain.model.AccountReference(account.bank, account.maskedNumber), bankBalance)
        _balanceCheck.value = null
        refresh()
    }

    /**
     * Takes one automatic decision back (an account the app added, or a doubtful reading sent back to be fixed), then
     * reloads so every figure follows. [onDone] runs only when it was taken back.
     */
    fun undoAutoDecision(decisionId: String, onDone: () -> Unit = {}) {
        val reader = autoReview ?: return
        launchLogged(appLogService, AppLogCategories.DASHBOARD, "Dashboard undoAutoDecision") {
            val result = reader.undo(decisionId)
            refresh()
            if (result == com.baraa.masroof.application.review.auto.AutoUndoResult.UNDONE) onDone()
        }
    }

    private suspend fun loadAutoAddedAccounts(): Map<String, String> {
        val reader = autoReview ?: return emptyMap()
        return runCatching { reader.decisions() }.getOrElse { if (it is CancellationException) throw it else emptyList() }
            .filter { it.kind == com.baraa.masroof.application.review.auto.AutoDecisionKind.ACCOUNT_ADDED && !it.undone }
            .mapNotNull { decision ->
                val bank = decision.bankId ?: return@mapNotNull null
                val last4 = decision.accountLast4 ?: return@mapNotNull null
                "$bank:$last4" to decision.id
            }.toMap()
    }

    fun dismissBalanceCheck() {
        _balanceCheck.value = null
    }

    private val transactionListWorkflow = com.baraa.masroof.application.dashboard.TransactionListWorkflow()

    fun setTransactionListQuery(query: TransactionListFilterState) {
        _uiState.update { it.copy(transactionListQuery = query).withTransactionListProjection() }
    }

    private var searchPoolJob: Job? = null

    /** Switches the Transactions list between the open period and every month; the months load one by one. */
    fun setTransactionListAllMonths(allMonths: Boolean) {
        if (_uiState.value.transactionListAllMonths == allMonths) return
        _uiState.update { it.copy(transactionListAllMonths = allMonths).withTransactionListProjection() }
        if (allMonths) {
            loadSearchPool()
        } else {
            searchPoolJob?.cancel()
            _uiState.update { it.copy(searchPool = emptyList(), searchPoolMonths = 0, searchPoolLoading = false).withTransactionListProjection() }
        }
    }

    private fun loadSearchPool() {
        searchPoolJob?.cancel()
        searchPoolJob = viewModelScope.launch {
            _uiState.update { it.copy(searchPoolLoading = true) }
            val tag = languageTag
            val formatter = dateFormatter
            val seen = LinkedHashMap<String, TransactionPreviewUi>()
            var period = dashboardPeriodWorkflow.currentPeriod()
            var emptyMonths = 0
            var months = 0
            try {
                while (months < SEARCH_MONTHS_LIMIT && emptyMonths < SEARCH_EMPTY_MONTHS_STOP) {
                    val overview = overviewLoader.loadOverview(period)
                    val previews = overview.transactions.map { tx -> toPreview(tx, overview.transactionFacts[tx.id], tag, formatter) }
                    if (previews.isEmpty()) emptyMonths++ else emptyMonths = 0
                    previews.forEach { seen.putIfAbsent(it.id, it) }
                    months++
                    val pool = seen.values.sortedByDescending { it.localDate }
                    // A refresh restarts from the newest month; keep the longer list on screen until it has caught up.
                    if (months >= _uiState.value.searchPoolMonths || pool.size >= _uiState.value.searchPool.size) {
                        _uiState.update { it.copy(searchPool = pool, searchPoolMonths = months).withTransactionListProjection() }
                    }
                    period = dashboardPeriodWorkflow.previous(period)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                appLogService?.failure(AppLogCategories.DASHBOARD, "Dashboard loadSearchPool", e)
            } finally {
                _uiState.update { it.copy(searchPoolLoading = false) }
            }
        }
    }

    private fun DashboardUiState.withTransactionListProjection(): DashboardUiState = copy(
        transactionListProjection = TransactionListPresentationMapper.project(
            if (transactionListAllMonths && searchPool.isNotEmpty()) searchPool else allTransactions, transactionListQuery, CardOwnershipKey.ownedKeys(ownedCards),
            ownedAccountContainerIds, transactionAccountInvolvement, workflow = transactionListWorkflow,
        ),
    )

    private var activePeriod: DashboardSalaryPeriod = dashboardPeriodWorkflow.currentPeriod()
    private var followCurrentPeriod = true

    private var loadJob: Job? = null

    private val languageTag: String
        get() = appLocaleRepository.getLanguageTag()

    private val dateFormatter: DateTimeFormatter
        get() = DateTimeFormatter.ofPattern("d MMM", AppLocale.displayLocale(languageTag))

    private fun localizedContext(): Context =
        AppLocaleContext.wrap(appContext, languageTag)

    companion object {
        const val RECENT_TRANSACTION_LIMIT: Int = 3
        const val SEARCH_MONTHS_LIMIT: Int = 36
        const val SEARCH_EMPTY_MONTHS_STOP: Int = 3
    }

    init {
        val savedLayout = layoutPreferencesRepository.load()
        _uiState.update { it.copy(dashboardLayout = savedLayout) }
        viewModelScope.launch {
            maintenanceCompletions.collect {
                if (_uiState.value.period != null) refresh()
            }
        }
    }

    fun openCustomizeSheet() {
        _uiState.update {
            it.copy(
                customizeSheetOpen = true,
                customizeDraft = it.dashboardLayout,
            )
        }
    }

    fun dismissCustomizeSheet() {
        _uiState.update {
            it.copy(
                customizeSheetOpen = false,
                customizeDraft = null,
            )
        }
    }

    fun saveCustomizeLayout() {
        val draft = _uiState.value.customizeDraft ?: return
        layoutPreferencesRepository.save(draft)
        _uiState.update {
            it.copy(
                dashboardLayout = draft,
                customizeSheetOpen = false,
                customizeDraft = null,
            )
        }
    }

    fun toggleCustomizeSection(id: DashboardSectionId) {
        mutateCustomizeDraft { snapshot ->
            snapshot.copy(
                sections = snapshot.sections.map { entry ->
                    if (entry.id == id) entry.copy(visible = !entry.visible) else entry
                },
            )
        }
    }

    fun moveCustomizeSection(id: DashboardSectionId, direction: Int) {
        mutateCustomizeDraft { snapshot ->
            val sections = snapshot.sections.toMutableList()
            val index = sections.indexOfFirst { it.id == id }
            if (index < 0) return@mutateCustomizeDraft snapshot
            // Past the sections the home no longer draws: a tap always moves it past one that is seen.
            val target = generateSequence(index + direction) { it + direction }.takeWhile { it in sections.indices }
                .firstOrNull { sections[it].id in DashboardLayoutSnapshot.HOME_SECTIONS } ?: index
            if (target == index) return@mutateCustomizeDraft snapshot
            val item = sections.removeAt(index)
            sections.add(target, item)
            snapshot.copy(sections = sections)
        }
    }

    private fun mutateCustomizeDraft(transform: (DashboardLayoutSnapshot) -> DashboardLayoutSnapshot) {
        _uiState.update { current ->
            val base = current.customizeDraft ?: current.dashboardLayout
            current.copy(customizeDraft = transform(base))
        }
    }

    fun refresh() {
        if (_uiState.value.transactionListAllMonths) loadSearchPool()
        syncSmsPermissionState()
        if (followCurrentPeriod) {
            val current = dashboardPeriodWorkflow.currentPeriod()
            if (current != activePeriod) {
                activePeriod = current
                load(activePeriod, resetSelection = true)
                return
            }
        }
        load(activePeriod)
    }

    /** First load only: a restored visit can open on Cards or Accounts, which read this state but never load it. */
    fun ensureLoaded() {
        if (_uiState.value.period == null) refresh()
    }

    fun onAppResumed() {
        val granted = permissionStateProvider()
        _uiState.update { it.copy(smsPermissionGranted = granted) }
        // Granting SMS access does not select banks or authorise a historical import.
        refresh()
    }

    fun goToPreviousPeriod() {
        followCurrentPeriod = false
        activePeriod = dashboardPeriodWorkflow.previous(activePeriod)
        load(activePeriod, resetSelection = true)
    }

    fun goToNextPeriod() {
        followCurrentPeriod = false
        activePeriod = dashboardPeriodWorkflow.next(activePeriod)
        load(activePeriod, resetSelection = true)
    }

    fun goToCurrentPeriod() {
        followCurrentPeriod = true
        activePeriod = dashboardPeriodWorkflow.currentPeriod()
        load(activePeriod, resetSelection = true)
    }

    private fun syncSmsPermissionState() {
        _uiState.update { it.copy(smsPermissionGranted = permissionStateProvider()) }
    }

    fun openTransactionDetail(transactionId: String) {
        _uiState.update {
            it.copy(
                selectedTransactionId = transactionId,
                labSelectedTransaction = null,
                selectedTransactionSms = emptyList(),
                selectedTransactionSmsLoading = true,
                reclassifySuccess = false,
                reclassifyError = null,
                ignoring = false,
                ignoreError = null,
                markingCommitment = false,
                markCommitmentError = null,
                markCommitmentSuccess = false,
            )
        }
        loadSelectedTransactionSms(transactionId)
    }

    fun closeTransactionDetail() {
        _uiState.update {
            it.copy(
                selectedTransactionId = null,
                labSelectedTransaction = null,
                selectedTransactionSms = emptyList(),
                selectedTransactionSmsLoading = false,
                reclassifying = false,
                reclassifySuccess = false,
                reclassifyError = null,
                ignoring = false,
                ignoreError = null,
                markingCommitment = false,
                markCommitmentError = null,
                markCommitmentSuccess = false,
            )
        }
    }

    private fun loadSelectedTransactionSms(transactionId: String) {
        viewModelScope.launch {
            val outsidePeriod = _uiState.value.allTransactions.none { it.id == transactionId } && _uiState.value.recentTransactions.none { it.id == transactionId }
            val labRow = if (!outsidePeriod) null else try {
                analytics?.evidence(listOf(transactionId))?.firstOrNull()?.let { item -> item.transaction?.let { toPreview(it, item.facts) } }
            } catch (ce: CancellationException) { throw ce } catch (caught: Exception) { appLogService?.failure(com.baraa.masroof.application.logging.AppLogCategories.DASHBOARD, "Dashboard loadSelectedTransactionSms", caught); null }
            val evidence = try {
                smsEvidenceLoader.loadForTransaction(transactionId).map { item ->
                    TransactionSmsEvidenceUi(body = item.body, sender = item.sender, provenance = item.provenance)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (caught: Exception) { appLogService?.failure(com.baraa.masroof.application.logging.AppLogCategories.DASHBOARD, "Dashboard loadSelectedTransactionSms", caught);
                emptyList()
            }
            _uiState.update { current ->
                if (current.selectedTransactionId != transactionId) {
                    current
                } else {
                    current.copy(
                        selectedTransactionSms = evidence,
                        labSelectedTransaction = labRow,
                        selectedTransactionSmsLoading = false,
                    )
                }
            }
        }
    }

    fun reclassifySelectedTransaction(newType: FinancialTransactionType) {
        val transactionId = _uiState.value.selectedTransactionId ?: return
        val previousType = _uiState.value.let { state ->
            (state.allTransactions + state.recentTransactions + state.searchPool + listOfNotNull(state.labSelectedTransaction)).firstOrNull { it.id == transactionId }?.type
        }
        launchLogged(appLogService, AppLogCategories.DASHBOARD, "Dashboard reclassifySelectedTransaction", onError = {
            _uiState.update { it.copy(reclassifying = false, reclassifyError = "update_failed") }
        }) {
            _uiState.update { it.copy(reclassifying = true, reclassifySuccess = false, reclassifyError = null, ignoreError = null) }
            when (val result = reclassificationService.reclassify(transactionId, newType)) {
                is ReclassificationResult.Success -> {
                    refresh()
                    _uiState.update {
                        it.copy(
                            reclassifying = false,
                            reclassifySuccess = true,
                            reclassifyError = null,
                            lastReclassify = previousType?.takeIf { old -> old != newType }
                                ?.let { old -> ReclassifyUndo(transactionId, old, newType, System.nanoTime()) },
                        )
                    }
                }
                is ReclassificationResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            reclassifying = false,
                            reclassifyError = result.reason,
                        )
                    }
                }
            }
        }
    }

    /** Puts the type back to what it was before the last one-touch change. The same reclassify path, so every rule applies again. */
    fun undoLastReclassify() {
        val undo = _uiState.value.lastReclassify ?: return
        _uiState.update { it.copy(lastReclassify = null) }
        launchLogged(appLogService, AppLogCategories.DASHBOARD, "Dashboard undoLastReclassify", onError = {
            _uiState.update { it.copy(reclassifying = false, reclassifyError = "update_failed") }
        }) {
            _uiState.update { it.copy(reclassifying = true, reclassifySuccess = false, reclassifyError = null) }
            when (val result = reclassificationService.reclassify(undo.transactionId, undo.previousType)) {
                is ReclassificationResult.Success -> {
                    refresh()
                    _uiState.update { it.copy(reclassifying = false, reclassifyError = null) }
                }
                is ReclassificationResult.Rejected -> _uiState.update { it.copy(reclassifying = false, reclassifyError = result.reason) }
            }
        }
    }

    fun markSelectedTransactionAsCommitment() {
        val transactionId = _uiState.value.selectedTransactionId ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    markingCommitment = true,
                    markCommitmentError = null,
                    markCommitmentSuccess = false,
                )
            }
            val result = try {
                dashboardCommitmentsWorkflow.createFromTransaction(transactionId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (caught: Exception) { appLogService?.failure(com.baraa.masroof.application.logging.AppLogCategories.DASHBOARD, "Dashboard markSelectedTransactionAsCommitment", caught);
                CommitmentCreationResult.Rejected("create_failed")
            }
            when (result) {
                CommitmentCreationResult.Success -> {
                    refresh()
                    _uiState.update {
                        it.copy(
                            markingCommitment = false,
                            markCommitmentSuccess = true,
                            markCommitmentError = null,
                            committedSourceTransactionIds = it.committedSourceTransactionIds + transactionId,
                        )
                    }
                }
                CommitmentCreationResult.AlreadyExists -> {
                    _uiState.update {
                        it.copy(
                            markingCommitment = false,
                            markCommitmentError = "already_exists",
                            committedSourceTransactionIds = it.committedSourceTransactionIds + transactionId,
                        )
                    }
                }
                is CommitmentCreationResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            markingCommitment = false,
                            markCommitmentError = result.reason,
                        )
                    }
                }
            }
        }
    }

    fun ignoreSelectedTransaction() {
        val transactionId = _uiState.value.selectedTransactionId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(ignoring = true, ignoreError = null, reclassifyError = null) }
            when (val result = ignoreService.ignore(transactionId)) {
                is IgnoreResult.Success -> {
                    refresh()
                    _uiState.update {
                        it.copy(
                            selectedTransactionId = null,
                labSelectedTransaction = null,
                            selectedTransactionSms = emptyList(),
                            selectedTransactionSmsLoading = false,
                            ignoring = false,
                            ignoreError = null,
                        )
                    }
                }
                is IgnoreResult.Rejected -> {
                    _uiState.update {
                        it.copy(
                            ignoring = false,
                            ignoreError = result.reason,
                        )
                    }
                }
            }
        }
    }

    private fun periodPresentation(period: DashboardSalaryPeriod): Pair<String, String?> {
        val adjustment = dashboardPeriodWorkflow.salaryCycleStartAdjustment(period)
        val context = localizedContext()
        return FinancialPeriodUiFormatter.formatSalaryPeriodTitle(context, period) to
            FinancialPeriodUiFormatter.formatAdjustmentHint(context, adjustment)
    }

    private fun load(period: DashboardSalaryPeriod, resetSelection: Boolean = false) {
        // Period navigation closes the old detail once, before loading. An async
        // overview result must never overwrite a newer open/close/select action.
        if (resetSelection) closeTransactionDetail()
        val samePeriodRefresh =
            _uiState.value.period == period && _uiState.value.summary?.period == period
        val (periodLabel, periodAdjustmentHint) = periodPresentation(period)

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { current ->
                if (samePeriodRefresh) {
                    current.copy(
                        loading = true,
                        error = null,
                        period = period,
                        periodLabel = periodLabel,
                        periodAdjustmentHint = periodAdjustmentHint,
                    )
                } else {
                    current.copy(
                        loading = true,
                        error = null,
                        period = period,
                        periodLabel = periodLabel,
                        periodAdjustmentHint = periodAdjustmentHint,
                        summary = null,
                        currentAccount = null,
                        spendingSplit = null,
                        creditFacilities = null,
                        loansOverview = null,
                        commitmentsOverview = CommitmentsOverview.empty(),
                        nextPeriodRows = emptyList(),
                        merchantSpending = com.baraa.masroof.application.dashboard.MerchantSpendingOverview.empty(),
                        dailySpendingTrend = null,
                        spendingTrends = null,
                        accountsFleet = null,
                        recentTransactions = emptyList(),
                        allTransactions = emptyList(),
                        transactionAccountInvolvement = emptyMap(),
                        transactionCardInvolvement = emptyMap(),
                        transactionLoanInvolvement = emptyMap(),
                        transactionDebitSpendInvolvement = emptyMap(),
                    ).withTransactionListProjection()
                }
            }

            try {
                val overview = overviewLoader.loadOverview(period)
                val unknownCards = loadUnknownCards()
                val ownedCards = loadOwnedCards()
                val ownedAccounts = mergeOwnedAccounts(
                    registryAccounts = loadOwnedAccounts(),
                    periodSummaries = overview.ownedAccountPeriodSummaries,
                    balances = overview.accountBalances,
                )
                val committedIds = dashboardCommitmentsWorkflow.committedSourceTransactionIds()
                val autoAdded = loadAutoAddedAccounts()
                ensureActive()
                if (period != activePeriod) {
                    return@launch
                }
                val tag = languageTag
                val formatter = dateFormatter
                val previews = overview.transactions.map { tx ->
                    toPreview(tx = tx, facts = overview.transactionFacts[tx.id], tag = tag, formatter = formatter)
                }
                val (loadedLabel, loadedHint) = periodPresentation(overview.period)
                _uiState.update {
                    it.copy(
                        loading = false,
                        period = overview.period,
                        periodLabel = loadedLabel,
                        periodAdjustmentHint = loadedHint,
                        summary = overview.summary,
                        currentAccount = overview.currentAccount,
                        spendingSplit = overview.spendingSplit,
                        creditFacilities = overview.creditFacilities,
                        loansOverview = overview.loansOverview,
                        commitmentsOverview = overview.commitmentsOverview,
                        nextPeriodRows = overview.nextPeriodCommitmentRows,
                        merchantSpending = overview.merchantSpending,
                        dailySpendingTrend = overview.dailySpendingTrend,
                        spendingTrends = overview.spendingTrends,
                        bankHierarchy = overview.bankHierarchy,
                        accountsFleet = overview.accountsFleet,
                        glance = com.baraa.masroof.application.dashboard.MoneyAtAGlance.from(overview, java.time.LocalDate.now(zoneId)),
                        doubtfulMovements = overview.doubtfulMovements.sortedByDescending { movement -> movement.occurredAt }.map { movement ->
                            DoubtfulMovementUi(movement.id, movement.amount, movement.occurredAt.atZone(zoneId).toLocalDate(),
                                movement.incoming, movement.bankId, movement.accountLast4)
                        },
                        autoAddedAccounts = autoAdded,
                        recentTransactions = previews.take(RECENT_TRANSACTION_LIMIT),
                        allTransactions = previews,
                        transactionAccountInvolvement = overview.transactionAccountInvolvement,
                        transactionCardInvolvement = overview.transactionCardInvolvement,
                        transactionLoanInvolvement = overview.transactionLoanInvolvement,
                        transactionDebitSpendInvolvement = overview.transactionDebitSpendInvolvement,
                        isCurrentPeriod = overview.isCurrentPeriod,
                        error = null,
                        unknownCards = unknownCards,
                        ownedCards = ownedCards,
                        ownedAccounts = ownedAccounts,
                        ownedAccountContainerIds = overview.ownedAccountContainerIds,
                        committedSourceTransactionIds = committedIds,
                    ).withTransactionListProjection()
                }
                _uiState.value.selectedTransactionId?.let(::loadSelectedTransactionSms)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                appLogService?.failure(AppLogCategories.DASHBOARD, "Dashboard load for period ${period.startDate}", e)
                if (period != activePeriod) {
                    return@launch
                }
                _uiState.update {
                    it.copy(
                        loading = false,
                        error = DashboardError.LOAD_FAILED,
                        period = period,
                        periodLabel = periodLabel,
                        periodAdjustmentHint = periodAdjustmentHint,
                    )
                }
            }
        }
    }

    private var previousTotalsJob: Job? = null
    /** The load whose data the comparison was last asked with: a newer one may have corrected last month too. */
    private var previousTotalsLoad: Job? = null

    /**
     * Last month's in and out, for the comparison line on Home. Asked for by the Home screen once a period has loaded, so it never
     * delays or doubles the main load. A stale answer (the user moved on) is dropped; a failure only hides that line.
     */
    fun loadPreviousTotals() {
        val period = _uiState.value.period ?: return
        if (_uiState.value.previousTotals?.forPeriod == period && previousTotalsLoad === loadJob) return
        previousTotalsLoad = loadJob
        previousTotalsJob?.cancel()
        previousTotalsJob = viewModelScope.launch {
            try {
                val previous = overviewLoader.loadOverview(dashboardPeriodWorkflow.previous(period))
                val month = com.baraa.masroof.application.dashboard.MoneyAtAGlance.from(previous, java.time.LocalDate.now(zoneId)).month
                if (_uiState.value.period == period) {
                    _uiState.update { it.copy(previousTotals = month?.let { m -> PeriodTotals(period, m.inflow, m.outflow) }) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                appLogService?.failure(AppLogCategories.DASHBOARD, "Dashboard previous totals", e)
            }
        }
    }

    private fun toPreview(
        tx: FinancialTransaction,
        facts: DashboardTransactionFacts?,
        tag: String = languageTag,
        formatter: DateTimeFormatter = dateFormatter,
    ): TransactionPreviewUi {
        val title = tx.merchant?.takeIf { it.isNotBlank() }
            ?: tx.counterparty?.takeIf { it.isNotBlank() }
            ?: appContext.getString(com.baraa.masroof.R.string.unseen_movement_title)
                .takeIf { tx.categoryId == com.baraa.masroof.domain.rules.CardBalanceGaps.CATEGORY }
        val localDate = tx.occurredAt.atZone(zoneId).toLocalDate()
        val searchText = listOfNotNull(
            tx.merchant?.trim()?.takeIf { it.isNotEmpty() },
            tx.counterparty?.trim()?.takeIf { it.isNotEmpty() },
        ).joinToString(" ").lowercase(Locale.getDefault())
        val effectiveType = facts?.effectiveType ?: tx.type
        return TransactionPreviewUi(
            id = tx.id,
            title = title,
            amount = tx.amount,
            localDate = localDate,
            amountLabel = MoneyUiFormatter.format(tx.amount, tag),
            dateLabel = formatter.format(localDate),
            type = tx.type,
            typeLabelResHint = effectiveType,
            direction = TransactionTypePresentation.direction(effectiveType),
            cardLast4 = facts?.primaryCardLast4,
            sourceContainerId = tx.sourceContainerId,
            destinationContainerId = tx.destinationContainerId,
            searchText = searchText,
            sarEquivalent = facts?.sarEquivalent,
            appliedExchangeRate = tx.appliedExchangeRate,
            exchangeRateSource = tx.exchangeRateSource,
        )
    }

    private suspend fun loadUnknownCards(): List<UnknownCardCandidateUi> =
        dashboardRegistryWorkflow.listUnknownCards()
            .map { UnknownCardCandidateUi(bank = it.bank, last4 = it.last4) }

    private suspend fun loadOwnedAccounts(): List<OwnedAccountUi> =
        dashboardRegistryWorkflow.listOwnedAccounts()
            .map {
                OwnedAccountUi(
                    bank = it.bank,
                    maskedNumber = it.maskedNumber,
                    displayName = it.displayName,
                )
            }

    private fun mergeOwnedAccounts(
        registryAccounts: List<OwnedAccountUi>,
        periodSummaries: List<com.baraa.masroof.application.dashboard.OwnedAccountPeriodSummary>,
        balances: List<com.baraa.masroof.application.dashboard.AccountBalance> = emptyList(),
    ): List<OwnedAccountUi> {
        val netsByKey = periodSummaries.associateBy { "${it.bank.id}:${it.maskedNumber}" }
        val balancesByKey = balances.associateBy { "${it.bank.id}:${it.maskedNumber}" }
        return registryAccounts.map { account ->
            val key = "${account.bank.id}:${account.maskedNumber}"
            account.copy(periodSummary = netsByKey[key]?.summary, balance = balancesByKey[key])
        }
    }

    private suspend fun loadOwnedCards(): List<OwnedCardUi> =
        dashboardRegistryWorkflow.listOwnedCards()
            .map {
                OwnedCardUi(
                    bank = it.bank,
                    last4 = it.last4,
                    displayName = it.displayName,
                    cardNetwork = it.cardNetwork,
                    cardRole = it.cardRole,
                    parentCardLast4 = it.parentCardLast4,
                )
            }
}
