package com.baraa.masroof.application

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.work.DelegatingWorkerFactory
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import com.baraa.masroof.application.backup.DatabaseBackupService
import com.baraa.masroof.application.backup.DatabaseRestoreRecovery
import com.baraa.masroof.application.commitment.CommitmentFromTransactionService
import com.baraa.masroof.application.dashboard.DashboardService
import com.baraa.masroof.application.dashboard.DashboardLayoutPreferencesRepository
import com.baraa.masroof.application.dashboard.DashboardCommitmentsWorkflow
import com.baraa.masroof.application.dashboard.DashboardPeriodWorkflow
import com.baraa.masroof.application.dashboard.DashboardRegistryWorkflow
import com.baraa.masroof.application.dashboard.ForeignSarMarketRateProvider
import com.baraa.masroof.application.dashboard.FrankfurterForeignSarRateProvider
import com.baraa.masroof.application.dashboard.TransactionSarEquivalentResolver
import com.baraa.masroof.application.review.EffectiveParsedEventProvider
import com.baraa.masroof.application.review.ExplicitBankSelectionWorkflow
import com.baraa.masroof.application.review.IngestionReviewService
import com.baraa.masroof.application.review.ReviewOwnershipWorkflow
import com.baraa.masroof.application.review.ReviewQueueUpdater
import com.baraa.masroof.application.review.ReviewWorkflowService
import com.baraa.masroof.application.settings.SettingsCommitmentsWorkflow
import com.baraa.masroof.application.settings.SettingsRegistryWorkflow
import com.baraa.masroof.application.transaction.ExchangeRateEnrichmentWorkflow
import com.baraa.masroof.application.transaction.HistoricalMerchantRateCorrectionWorkflow
import com.baraa.masroof.application.transaction.FinancialTransactionEvidenceSyncer
import com.baraa.masroof.application.transaction.TransactionReconciliationService
import com.baraa.masroof.application.transaction.TransactionIgnoreService
import com.baraa.masroof.application.transaction.TransactionReclassificationService
import com.baraa.masroof.application.transaction.TransactionRestoreService
import com.baraa.masroof.application.locale.AppLocaleRepository
import com.baraa.masroof.application.notification.NotificationCenterMetricsWorkflow
import com.baraa.masroof.application.notification.NotificationCenterService
import com.baraa.masroof.application.notification.NotificationPreferencesRepository
import com.baraa.masroof.application.theme.ThemePreferencesRepository
import com.baraa.masroof.application.logging.AppLogCategories
import com.baraa.masroof.application.logging.AppLogService
import com.baraa.masroof.application.update.ApkInstaller
import com.baraa.masroof.application.update.AppUpdateService
import com.baraa.masroof.application.update.GitHubReleaseClient
import com.baraa.masroof.application.update.PendingUpdateStore
import com.baraa.masroof.application.update.UpdateCheckCoordinator
import com.baraa.masroof.application.update.UpdateCheckPreferencesRepository
import com.baraa.masroof.application.update.UpdateChecker
import com.baraa.masroof.BuildConfig
import com.baraa.masroof.application.credit.asCardDueSource
import com.baraa.masroof.application.locale.AppLocaleBootstrap
import com.baraa.masroof.application.locale.AppLocaleContextFactory
import com.baraa.masroof.application.maintenance.MaintenanceCompletionSignal
import com.baraa.masroof.application.maintenance.MaintenancePreferences
import com.baraa.masroof.application.maintenance.ReparseAllStoredEventsResult
import com.baraa.masroof.application.maintenance.StartupMaintenance
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.application.maintenance.StoredSmsReprocessor
import com.baraa.masroof.application.maintenance.TransferIntegrityRepairCoordinator
import com.baraa.masroof.application.maintenance.TransferIntegrityRepairResult
import okhttp3.OkHttpClient
import com.baraa.masroof.application.onboarding.OnboardingOwnershipWorkflow
import com.baraa.masroof.application.onboarding.OnboardingPreferencesRepository
import com.baraa.masroof.data.preferences.SharedPrefsAppLocaleRepository
import com.baraa.masroof.bank.BankSmsRegistry
import com.baraa.masroof.data.preferences.AndroidKeystoreGitHubTokenEncryptor
import com.baraa.masroof.data.preferences.SharedPrefsDashboardLayoutPreferencesRepository
import com.baraa.masroof.data.preferences.SharedPrefsGitHubTokenRepository
import com.baraa.masroof.data.preferences.SharedPrefsNotificationPreferencesRepository
import com.baraa.masroof.data.preferences.SharedPrefsOnboardingPreferencesRepository
import com.baraa.masroof.data.preferences.SharedPrefsThemePreferencesRepository
import com.baraa.masroof.data.repository.RoomAccountRegistryRepository
import com.baraa.masroof.data.repository.RoomCardRegistryRepository
import com.baraa.masroof.data.repository.RoomCommitmentRepository
import com.baraa.masroof.data.repository.RoomLoanRegistryRepository
import com.baraa.masroof.data.repository.RoomFinancialTransactionRepository
import com.baraa.masroof.data.repository.RoomManualReviewResolutionRepository
import com.baraa.masroof.data.repository.RoomParsedEventRepository
import com.baraa.masroof.data.repository.RoomRawSmsRepository
import com.baraa.masroof.data.repository.RoomProcessingRetryRepository
import com.baraa.masroof.data.repository.RoomReviewRepository
import com.baraa.masroof.data.repository.RoomUserCorrectionRepository
import com.baraa.masroof.data.room.DatabaseAccessGate
import com.baraa.masroof.data.repository.RoomTransactionIgnoreRepository
import com.baraa.masroof.data.room.MasroofDatabase
import com.baraa.masroof.data.statement.CanonicalCsvStatementParser
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.ownership.OwnershipConfirmationService
import com.baraa.masroof.domain.ownership.OwnershipDiscoveryService
import com.baraa.masroof.domain.ownership.OwnershipResolver
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.LoanRegistryRepository
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.ManualReviewResolutionRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ProcessingRetryRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import com.baraa.masroof.sms.datasource.AndroidSmsDataSource
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.application.ingestion.CaptureBankSmsUseCase
import com.baraa.masroof.application.ingestion.ProcessRawSmsUseCase
import com.baraa.masroof.application.ingestion.ProcessStoredSmsUseCase
import com.baraa.masroof.application.ingestion.ProcessingRecovery
import com.baraa.masroof.application.sms.DebugProcessHaltProbe
import com.baraa.masroof.application.sms.DebugProcessHalt
import com.baraa.masroof.application.sms.HistoricalDerivedRecovery
import com.baraa.masroof.application.sms.HistoricalDerivedRecoveryWorker
import com.baraa.masroof.application.sms.LiveCaptureRecoveryWorker
import com.baraa.masroof.application.sms.HistoricalSmsBatchProcessor
import com.baraa.masroof.application.sms.HistoricalSmsScanner
import com.baraa.masroof.application.sms.LiveSmsIntake
import com.baraa.masroof.application.sms.LiveSmsProcessingWorker
import com.baraa.masroof.application.sms.ExchangeRateEnrichmentWorker
import com.baraa.masroof.application.sms.PendingExchangeRateEnricher
import com.baraa.masroof.application.sms.WorkManagerExchangeRateEnrichmentScheduler
import com.baraa.masroof.application.sms.WorkManagerLiveSmsWorkScheduler
import com.baraa.masroof.sms.time.InstantClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock

/**
 * Minimal manual composition root for P6–P9.
 *
 * No DI framework. Application-scoped database and repositories.
 * Does not use fallbackToDestructiveMigration.
 */
class AppContainer(
    context: Context,
    bankAdapterOverride: com.baraa.masroof.bank.BankSmsAdapter? = null,
    smsDataSourceOverride: com.baraa.masroof.sms.datasource.SmsDataSource? = null,
    restartAfterRestore: (() -> Unit)? = null,
    databaseOpenHelperFactory: androidx.sqlite.db.SupportSQLiteOpenHelper.Factory = com.baraa.masroof.data.room.PreservingOpenHelperFactory(),
) {
    private val appContext = context.applicationContext

    /** Room must not open until an interrupted restore has chosen a valid file. */
    private val databaseRestoreRecovered: Unit = DatabaseRestoreRecovery.recover(appContext).also {
        // A ledger this version starts by itself has nothing of an older one to correct.
        if (!appContext.getDatabasePath(MasroofDatabase.NAME).exists()) appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
            .edit().putInt(HISTORY_CORRECTED, HISTORY_CORRECTION_VERSION).putBoolean(PAY_LATER_READ, true).putStringSet(LEARNED_BANKS_READ, BANKS_LEARNED_LATER).apply()
    }

    val clock: InstantClock = InstantClock.System

    private val applicationJob = SupervisorJob()
    val applicationScope: CoroutineScope =
        CoroutineScope(applicationJob + Dispatchers.IO)

    val appLogService: AppLogService = AppLogService(appContext)

    /** Keeps a device-test seed invisible to live processing until the review row exists. */
    suspend fun <R> withDatabaseTransaction(block: suspend () -> R): R =
        databaseAccessGate.withAccess { database.withTransaction(block) }

    val databaseAccessGate: DatabaseAccessGate = DatabaseAccessGate()

    private val bundledPatternBanks = appContext.assets.list("bank-patterns").orEmpty().filter { it.endsWith(".patterns.json") }.sorted().flatMap { file ->
        com.baraa.masroof.data.patterns.MessagePatternConfigurationCodec.decode(
            appContext.assets.open("bank-patterns/$file").bufferedReader(Charsets.UTF_8).use { it.readText() }).banks
    }
    // Restore recovery has finished and this container has not admitted work yet.
    internal val messagePatternStore = com.baraa.masroof.data.patterns.MessagePatternStore(appContext).also {
        if (bankAdapterOverride == null) it.installMissingBanks(bundledPatternBanks, setOf(Bank.BANK_ALJAZIRA.id))
    }

    private val patternApprovalWorkflow by lazy {
        com.baraa.masroof.application.patterns.PatternApprovalWorkflow(messagePatternStore, databaseAccessGate,
            accountRegistryRepository, ownershipConfirmationService, cardRegistryRepository,
            unpostedMessages = { bankId -> unpostedBankMessages(bankId) },
            ownsPersonalLoan = { bankId -> loanRegistryRepository.resolve(com.baraa.masroof.domain.model.LoanReference(Bank(bankId),
                com.baraa.masroof.domain.model.LoanType.PERSONAL)) == OwnershipStatus.OWNED })
    }
    private val pendingPatternsWorkflow by lazy {
        com.baraa.masroof.application.patterns.PendingPatternsWorkflow(
            messagePatternStore, databaseAccessGate,
            reviewRepository, rawSmsRepository, parsedEventRepository, userCorrectionRepository,
            financialTransactionRepository, bankSmsRegistry, historicalSmsBatchProcessor,
            inTransaction = { work -> withDatabaseTransaction(work) },
            markParseFailed = processStoredSmsUseCase::recordExhaustedDerivedProcessing,
            onChanged = { maintenanceCompletionSignal.notifyCompleted(); liveSmsIntake.schedulePendingProcessing() })
    }
    val messagePatternsWorkflow by lazy {
        com.baraa.masroof.application.patterns.MessagePatternsWorkflow(
            messagePatternStore, databaseAccessGate, bundledBanks = bundledPatternBanks,
            requiredBundledBankIds = setOf(Bank.BANK_ALJAZIRA.id),
            appLogService = appLogService,
            activation = patternApprovalWorkflow,
            pendingPreview = pendingPatternsWorkflow)
    }

    /** Automatic decisions log (local file, outside the database and the backup). */
    val autoDecisionStore = com.baraa.masroof.data.autoreview.AutoDecisionStore(appContext)
    val paymentScheduleStore = com.baraa.masroof.data.schedule.PaymentScheduleStore(appContext)
    val payLaterIntake = com.baraa.masroof.application.commitment.PayLaterIntake(
        all = paymentScheduleStore::all, put = { paymentScheduleStore.put(it) }, zoneId = java.time.ZoneId.systemDefault(),
        onChanged = { maintenanceCompletionSignal.notifyCompleted() })
    val paymentScheduleBook = com.baraa.masroof.application.commitment.PaymentScheduleBook(
        all = paymentScheduleStore::all, put = { paymentScheduleStore.put(it, restore = true) },
        remove = paymentScheduleStore::delete, mark = paymentScheduleStore::markPaid,
        movementsBetween = { from, until -> financialTransactionRepository.listOccurredBetween(from, until) },
        zoneId = java.time.ZoneId.systemDefault(),
        onChanged = ::owedChanged)

    /** What the owner said about his loans: paid off, still open, a paid installment, the remaining balance, stopped. */
    val loanMarkStore: com.baraa.masroof.application.dashboard.LoanMarkStore =
        com.baraa.masroof.data.preferences.SharedPrefsLoanMarkRepository(
            appContext.getSharedPreferences(SharedPrefsOnboardingPreferencesRepository.PREFS_NAME, Context.MODE_PRIVATE))
    private val loanEndLog = com.baraa.masroof.application.dashboard.LoanEndLog(autoDecisionStore, loanMarkStore, java.time.Instant::now)
    val owedItemActions by lazy { com.baraa.masroof.application.commitment.OwedItemActions(loanMarkStore, paymentScheduleBook,
        commitmentRepository, java.time.ZoneId.systemDefault(), onChanged = ::owedChanged) }

    /** Something owed was paid, changed or stopped inside the app: the screens read again, and its line leaves the payment notification at once. */
    private fun owedChanged() {
        maintenanceCompletionSignal.notifyCompleted()
        refreshPaymentNotification()
    }

    /** Brings a payment notification that is on the screen in step; nothing new is told here, the morning check does that. */
    private fun refreshPaymentNotification() {
        if (!com.baraa.masroof.application.credit.CommitmentPaymentAlerts.hasActive(appContext)) return
        applicationScope.launch {
            try {
                com.baraa.masroof.application.credit.CommitmentPaymentAlerts.refresh(appContext, analytics.reminderDays(), postNew = false) {
                    dashboardService.loadOverview(it)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // The morning check brings the alerts in step.
            }
        }
    }

    /** The waiting queue as screens count it: rows set aside automatically are left out. */
    private val userFacingReviewRepository: ReviewRepository by lazy {
        com.baraa.masroof.application.review.auto.QuietAwareReviewRepository(reviewRepository, autoDecisionStore::quietReviewIds) { !_ledgerWork.value.countsWait }
    }

    /** Approves consistent known formats and sets aside messages not worth a question; screens read and undo here. */
    val autoReviewWorkflow by lazy {
        com.baraa.masroof.application.review.auto.AutoReviewWorkflow(
            reviews = reviewRepository, rawMessages = rawSmsRepository, parsedEvents = parsedEventRepository,
            corrections = userCorrectionRepository, transactions = financialTransactionRepository,
            decisions = autoDecisionStore,
            patterns = pendingPatternsWorkflow.takeIf { it.canApply }?.let { pending ->
                com.baraa.masroof.application.patterns.AutoPatternApproval(messagePatternStore, databaseAccessGate,
                    pending, patternApprovalWorkflow, autoDecisionStore, mayDecideForBanks = { !wentBackFromUpdate() },
                    onRulesChanged = { interpretationService?.invalidateFeedback() })
            },
            onChanged = { maintenanceCompletionSignal.notifyCompleted() },
            undoAccount = { record ->
                val last4 = record.accountLast4
                val bank = record.bankId
                if (last4 == null || bank == null) false
                else ownAccountFromHolder.takeBack(com.baraa.masroof.domain.model.AccountReference(com.baraa.masroof.domain.model.Bank.fromId(bank), last4))
            },
            prove = ::settleProvenMovements,
            ownCards = { cardRegistryRepository.listAll().associate { "${it.bank.id}:${it.last4}" to it.cardType } },
            coveredByStatement = { statementUploads.coveredRawSmsIds() },
            balanceKnownFrom = { accountOpeningBalanceStore.load().associate { it.key to it.movementStart(java.time.ZoneId.systemDefault()) } },
            undoProof = { record ->
                val undone = when (record.kind) {
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN -> provenCardPayments.undo(record)
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_OWN_TRANSFER -> ownerNamedTransfers.undo(record)
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_LOAN_CLOSED -> loanEndLog.undo(record)
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_UNSEEN_MOVEMENT -> unseenCardMovements.undo(record)
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_STATEMENT_LINE_COVERED -> statementLinesCovered.undo(record)
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_CARD_ADDED -> giveBackCard(record)
                    // The joined message leaves the shared row; the refresh below posts it on its own again.
                    com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_MESSAGES_JOINED -> record.rawSmsId?.let { rawId ->
                        financialTransactionRepository.findByRawSmsId(rawId)?.takeIf { it.linkedParsedEventIds.size > 1 }?.let { joined ->
                            autoDecisionStore.update { it.copy(blockedPatterns = it.blockedPatterns + (JOIN_PREFIX + rawId)) }
                            separate(joined, rawId)
                        }
                    } ?: false
                    else -> record.patternId?.let { code ->
                        confirmedLoanPaymentsWorkflow.forget(code).also { forgotten ->
                            if (forgotten) autoDecisionStore.update { it.copy(blockedPatterns = it.blockedPatterns + (LEARNED_BILLER_PREFIX + code)) }
                        }
                    } ?: false
                }
                // The financing's debits count again, or stop, in the same refresh.
                if (undone) refreshAfterProof()
                undone
            },
        )
    }

    /** Card repayments the bank only sent a code for, proven by the card's own remaining limit. */
    private val provenCardPayments by lazy {
        com.baraa.masroof.application.transaction.ProvenCardPayments(
            parsed = parsedEventRepository, rawMessages = rawSmsRepository, transactions = financialTransactionRepository,
            reviews = reviewRepository, cards = cardRegistryRepository, decisions = autoDecisionStore,
            bankAccount = { bankId ->
                // The account the owner said receives this bank's messages that name none.
                databaseAccessGate.withAccess { messagePatternStore.load() }.banks.singleOrNull { it.bankId == bankId }?.let {
                    val setup = patternApprovalWorkflow.bankAccountSetup(bankId)
                    setup.accounts.singleOrNull { account -> account.id == setup.selectedAccountId }
                        ?.let { account -> com.baraa.masroof.domain.model.AccountReference(Bank(bankId), account.last4) }
                }
            },
            now = { clock.now() })
    }

    /** Card spending no message told of, shown by the balances the bank wrote around it. */
    private val unseenCardMovements by lazy {
        com.baraa.masroof.application.transaction.UnseenCardMovements(parsedEventRepository, rawSmsRepository, financialTransactionRepository,
            cardRegistryRepository, autoDecisionStore, now = { clock.now() },
            coveredByStatement = { card, at -> statementUploads.covers(card, at) })
    }

    /** A line the owner added from a statement gives way once its own message is read. */
    private val statementLinesCovered by lazy {
        com.baraa.masroof.application.statement.StatementLinesCovered(financialTransactionRepository, accountRegistryRepository, cardRegistryRepository,
            commitmentRepository, autoDecisionStore, now = { clock.now() }, uploaded = { statementUploads.addedIds() })
    }

    /** The proof is stored already; a refresh that stops is retried by the next full pass, so it never undoes it. */
    private suspend fun refreshAfterProof() {
        try {
            refreshReviewQueue()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogService.warn(AppLogCategories.REVIEW, "Refresh after proof incomplete: ${e.javaClass.simpleName}")
        }
    }

    /** The card is someone else's after all: it is never taken again, and what it posted leaves the ledger, except what the owner decided. */
    private suspend fun giveBackCard(record: com.baraa.masroof.data.autoreview.AutoDecisionRecord): Boolean {
        val card = com.baraa.masroof.domain.model.CardReference(Bank.fromId(record.bankId ?: return false), record.accountLast4 ?: return false)
        cardRegistryRepository.setOwnership(card, OwnershipStatus.EXTERNAL)
        val id = com.baraa.masroof.domain.ids.FinancialContainerIdFactory.cardId(card)
        for (tx in financialTransactionRepository.listAll()) {
            if (tx.sourceContainerId != id && tx.destinationContainerId != id) continue
            val messages = financialTransactionRepository.listRawSmsIds(tx.id)
            if (messages.size == 1 && reviewRepository.findByRawSmsId(messages.single())?.resolutionKind.let { it == null || it == com.baraa.masroof.domain.model.ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED })
                financialTransactionRepository.deleteIfExclusiveRawSmsLink(messages.single())
        }
        return true
    }

    /** Takes [rawId] out of [joined]: its event and, for a filled wallet, the card its message had named as the source. */
    private suspend fun separate(joined: com.baraa.masroof.domain.model.FinancialTransaction, rawId: String): Boolean {
        val event = parsedEventRepository.findByRawSmsId(rawId)?.event ?: return false
        if (!financialTransactionRepository.unlinkRawSms(rawId)) return false
        val left = financialTransactionRepository.getById(joined.id) ?: return true
        val filled = joined.type == com.baraa.masroof.domain.model.FinancialTransactionType.SELF_TRANSFER &&
            event.messageFamily == com.baraa.masroof.domain.model.MessageFamily.PURCHASE
        return financialTransactionRepository.update(left.copy(linkedParsedEventIds = left.linkedParsedEventIds - event.id,
            sourceContainerId = if (filled) null else left.sourceContainerId))
    }

    private val ownerNamedTransfers by lazy {
        com.baraa.masroof.application.transaction.OwnerNamedTransfers(financialTransactionRepository, accountRegistryRepository, reviewRepository,
            userCorrectionRepository, autoDecisionStore, ownerNames = { ownAccountFromHolder.ownerNames() },
            heldByStatement = { statementUploads.holds(it) }, parsed = parsedEventRepository, joins = messageJoins, now = { clock.now() })
    }

    /** One proof that stops never stops the next: each stands on its own messages. */
    private suspend fun <T> proof(name: String, fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        appLogService.warn(AppLogCategories.REVIEW, "Proof $name stopped: ${e.javaClass.simpleName}")
        fallback
    }

    /** What other messages prove. Derived state is refreshed once when anything was settled. */
    private suspend fun settleProvenMovements(): Int {
        val payments = proof("card-payment", 0) { provenCardPayments.run() }
        val taken = autoDecisionStore.load().blockedPatterns.filter { it.startsWith(LEARNED_BILLER_PREFIX) }
            .mapTo(hashSetOf()) { it.removePrefix(LEARNED_BILLER_PREFIX) }
        val billers = proof("loan-biller", emptyMap()) {
            confirmedLoanPaymentsWorkflow.learn(taken, java.time.ZoneId.systemDefault(), clock.now())
        }
        if (billers.isNotEmpty()) autoDecisionStore.update { log ->
            log.copy(records = log.records + billers.map { (code, loan) ->
                com.baraa.masroof.data.autoreview.AutoDecisionRecord(
                    id = java.util.UUID.randomUUID().toString(),
                    kind = com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_LOAN_BILLER_LEARNED,
                    atEpochMillis = clock.now().toEpochMilli(), bankId = loan.bank.id,
                    reason = com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_DEBITS_MATCH, patternId = code)
            })
        }
        // Last: it is what the proofs above leave unexplained.
        val unseen = proof("card-balance", 0) { unseenCardMovements.run() }
        // A line with a message of its own never counts twice: one the owner added by hand gives way to the only movement that
        // fits it, and one of an uploaded statement to the late message its covered days prove.
        val covered = proof("statement-line", 0) { statementLinesCovered.run() }
        val takenBack = updateTakenBack()
        val kinds = proof("statement-kinds", 0) { statementUploads.correctKinds(takenBack) } +
            proof("lender-money", 0) { transactionReconciliationService.correctMoneyFromLenders() } +
            if (takenBack >= OWN_TRANSFERS_SINCE) 0 else proof("own-transfer", 0) { ownerNamedTransfers.run() }
        val late = proof("statement-late-message", 0) { statementUploads.meetLateMessages() }
        val expected = proof("statement-expected", 0) { expectedMovements.run() }
        val settled = payments + billers.size + unseen + covered + kinds + late + expected
        if (settled > 0) refreshAfterProof()
        proof("commitment-source", Unit) { commitmentSources.followMovedMovements() }
        return settled
    }
    val autoReviewReader: com.baraa.masroof.application.review.auto.AutoReviewReader get() = autoReviewWorkflow

    internal val database: MasroofDatabase =
        databaseRestoreRecovered.let {
            Room.databaseBuilder(
                appContext,
                MasroofDatabase::class.java,
                MasroofDatabase.NAME,
            )
                .openHelperFactory(databaseOpenHelperFactory)
                .build()
        }

    val rawSmsRepository: RawSmsRepository =
        RoomRawSmsRepository(database.rawSmsDao(), accessGate = databaseAccessGate)

    val parsedEventRepository: ParsedEventRepository =
        RoomParsedEventRepository(database.parsedEventDao(), accessGate = databaseAccessGate)

    val accountRegistryRepository: AccountRegistryRepository =
        RoomAccountRegistryRepository.from(database, databaseAccessGate)

    val cardRegistryRepository: CardRegistryRepository =
        RoomCardRegistryRepository.from(database, databaseAccessGate)

    val loanRegistryRepository: LoanRegistryRepository =
        RoomLoanRegistryRepository.from(database, databaseAccessGate)

    val commitmentRepository: CommitmentRepository =
        RoomCommitmentRepository.from(database, databaseAccessGate)

    val financialTransactionRepository: FinancialTransactionRepository =
        RoomFinancialTransactionRepository(
            dao = database.financialTransactionDao(),
            parsedEventDao = database.parsedEventDao(),
            accessGate = databaseAccessGate,
        )

    val reviewRepository: ReviewRepository =
        RoomReviewRepository(database.reviewItemDao(), accessGate = databaseAccessGate)

    val processingRetryRepository: ProcessingRetryRepository =
        RoomProcessingRetryRepository(database.processingRetryDao(), accessGate = databaseAccessGate)

    val userCorrectionRepository: UserCorrectionRepository =
        RoomUserCorrectionRepository(database.userCorrectionDao(), accessGate = databaseAccessGate)

    val applicationContext: Context get() = appContext

    val localizedApplicationContext: Context
        get() = AppLocaleContextFactory.wrap(
            appContext,
            AppLocaleBootstrap.readStoredLanguageTag(appContext),
        )

    val onboardingPreferencesRepository: OnboardingPreferencesRepository =
        SharedPrefsOnboardingPreferencesRepository(
            appContext.getSharedPreferences(
                SharedPrefsOnboardingPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val appLocaleRepository: AppLocaleRepository =
        SharedPrefsAppLocaleRepository(
            appContext.getSharedPreferences(
                SharedPrefsAppLocaleRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val appLockPreferencesRepository: com.baraa.masroof.application.security.AppLockPreferencesRepository =
        com.baraa.masroof.data.preferences.SharedPrefsAppLockPreferencesRepository(
            appContext.getSharedPreferences(
                com.baraa.masroof.data.preferences.SharedPrefsAppLockPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val cardCompanionProfileRepository: com.baraa.masroof.application.credit.CardCompanionProfileRepository =
        com.baraa.masroof.data.preferences.SharedPrefsCardCompanionProfileRepository(
            appContext.getSharedPreferences(
                com.baraa.masroof.data.preferences.SharedPrefsCardCompanionProfileRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val themePreferencesRepository: ThemePreferencesRepository =
        SharedPrefsThemePreferencesRepository(
            appContext.getSharedPreferences(
                SharedPrefsThemePreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val dashboardLayoutPreferencesRepository: DashboardLayoutPreferencesRepository =
        SharedPrefsDashboardLayoutPreferencesRepository(
            appContext.getSharedPreferences(
                SharedPrefsDashboardLayoutPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val chartDataWorkflow = com.baraa.masroof.application.dashboard.ChartDataWorkflow(
        com.baraa.masroof.data.preferences.SharedPrefsChartDataPreferencesRepository(
            appContext.getSharedPreferences(com.baraa.masroof.data.preferences.SharedPrefsChartDataPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE)))

    val notificationPreferencesRepository: NotificationPreferencesRepository =
        SharedPrefsNotificationPreferencesRepository(
            appContext.getSharedPreferences(
                SharedPrefsNotificationPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )

    val notificationCenterService: NotificationCenterService =
        NotificationCenterService(
            preferencesRepository = notificationPreferencesRepository,
        )

    val ownershipDiscoveryService: OwnershipDiscoveryService =
        OwnershipDiscoveryService(
            accountRegistry = accountRegistryRepository,
            cardRegistry = cardRegistryRepository,
            loanRegistry = loanRegistryRepository,
        )

    val ownershipResolver: OwnershipResolver =
        OwnershipResolver(
            accountRegistry = accountRegistryRepository,
            cardRegistry = cardRegistryRepository,
            loanRegistry = loanRegistryRepository,
        )

    val ownershipConfirmationService: OwnershipConfirmationService =
        OwnershipConfirmationService(
            accountRegistry = accountRegistryRepository,
            cardRegistry = cardRegistryRepository,
            loanRegistry = loanRegistryRepository,
        )

    val effectiveParsedEventProvider: EffectiveParsedEventProvider =
        EffectiveParsedEventProvider(
            parsedEventRepository = parsedEventRepository,
            userCorrectionRepository = userCorrectionRepository,
        )

    private val automaticInterpretationWriteGuard by lazy {
        com.baraa.masroof.application.interpretation.AutomaticInterpretationWriteGuard(
            effectiveParsedEventProvider,reviewRepository,financialTransactionRepository,
            inferenceCurrent = { interpretationService?.isInferenceCurrent(it) != false },
            inTransaction = { mutation -> databaseAccessGate.withAccess { database.withTransaction { mutation() } } },
            patternsCurrent = patternWritePolicy::isCurrent)
    }
    private val patternWritePolicy by lazy {
        com.baraa.masroof.application.interpretation.PatternInterpretationWritePolicy(
            messagePatternStore, accountRegistryRepository, cardRegistryRepository)
    }

    /** Reads again an unposted message that an older pattern configuration read, when the write guard refused it for that. */
    private val stalePatternEvidenceRefresh by lazy {
        com.baraa.masroof.application.ingestion.StalePatternEvidenceRefresh(
            parsed = parsedEventRepository, rawMessages = rawSmsRepository, reviews = reviewRepository,
            corrections = userCorrectionRepository, transactions = financialTransactionRepository,
            isCurrent = { record -> databaseAccessGate.withAccess { patternWritePolicy.isCurrent(record) } },
            patternStillEnabled = { record -> patternWritePolicy.patternStillEnabled(record) },
            readAgain = { raw -> processStoredSmsUseCase.reparseAndStore(raw, historicalBatch = true, refreshSuccessfulUnposted = true) })
    }

    val confirmedLoanPaymentsWorkflow by lazy {
        com.baraa.masroof.application.transaction.ConfirmedLoanPaymentsWorkflow(
            messagePatternStore, databaseAccessGate, financialTransactionRepository, effectiveParsedEventProvider,
            cardRegistryRepository, accountRegistryRepository, loanRegistryRepository, reviewRepository,
            inTransaction = { work -> withDatabaseTransaction(work) },
            onChanged = { maintenanceCompletionSignal.notifyCompleted() },
            learnedCodes = {
                autoDecisionStore.load().records.filter { it.kind == com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_LOAN_BILLER_LEARNED &&
                    it.undoneAtEpochMillis == null }.mapNotNullTo(hashSetOf()) { it.patternId }
            },
        )
    }

    /** Every automatic join of two messages is written before it happens, and one the user undid never happens again. */
    private val messageJoins = object : com.baraa.masroof.application.transaction.MessageJoinLog {
        override fun allowed(rawSmsId: String) = JOIN_PREFIX + rawSmsId !in autoDecisionStore.load().blockedPatterns
        override fun stands(rawSmsId: String) = autoDecisionStore.load().records.any { it.undoneAtEpochMillis == null && when (it.kind) {
            com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_MESSAGES_JOINED -> it.rawSmsId == rawSmsId
            com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_OWN_TRANSFER -> it.patternId != null && (it.rawSmsId == rawSmsId || it.patternId == rawSmsId)
            else -> false
        } }
        override fun beforeJoin(kept: com.baraa.masroof.domain.model.FinancialTransaction, joining: com.baraa.masroof.domain.model.ParsedEvent) {
            val kind = com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_MESSAGES_JOINED
            autoDecisionStore.update { log ->
                if (log.records.any { it.kind == kind && it.rawSmsId == joining.rawSmsId && it.undoneAtEpochMillis == null }) log
                else log.copy(records = log.records + com.baraa.masroof.data.autoreview.AutoDecisionRecord(
                    id = java.util.UUID.randomUUID().toString(), kind = kind, atEpochMillis = clock.now().toEpochMilli(),
                    bankId = joining.bank.id, reason = com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_SAME_OPERATION,
                    rawSmsId = joining.rawSmsId, messageCount = 2, postedCount = 1,
                    amount = kept.amount.amount.toPlainString(), currency = kept.amount.currency.name))
            }
        }
    }

    /** Adds the owner's account in a bank that sends no messages when a transfer from it carries the owner's name. */
    val ownAccountFromHolder: com.baraa.masroof.application.transaction.OwnAccountFromHolder =
        com.baraa.masroof.application.transaction.OwnAccountFromHolder(
            transactions = financialTransactionRepository,
            accounts = accountRegistryRepository,
            onAdded = { account, event ->
                autoDecisionStore.update { log ->
                    // The log is a file of its own: a pass that was rolled back and repeated must not write the line twice.
                    if (log.records.any { it.kind == com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_ACCOUNT_ADDED && it.undoneAtEpochMillis == null &&
                            it.bankId == account.bank.id && it.accountLast4 == account.maskedNumber && it.rawSmsId == event.rawSmsId }) log
                    else log.copy(records = log.records + com.baraa.masroof.data.autoreview.AutoDecisionRecord(
                        id = java.util.UUID.randomUUID().toString(),
                        kind = com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_ACCOUNT_ADDED,
                        atEpochMillis = clock.now().toEpochMilli(), bankId = account.bank.id,
                        reason = com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_OWNER_NAME,
                        rawSmsId = event.rawSmsId, accountLast4 = account.maskedNumber,
                        amount = event.amount?.amount?.toPlainString(), currency = event.amount?.currency?.name,
                    ))
                }
            },
        )

    val transactionReconciliationService: TransactionReconciliationService =
        TransactionReconciliationService(
            parsedEventRepository = parsedEventRepository,
            rawSmsRepository = rawSmsRepository,
            financialTransactionRepository = financialTransactionRepository,
            ownershipResolver = ownershipResolver,
            ownershipConfirmationService = ownershipConfirmationService,
            effectiveParsedEventProvider = effectiveParsedEventProvider,
            reviewRepository = reviewRepository,
            automaticWrite = { expected, posted, write -> automaticInterpretationWriteGuard.write(expected, posted, write) },
            confirmedLoanPayments = confirmedLoanPaymentsWorkflow,
            correctsFunding = { updateTakenBack() < com.baraa.masroof.application.statement.StatementUploads.LENDERS_SINCE },
            cardRegistry = cardRegistryRepository,
            ownAccountFromHolder = ownAccountFromHolder,
            ownCardFromDebits = com.baraa.masroof.application.transaction.OwnCardFromDebits(accountRegistryRepository, cardRegistryRepository, rawSmsRepository,
                onClaimed = { card ->
                    appLogService.info(AppLogCategories.TRANSACTION, "A debit card was taken as the owner's from the account it debits")
                    val kind = com.baraa.masroof.data.autoreview.AutoDecisionRecord.KIND_CARD_ADDED
                    autoDecisionStore.update { log ->
                        // A pass that was rolled back and repeated must not write the line twice.
                        if (log.records.any { it.kind == kind && it.bankId == card.bank.id && it.accountLast4 == card.last4 && it.undoneAtEpochMillis == null }) log
                        else log.copy(records = log.records + com.baraa.masroof.data.autoreview.AutoDecisionRecord(id = java.util.UUID.randomUUID().toString(), kind = kind,
                            atEpochMillis = clock.now().toEpochMilli(), bankId = card.bank.id,
                            reason = com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_OWN_REFERENCE, accountLast4 = card.last4))
                    }
                }),
            joins = messageJoins,
            refreshStaleEvidence = { ids -> stalePatternEvidenceRefresh.refresh(ids) },
            heldByStatement = { rawSmsId -> statementUploads.holds(rawSmsId) },
        )

    val reviewQueueUpdater: ReviewQueueUpdater =
        ReviewQueueUpdater(
            reviewRepository = reviewRepository,
            financialTransactionRepository = financialTransactionRepository,
            clock = clock,
        )

    val ingestionReviewService: IngestionReviewService =
        IngestionReviewService(
            reviewRepository = reviewRepository,
            clock = clock,
        )

    val processingRecovery: ProcessingRecovery =
        ProcessingRecovery(
            processingRetryRepository = processingRetryRepository,
            reviewRepository = reviewRepository,
            ingestionReviewService = ingestionReviewService,
            clock = clock,
        )

    val manualReviewResolutionRepository: ManualReviewResolutionRepository =
        RoomManualReviewResolutionRepository(
            database = database,
            financialTransactionRepository = financialTransactionRepository,
            accessGate = databaseAccessGate,
        )

    val reviewWorkflowService: ReviewWorkflowService =
        ReviewWorkflowService(
            reviewRepository = reviewRepository,
            userCorrectionRepository = userCorrectionRepository,
            financialTransactionRepository = financialTransactionRepository,
            rawSmsRepository = rawSmsRepository,
            ownershipResolver = ownershipResolver,
            ownershipConfirmationService = ownershipConfirmationService,
            effectiveParsedEventProvider = effectiveParsedEventProvider,
            parsedEventRepository = parsedEventRepository,
            reconciliationService = transactionReconciliationService,
            reviewQueueUpdater = reviewQueueUpdater,
            manualReviewResolutionRepository = manualReviewResolutionRepository,
            clock = clock,
            ownedAccounts = { bank ->
                accountRegistryRepository.listAll()
                    .filter { it.bank == bank && it.ownership == OwnershipStatus.OWNED && it.maskedNumber.isNotBlank() }
                    .map { AccountReference(it.bank, it.maskedNumber.trim()) }
            },
            appLogService = appLogService,
            hiddenReviewIds = autoDecisionStore::quietReviewIds,
            processingRecovery = processingRecovery,
            onHistoricalRetry = {
                HistoricalDerivedRecoveryWorker.enqueue(WorkManager.getInstance(appContext))
            },
        )

    val reviewOwnershipWorkflow: ReviewOwnershipWorkflow =
        ReviewOwnershipWorkflow(
            cardRegistryRepository = cardRegistryRepository,
            ownershipConfirmationService = ownershipConfirmationService,
        )

    val settingsRegistryWorkflow: SettingsRegistryWorkflow =
        SettingsRegistryWorkflow(
            cardRegistryRepository = cardRegistryRepository,
            accountRegistryRepository = accountRegistryRepository,
            loanRegistryRepository = loanRegistryRepository,
            ownershipConfirmationService = ownershipConfirmationService,
            parsedEvents = parsedEventRepository,
            inTransaction = { block -> withDatabaseTransaction(block) },
            accountEvidenceScope = com.baraa.masroof.application.dashboard.DashboardEvidenceScope(
                financialTransactionRepository, parsedEventRepository, rawSmsRepository,
            ),
            effectiveEvents = effectiveParsedEventProvider,
            reviewRepository = reviewRepository,
            transactions = financialTransactionRepository,
            patternBoundAccounts = {
                databaseAccessGate.withAccess { messagePatternStore.load() }.banks.flatMap { bank -> bank.currentPatterns }
                    .flatMap { it.factContract?.accountBindings.orEmpty() }
                    .filter { it.role != com.baraa.masroof.engine.bank.patterns.PatternAccountRole.CARD }
                    .map { com.baraa.masroof.domain.model.AccountReference(Bank(it.bank.value), it.last4) }.toSet()
            },
            patternBoundCards = {
                databaseAccessGate.withAccess { messagePatternStore.load() }.banks.flatMap { bank -> bank.currentPatterns }
                    .flatMap { it.factContract?.accountBindings.orEmpty() }
                    .filter { it.role == com.baraa.masroof.engine.bank.patterns.PatternAccountRole.CARD }
                    .map { com.baraa.masroof.domain.model.CardReference(Bank(it.bank.value), it.last4) }.toSet()
            },
        )

    val settingsCommitmentsWorkflow: SettingsCommitmentsWorkflow =
        SettingsCommitmentsWorkflow(
            commitmentRepository = commitmentRepository,
            clock = clock,
        )

    val dashboardPeriodWorkflow: DashboardPeriodWorkflow =
        DashboardPeriodWorkflow(clock = clock)

    val dashboardRegistryWorkflow: DashboardRegistryWorkflow =
        DashboardRegistryWorkflow(
            cardRegistryRepository = cardRegistryRepository,
            accountRegistryRepository = accountRegistryRepository,
        )

    val notificationCenterMetricsWorkflow: NotificationCenterMetricsWorkflow =
        NotificationCenterMetricsWorkflow(
            reviewRepository = userFacingReviewRepository,
            cardRegistryRepository = cardRegistryRepository,
            accountRegistryRepository = accountRegistryRepository,
        )

    val onboardingOwnershipWorkflow: OnboardingOwnershipWorkflow =
        OnboardingOwnershipWorkflow(
            accountRegistryRepository = accountRegistryRepository,
            cardRegistryRepository = cardRegistryRepository,
            ownershipConfirmationService = ownershipConfirmationService,
            reviewRepository = userFacingReviewRepository,
        )

    val transactionReclassificationService: TransactionReclassificationService =
        TransactionReclassificationService(
            financialTransactionRepository = financialTransactionRepository,
            effectiveParsedEventProvider = effectiveParsedEventProvider,
            ownershipResolver = ownershipResolver,
            ownershipConfirmationService = ownershipConfirmationService,
            appLogService = appLogService,
            persistence = com.baraa.masroof.data.repository.RoomTransactionReclassificationRepository(
                database, financialTransactionRepository, databaseAccessGate),
            afterDecisionCommitted = { debugProcessHaltProbe.afterDurableWrite(DebugProcessHalt.RECLASSIFIED) },
        )

    val transactionIgnoreService: TransactionIgnoreService =
        TransactionIgnoreService(
            persistence = RoomTransactionIgnoreRepository(database, databaseAccessGate, afterDelete = {
                debugProcessHaltProbe.afterDurableWrite(DebugProcessHalt.IGNORE_PENDING)
            }),
            clock = clock,
            appLogService = appLogService,
        )

    val commitmentFromTransactionService: CommitmentFromTransactionService =
        CommitmentFromTransactionService(
            commitmentRepository = commitmentRepository,
            financialTransactionRepository = financialTransactionRepository,
        )

    val dashboardCommitmentsWorkflow: DashboardCommitmentsWorkflow =
        DashboardCommitmentsWorkflow(
            commitmentFromTransactionService = commitmentFromTransactionService,
            commitmentRepository = commitmentRepository,
        )

    private val updateHttpClient: OkHttpClient = GitHubReleaseClient.defaultHttpClient()

    private val sarEquivalentResolver: TransactionSarEquivalentResolver =
        TransactionSarEquivalentResolver(
            marketRateProvider = FrankfurterForeignSarRateProvider(updateHttpClient),
        )

    private val exchangeRateEnrichmentScheduler = WorkManagerExchangeRateEnrichmentScheduler { WorkManager.getInstance(appContext) }

    /** Writer of missing applied exchange rates; dashboard loads stay read-only. */
    val exchangeRateEnrichmentWorkflow: ExchangeRateEnrichmentWorkflow =
        ExchangeRateEnrichmentWorkflow(
            financialTransactionRepository = financialTransactionRepository,
            parsedEventRepository = parsedEventRepository,
            rawSmsRepository = rawSmsRepository,
            sarEquivalentResolver = sarEquivalentResolver,
            appLogService = appLogService,
        )

    /** Confirmed replacement of a frozen historical-merchant rate. Does not run during enrichment. */
    val historicalMerchantRateCorrectionWorkflow: HistoricalMerchantRateCorrectionWorkflow =
        HistoricalMerchantRateCorrectionWorkflow(
            financialTransactionRepository = financialTransactionRepository,
            parsedEventRepository = parsedEventRepository,
            rawSmsRepository = rawSmsRepository,
            sarEquivalentResolver = sarEquivalentResolver,
            appLogService = appLogService,
        )

    internal val accountOpeningBalanceStore: com.baraa.masroof.application.dashboard.AccountOpeningBalanceStore =
        com.baraa.masroof.data.preferences.SharedPrefsAccountOpeningBalanceRepository(
            appContext.getSharedPreferences(SharedPrefsOnboardingPreferencesRepository.PREFS_NAME, Context.MODE_PRIVATE))

    val accountBalanceSettingsWorkflow: com.baraa.masroof.application.settings.AccountBalanceSettingsWorkflow =
        com.baraa.masroof.application.settings.AccountBalanceSettingsWorkflow(
            store = accountOpeningBalanceStore,
            parsedEvents = parsedEventRepository,
            rawSms = rawSmsRepository,
            cards = cardRegistryRepository,
        )

    val accountBalanceCheckWorkflow: com.baraa.masroof.application.settings.AccountBalanceCheckWorkflow =
        com.baraa.masroof.application.settings.AccountBalanceCheckWorkflow(
            balances = accountBalanceSettingsWorkflow,
            hints = { bank, since -> reviewWorkflowService.balanceCheckHints(bank, since) },
        )

    val dashboardService: DashboardService =
        DashboardService(
            financialTransactionRepository = financialTransactionRepository,
            reviewRepository = userFacingReviewRepository,
            parsedEventRepository = parsedEventRepository,
            rawSmsRepository = rawSmsRepository,
            appLocaleRepository = appLocaleRepository,
            accountRegistryRepository = accountRegistryRepository,
            cardRegistryRepository = cardRegistryRepository,
            loanRegistryRepository = loanRegistryRepository,
            commitmentRepository = commitmentRepository,
            // Dashboard loads never call the network; market rates are written by enrichment.
            sarEquivalentResolver = TransactionSarEquivalentResolver(ForeignSarMarketRateProvider { _, _ -> null }),
            openingBalances = accountOpeningBalanceStore,
            doubtfulMovements = com.baraa.masroof.application.dashboard.DoubtfulMovementSource { autoReviewWorkflow.standing() },
            paymentSchedules = com.baraa.masroof.application.commitment.PaymentScheduleSource { paymentScheduleStore.all() },
            loanMarks = loanMarkStore,
            onLoansRead = loanEndLog::onLoansRead,
            names = com.baraa.masroof.application.dashboard.LocalizedDueNames { localizedApplicationContext },
            // Lazy: the companion workflow is declared below and only read when a dashboard loads.
            cardDueSource = com.baraa.masroof.application.dashboard.CardDueSource { rows ->
                cardCompanionWorkflow.asCardDueSource().dues(rows)
            },
        )

    val transactionRestoreService: TransactionRestoreService =
        TransactionRestoreService(
            reviewRepository = reviewRepository,
            financialTransactionRepository = financialTransactionRepository,
            reconciliation = transactionReconciliationService,
            reclassification = transactionReclassificationService,
            clock = clock,
            appLogService = appLogService,
            reviewQueueUpdater = reviewQueueUpdater,
            processingRecovery = processingRecovery,
            onHistoricalRetry = {
                HistoricalDerivedRecoveryWorker.enqueue(WorkManager.getInstance(appContext))
            },
        )

    val interpretationService = if (bankAdapterOverride==null)
        com.baraa.masroof.application.interpretation.BankInterpretationService(appContext,rawSmsRepository,parsedEventRepository,
            userCorrectionRepository,reviewRepository,financialTransactionRepository,applicationScope,appLogService,
            patterns = messagePatternStore::load,
            onFeedbackChanged = { maintenanceCompletionSignal.notifyCompleted(); if(analyticsDelegate.isInitialized()) analytics.request() }) else null

    private val bankSmsRegistry: BankSmsRegistry =
        BankSmsRegistry(
            adapters = listOfNotNull(bankAdapterOverride),
            configuredAdapters = if (bankAdapterOverride != null) ({ emptyList() }) else
                com.baraa.masroof.application.interpretation.ConfiguredPatternAdapters(messagePatternStore,
                    assistedBanks = { requireNotNull(interpretationService).assistedBanks(it) },
                    assistedInterpret = { input, snapshot, bankId ->
                        requireNotNull(interpretationService).interpret(input, snapshot, bankId) })::snapshot,
        )

    val cardCompanionWorkflow: com.baraa.masroof.application.credit.CardCompanionWorkflow by lazy {
        com.baraa.masroof.application.credit.CardCompanionWorkflow(
            profiles = cardCompanionProfileRepository,
            rawSmsRepository = rawSmsRepository,
            transactions = financialTransactionRepository,
            onChanged = ::owedChanged,
            sharingLimitOf = { bank, last4 ->
                cardRegistryRepository.listAll().filter { it.bank == bank && it.parentCardLast4 == last4 &&
                    it.cardRole == com.baraa.masroof.domain.model.CardRole.SUPPLEMENTARY &&
                    it.ownership == com.baraa.masroof.domain.model.OwnershipStatus.OWNED }.map { it.last4 }
            },
        )
    }

    internal val statementJournal = com.baraa.masroof.data.statement.StatementJournalStore(appContext)

    internal val statementFacts by lazy {
        com.baraa.masroof.application.statement.StatementFacts(
            transactions = financialTransactionRepository, parsed = parsedEventRepository, rawMessages = rawSmsRepository,
            reviews = reviewRepository, corrections = userCorrectionRepository, accounts = accountRegistryRepository,
            cards = cardRegistryRepository, decisions = autoDecisionStore,
            // A statement prints riyals itself, so no market rate is asked for.
            riyals = TransactionSarEquivalentResolver(ForeignSarMarketRateProvider { _, _ -> null }),
            ownerNames = { ownAccountFromHolder.ownerNames() })
    }

    /** Uploading bank statements: one plan for any number of files, applied with one tap and taken back whole. */
    /** The figures on the screens now, for the upload page to show beside what a file gives. */
    suspend fun figuresNow(): com.baraa.masroof.application.statement.FiguresNow = dashboardService.loadCurrentOverview().let { overview ->
        com.baraa.masroof.application.statement.FiguresNow(overview.accountBalances.associate { "${it.bank.id}:${it.maskedNumber}" to it.balance },
            overview.loansOverview?.loans.orEmpty().filter { it.end == null }.mapNotNull { loan -> loan.remainingBalance?.let { (loan.bank.id to loan.loanType.name) to it } }.toMap())
    }

    val statementUploads: com.baraa.masroof.application.statement.StatementUploads by lazy {
        com.baraa.masroof.application.statement.StatementUploads(
            reader = com.baraa.masroof.data.statement.StatementFiles(
                com.baraa.masroof.data.statement.PdfStatementParser(appContext), CanonicalCsvStatementParser()),
            facts = statementFacts, accounts = accountRegistryRepository, cards = cardRegistryRepository, transactions = financialTransactionRepository,
            openings = accountOpeningBalanceStore, journal = statementJournal,
            loanMarks = loanMarkStore, unpacker = com.baraa.masroof.data.statement.StatementArchive(),
            schedules = object : com.baraa.masroof.application.statement.StatementSchedules {
                override fun all() = paymentScheduleBook.schedules()
                override fun add(schedule: com.baraa.masroof.application.commitment.PaymentSchedule) { paymentScheduleStore.put(schedule, restore = true) }
                override fun remove(id: String) = paymentScheduleStore.delete(id)
            },
            inTransaction = { work -> withDatabaseTransaction(work) }, onSettledLedger = { work -> onCorrectedLedger(work) },
            moveCommitment = { from, to ->
                commitmentRepository.getBySourceTransactionId(from)?.takeIf { commitmentRepository.getBySourceTransactionId(to) == null }
                    ?.let { commitmentRepository.update(it.copy(sourceTransactionId = to)) }
            },
            onChanged = {
                // What the statements no longer prove goes with them, and what they now prove is written.
                expectedMovements.run()
                refreshAfterProof()
                maintenanceCompletionSignal.notifyCompleted()
                com.baraa.masroof.application.export.FinanceSync.onStatement(appContext)
            },
            now = { clock.now() })
    }

    private val expectedMovements: com.baraa.masroof.application.statement.ExpectedMovements by lazy {
        com.baraa.masroof.application.statement.ExpectedMovements(statementJournal, financialTransactionRepository,
            covered = { container, at -> statementUploads.covers(container, at) }, now = { clock.now() })
    }

    private val statementFormatLearning by lazy {
        com.baraa.masroof.application.statement.StatementFormatLearning(messagePatternsWorkflow, reviewRepository, rawSmsRepository)
    }

    /** Teaches formats from the lines [plan] had to add. Runs after applying, and never stops it. */
    suspend fun learnFromStatement(plan: com.baraa.masroof.application.statement.StatementPlan) {
        val added = plan.added.mapTo(hashSetOf()) { it.id }
        val taught = proof("statement-formats", 0) { statementFormatLearning.learn(plan.lines.filter { plan.settled[it.id] in added }) }
        if (taught > 0) runAutoReviewBestEffort()
    }

    /** Accounts whose balance here is not what their bank last wrote: each is worth one statement. */
    val balanceDrift by lazy {
        com.baraa.masroof.application.statement.BalanceDrift(accountOpeningBalanceStore, accountBalanceSettingsWorkflow::latestStatedBalance,
            financialTransactionRepository, cardAccounts = { statementFacts.load(java.time.LocalDate.now()).cardAccounts })
    }

    private val captureBankSmsUseCase: CaptureBankSmsUseCase =
        CaptureBankSmsUseCase(
            rawSmsRepository = rawSmsRepository,
            bankSmsRegistry = bankSmsRegistry,
            appLogService = appLogService,
        )

    private val debugProcessHaltProbe: DebugProcessHaltProbe =
        DebugProcessHaltProbe(appContext.filesDir)

    private val patternEvidenceProtection = com.baraa.masroof.application.ingestion.PatternEvidenceProtection(
        reviewRepository, userCorrectionRepository, financialTransactionRepository, parsedEventRepository,
        inTransaction = { work -> withDatabaseTransaction(work) })

    val processStoredSmsUseCase: ProcessStoredSmsUseCase =
        ProcessStoredSmsUseCase(
            rawSmsRepository = rawSmsRepository,
            parsedEventRepository = parsedEventRepository,
            bankSmsRegistry = bankSmsRegistry,
            ownershipDiscovery = ownershipDiscoveryService,
            reconciliation = transactionReconciliationService,
            reviewQueueUpdater = reviewQueueUpdater,
            ingestionReviewService = ingestionReviewService,
            appLogService = appLogService,
            exchangeRateEnrichmentScheduler = exchangeRateEnrichmentScheduler,
            processingRecovery = processingRecovery,
            reviewRepository = reviewRepository,
            debugProcessHalt = debugProcessHaltProbe,
            patternProcessing = patternEvidenceProtection::run,
            correctionProcessing = patternEvidenceProtection::runForCorrection,
            onHistoricalRetry = { HistoricalDerivedRecoveryWorker.enqueue(WorkManager.getInstance(appContext)) },
        )

    val explicitBankSelectionWorkflow: ExplicitBankSelectionWorkflow =
        ExplicitBankSelectionWorkflow(
            reviewRepository = reviewRepository,
            rawSmsRepository = rawSmsRepository,
            parsedEventRepository = parsedEventRepository,
            bankSmsRegistry = bankSmsRegistry,
            processStored = processStoredSmsUseCase,
            clock = clock,
        )

    val processRawSmsUseCase: ProcessRawSmsUseCase =
        ProcessRawSmsUseCase(
            capture = captureBankSmsUseCase,
            processStored = processStoredSmsUseCase,
        )

    val historicalDerivedRecovery: HistoricalDerivedRecovery =
        HistoricalDerivedRecovery(
            parsedEventRepository = parsedEventRepository,
            processingRetryRepository = processingRetryRepository,
            ownershipDiscovery = ownershipDiscoveryService,
            reconciliation = transactionReconciliationService,
            reviewQueueUpdater = reviewQueueUpdater,
            rawSmsRepository = rawSmsRepository,
            appLogService = appLogService,
            alone = { pass -> historyLock.withLock { pass() } },
        )

    /** An inbox re-read from a point in time, now: the app-open catch-up and an analysis coverage gap share it. */
    val missedSmsScheduler = com.baraa.masroof.application.sms.LiveCaptureRecoveryScheduler { receivedAfter ->
        LiveCaptureRecoveryWorker.enqueue(WorkManager.getInstance(appContext), receivedAfter, delaySeconds = 0)
    }

    val liveSmsIntake: LiveSmsIntake =
        LiveSmsIntake(
            captureBankSms = captureBankSmsUseCase,
            scheduler = WorkManagerLiveSmsWorkScheduler { WorkManager.getInstance(appContext) },
            rawSmsRepository = rawSmsRepository,
            reviewRepository = reviewRepository,
            processingRetryRepository = processingRetryRepository,
            appLogService = appLogService,
            batchRecoveryScheduler = {
                HistoricalDerivedRecoveryWorker.enqueue(WorkManager.getInstance(appContext))
            },
            debugProcessHalt = debugProcessHaltProbe,
            missedSmsScheduler = missedSmsScheduler,
            captureRecoveryScheduler = { receivedAfter ->
                LiveCaptureRecoveryWorker.enqueue(WorkManager.getInstance(appContext), receivedAfter)
            },
            clock = clock,
            payLater = payLaterIntake,
        )

    val workerFactory: WorkerFactory =
        DelegatingWorkerFactory().apply {
            addFactory(
                LiveSmsProcessingWorker.Factory(
                    processStoredSms = { processStoredSmsUseCase },
                    appLogService = appLogService,
                    startupReady = ::startupFinancialReady,
                    isRestartRequired = { it is com.baraa.masroof.data.room.DatabaseRestartRequiredException },
                ) {
                    maintenanceCompletionSignal.notifyCompleted()
                    com.baraa.masroof.application.export.FinanceSync.onNewRecord(appContext)
                    // A debit that just arrived takes its line off the payment notification at once.
                    refreshPaymentNotification()
                },
            )
            addFactory(com.baraa.masroof.application.maintenance.HistoryCorrectionWorker.Factory(
                startupReady = ::startupFinancialReady, awaitCorrection = { ledgerWork.first { it != com.baraa.masroof.application.maintenance.LedgerWork.UPDATING } }))
            addFactory(
                ExchangeRateEnrichmentWorker.Factory {
                    PendingExchangeRateEnricher {
                        // A thrown error makes the worker retry once integrity repair has succeeded.
                        check(startupFinancialReady()) { "Startup maintenance is not ready" }
                        if (exchangeRateEnrichmentWorkflow.enrichPending().persisted > 0) maintenanceCompletionSignal.notifyCompleted()
                    }
                },
            )
            addFactory(
                HistoricalDerivedRecoveryWorker.Factory(
                    recovery = { historicalDerivedRecovery },
                    appLogService = appLogService,
                    startupReady = ::startupFinancialReady,
                    onFinished = { maintenanceCompletionSignal.notifyCompleted() },
                ),
            )
            addFactory(
                LiveCaptureRecoveryWorker.Factory(
                    scanner = { historicalSmsScanner },
                    startupReady = ::startupFinancialReady,
                    appLogService = appLogService,
                ) { maintenanceCompletionSignal.notifyCompleted() },
            )
        }

    val smsDataSource: SmsDataSource =
        smsDataSourceOverride ?: AndroidSmsDataSource(appContext.contentResolver)

    val bankSmsImportWorkflow by lazy {
        com.baraa.masroof.application.sms.BankSmsImportWorkflow(historicalSmsScanner,
            onChanged = { maintenanceCompletionSignal.notifyCompleted() })
    }

    val historicalSmsBatchProcessor: HistoricalSmsBatchProcessor = HistoricalSmsBatchProcessor(
        capture = captureBankSmsUseCase,
        processStored = processStoredSmsUseCase,
        ownershipDiscovery = ownershipDiscoveryService,
        reconciliation = transactionReconciliationService,
        reviewQueueUpdater = reviewQueueUpdater,
        exchangeRateEnrichmentScheduler = exchangeRateEnrichmentScheduler,
        processingRecovery = processingRecovery,
        batchRecoveryScheduler = {
            HistoricalDerivedRecoveryWorker.enqueue(WorkManager.getInstance(appContext))
        },
        appLogService = appLogService,
    )

    val historicalSmsScanner: HistoricalSmsScanner = HistoricalSmsScanner(
        dataSource = smsDataSource,
        batchProcessor = historicalSmsBatchProcessor,
        appLogService = appLogService,
        coverageCompleted = { after, started -> databaseAccessGate.withAccess {
            com.baraa.masroof.application.analytics.AnalysisCoverageStore.recordScan(appContext, after, started)
        } },
        payLater = payLaterIntake,
    )

    /**
     * Discovers ownership candidates from all already-persisted ParsedEvents.
     */
    suspend fun discoverFromStoredEvents(): Int {
        var count = 0
        for (record in parsedEventRepository.listAll()) {
            ownershipDiscoveryService.observe(record.event, record.details.loanType)
            count++
        }
        return count
    }

    suspend fun reconcileStoredEvents() =
        transactionReconciliationService.reconcileStoredEvents()

    suspend fun refreshReviewQueue() =
        reviewWorkflowService.refreshReviewQueue()

    /** What is worked out from every stored message: whose accounts they name, the movements, and what waits. */
    private suspend fun refreshDerivedState() {
        discoverFromStoredEvents()
        val report = transactionReconciliationService.reconcileStoredEventsDetailed()
        FinancialTransactionEvidenceSyncer.syncMerchants(
            transactions = financialTransactionRepository.listAll(),
            parsedRecords = parsedEventRepository.listAll(),
            repository = financialTransactionRepository,
        )
        reviewWorkflowService.completeReconciliation(report)
        enrichExchangeRatesBestEffort()
    }

    private val storedSmsReprocessor: StoredSmsReprocessor by lazy {
        StoredSmsReprocessor(
            rawSmsRepository = rawSmsRepository,
            processRawSms = processRawSmsUseCase,
            refreshDerivedState = ::refreshDerivedState,
            processingRetryRepository = processingRetryRepository,
            appLogService = appLogService,
        )
    }

    /**
     * Re-parses every stored RawSms (including rows that never produced a
     * ParsedEvent). Parser upgrades apply to the backlog without duplicating evidence.
     */
    /** (sender, body) of a bank's recent stored messages that posted nothing, newest first, for reference-link suggestions. */
    private suspend fun unpostedBankMessages(bankId: String): List<Pair<String, String>> {
        val senders = messagePatternStore.load().banks.singleOrNull { it.bankId == bankId }?.senders?.toSet().orEmpty()
        if (senders.isEmpty()) return emptyList()
        val since = java.time.Instant.now().minus(java.time.Duration.ofDays(180))
        return rawSmsRepository.getByIds(rawSmsRepository.listIdsByReceivedAt())
            .filter { it.sender in senders && !it.receivedAt.isBefore(since) && !financialTransactionRepository.isRawSmsLinked(it.id) }
            .sortedByDescending { it.receivedAt }
            .map { it.sender to it.body }
    }

    suspend fun reparseAllStoredEvents(): ReparseAllStoredEventsResult =
        storedSmsReprocessor.reprocessAll()

    @Volatile internal var shutdownStage: String = "OPEN"
        private set
    internal val startupCancelled: Boolean get() = startupMaintenanceJob?.isCancelled == true

    @Synchronized fun close() {
        if (shutdownStage == "CLOSED") return
        shutdownStage = "STARTUP_DRAINING"
        // Room cancellation can finish the coroutine before its first SQLite connection opens.
        // Drain startup normally so close cannot take the write lock during that callback.
        runBlocking(Dispatchers.IO) {
            startupMaintenanceJob?.join()
        }
        // Release readers that were waiting for startup before draining their service mutexes.
        startupMaintenanceOutcome.value = StartupMaintenanceOutcome.BLOCKED
        shutdownStage = "ANALYTICS_DRAINING"
        stopAnalytics()
        shutdownStage = "LEARNING_DRAINING"
        interpretationService?.close()
        shutdownStage = "APPLICATION_DRAINING"
        // The automatic review listens for completions forever; it must stop or the drain below never ends.
        autoReviewJob?.cancel()
        runBlocking(Dispatchers.IO) {
            applicationJob.complete()
            applicationJob.join()
        }
        // WorkManager jobs outlive applicationScope; finish admitted work before closing their stores.
        runBlocking(Dispatchers.IO) {
            databaseAccessGate.retireAndDrain()
        }
        shutdownStage = "DATABASE_CLOSING"
        database.close()
        startupMaintenanceOutcome.value = StartupMaintenanceOutcome.BLOCKED
        shutdownStage = "CLOSED"
    }

    val databaseBackupService: DatabaseBackupService by lazy {
        DatabaseBackupService(
            appContext = appContext,
            database = database,
            closeDatabase = { database.close() },
            databaseAccessGate = databaseAccessGate,
            appVersionName = BuildConfig.VERSION_NAME,
            appLogService = appLogService,
            restartProcess = restartAfterRestore,
            // The restored ledger may come from an older version: it is corrected once, like an updated one.
            beforeImportedInstall = {
                appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).edit().remove(HISTORY_CORRECTED).remove(WAITING_READ_WITH)
                    .remove(HISTORY_FAILURES).remove(HISTORY_STARTS_BEFORE).remove(HISTORY_COPY).remove(PAY_LATER_READ).remove(LEARNED_BANKS_READ)
                    .remove(UPDATE_COPY_VERSION).remove(UPDATE_COPY).remove(UPDATE_WENT_BACK).commit()
            },
            // What uploaded statements did is about the ledger that left; uploaded again, they match this one line for line.
            afterInstalled = { statementJournal.clear() },
            beforeValidatedInstall = {
                stopAnalytics()
                interpretationService?.invalidateForRestore()
                com.baraa.masroof.application.analytics.AnalyticsNotifications.clear(appContext)
            },
        )
    }

    val githubTokenRepository: com.baraa.masroof.application.update.GitHubTokenRepository =
        SharedPrefsGitHubTokenRepository(
            prefs = appContext.getSharedPreferences(
                SharedPrefsGitHubTokenRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
            encryptor = AndroidKeystoreGitHubTokenEncryptor(),
        )

    val pendingUpdateStore: PendingUpdateStore by lazy {
        PendingUpdateStore(
            appContext.getSharedPreferences(
                PendingUpdateStore.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )
    }

    val updateCheckPreferencesRepository: UpdateCheckPreferencesRepository by lazy {
        UpdateCheckPreferencesRepository(
            appContext.getSharedPreferences(
                UpdateCheckPreferencesRepository.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
        )
    }

    val appUpdateService: AppUpdateService by lazy {
        AppUpdateService(
            context = appContext,
            tokenRepository = githubTokenRepository,
            releaseClient =
                GitHubReleaseClient(
                    httpClient = updateHttpClient,
                    owner = BuildConfig.GITHUB_OWNER,
                    repo = BuildConfig.GITHUB_REPO,
                ),
            updateChecker = UpdateChecker(installedVersionCode = BuildConfig.VERSION_CODE),
            preferencesRepository = updateCheckPreferencesRepository,
            appLogService = appLogService,
        )
    }

    val updateCheckCoordinator: UpdateCheckCoordinator by lazy {
        UpdateCheckCoordinator(
            appUpdateService = appUpdateService,
            pendingUpdateStore = pendingUpdateStore,
            preferencesRepository = updateCheckPreferencesRepository,
            appLogService = appLogService,
        )
    }

    val apkInstaller: ApkInstaller by lazy {
        ApkInstaller(appContext)
    }

    private val transferIntegrityRepairCoordinator: TransferIntegrityRepairCoordinator by lazy {
        TransferIntegrityRepairCoordinator(
            prefs = appContext.getSharedPreferences(
                MaintenancePreferences.PREFS_NAME,
                Context.MODE_PRIVATE,
            ),
            appLogService = appLogService,
            repairStoredTransfers = {
                val report = transactionReconciliationService.repairLegacyTransfersDetailed()
                reviewQueueUpdater.applyReport(report)
                TransferIntegrityRepairResult(failedCount = report.summary.failed)
            },
            completionSignal = maintenanceCompletionSignal,
        )
    }

    /** Emits when background maintenance changed stored data; open screens reload on it. */
    val maintenanceCompletionSignal: MaintenanceCompletionSignal = MaintenanceCompletionSignal()

    private val startupMaintenance: StartupMaintenance by lazy {
        StartupMaintenance(transferIntegrityRepair = transferIntegrityRepairCoordinator)
    }

    private val startupMaintenanceOutcome = kotlinx.coroutines.flow.MutableStateFlow<StartupMaintenanceOutcome?>(null)
    private var startupMaintenanceJob: Job? = null

    /**
     * Startup releases financial UI only after correctness-blocking maintenance succeeds.
     */
    val interpretationProvenanceWorkflow by lazy { com.baraa.masroof.application.interpretation.InterpretationProvenanceWorkflow(effectiveParsedEventProvider, reviewRepository,
        feedback = { interpretationService?.feedbackStatus(it) }) }
    val learningInsightsWorkflow by lazy { com.baraa.masroof.application.interpretation.LearningInsightsWorkflow(
        interpretationService, parsedEventRepository, financialTransactionRepository, reviewRepository) }
    val messageReviewWorkflow by lazy { com.baraa.masroof.application.interpretation.MessageReviewWorkflow(
        userFacingReviewRepository, rawSmsRepository, parsedEventRepository) }

    private val analyticsDelegate = lazy { com.baraa.masroof.application.analytics.AnalyticsWorkflow(this, appContext) }
    val analytics get() = analyticsDelegate.value
    fun stopAnalytics() { if (analyticsDelegate.isInitialized()) analytics.close() }
    fun runStartupMaintenance() {
        startupMaintenanceJob = applicationScope.launch {
            val outcome = runStartupMaintenanceAttempt()
            startupMaintenanceOutcome.value = outcome
            if (outcome == StartupMaintenanceOutcome.READY) {
                runPostStartupBackgroundWork()
            }
        }
    }

    /**
     * Retry a previously blocked startup maintenance attempt from the gated UI. The work runs in the
     * application scope, so a rotation that cancels the caller does not stop it between repair and rescheduling.
     */
    suspend fun retryStartupMaintenance(): StartupMaintenanceOutcome = applicationScope.async {
        val outcome = runStartupMaintenanceAttempt()
        startupMaintenanceOutcome.value = outcome
        if (outcome == StartupMaintenanceOutcome.READY) {
            runPostStartupBackgroundWork()
        }
        outcome
    }.await()

    private suspend fun runStartupMaintenanceAttempt(): StartupMaintenanceOutcome =
        try {
            startupMaintenance.runBlockingPhase().also { outcome ->
                if (outcome == StartupMaintenanceOutcome.READY) confirmedLoanPaymentsWorkflow.recoverConfirmedHistory()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogService.warn(
                AppLogCategories.PARSE,
                "Blocking startup maintenance failed: ${e.javaClass.simpleName}",
            )
            StartupMaintenanceOutcome.BLOCKED
        }

    private suspend fun runPostStartupBackgroundWork() {
        interpretationService?.startLearning(database.invalidationTracker)
        analytics.start()
        liveSmsIntake.schedulePendingProcessing()
        // Before anything that waits for the network: the owner may leave while it does.
        if (autoReviewEnabled && _ledgerWork.value == com.baraa.masroof.application.maintenance.LedgerWork.UPDATING) keepRunningInBackground()
        enrichExchangeRatesBestEffort()
        startAutoReview()
    }

    private val autoReviewStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Instrumented journeys that seed their own review queue turn the background pass off before startup. */
    @Volatile var autoReviewEnabled: Boolean = true
    @Volatile private var autoReviewJob: kotlinx.coroutines.Job? = null

    /** One pass now, then one after each batch of processing or maintenance that changed stored data. */
    private fun startAutoReview() {
        if (!autoReviewEnabled || !autoReviewStarted.compareAndSet(false, true)) return
        autoReviewJob = applicationScope.launch {
            // Finishing one writes the ledger too, so what is kept before this version's changes is kept first.
            if (startupFinancialReady()) keepLedgerBeforeUpdateChanges()
            // An upload the app stopped in the middle of is finished or dropped before anything reads the ledger again.
            proof("statement-recovery", Unit) { statementUploads.recover() }
            historyPass()
            maintenanceCompletionSignal.completions.conflate().collect {
                kotlinx.coroutines.delay(AUTO_REVIEW_SETTLE_MS)
                runAutoReviewBestEffort()
            }
        }
    }

    private val commitmentSources by lazy {
        com.baraa.masroof.application.commitment.CommitmentSources(commitmentRepository, financialTransactionRepository)
    }

    private val historyCorrection by lazy {
        com.baraa.masroof.application.maintenance.HistoryCorrection(
            rawMessages = rawSmsRepository, parsed = parsedEventRepository, reviews = reviewRepository, corrections = userCorrectionRepository,
            transactions = financialTransactionRepository, commitments = commitmentRepository, retries = processingRetryRepository,
            upgradeRules = { databaseAccessGate.withExclusiveAccess { messagePatternStore.upgradeBuiltInRules(bundledPatternBanks) } },
            readAgain = processStoredSmsUseCase::rereadForCorrection,
            discoverOwnership = { discoverFromStoredEvents() },
            reconcileAll = {
                transactionReconciliationService.reconcileStoredEventsDetailed().also {
                    FinancialTransactionEvidenceSyncer.syncMerchants(financialTransactionRepository.listAll(), parsedEventRepository.listAll(), financialTransactionRepository)
                }
            },
            updateReviews = { report -> reviewWorkflowService.completeReconciliation(report) },
            inTransaction = { work -> withDatabaseTransaction(work) },
            heldByStatement = { statementUploads.heldRawSmsIds() },
        )
    }

    /** One pass at a time, whoever asks for it; a statement is applied or taken back under it too, never beside a correction. */
    private val historyLock = kotlinx.coroutines.sync.Mutex()

    /** In memory only: a process that ends with it raised, and did not crash, leaves no trace. */
    @Volatile private var correctingHistory = false

    private val _ledgerWork = kotlinx.coroutines.flow.MutableStateFlow(if (historyCorrectionDue()) com.baraa.masroof.application.maintenance.LedgerWork.UPDATING
        else com.baraa.masroof.application.maintenance.LedgerWork.NONE)
    val ledgerWork: kotlinx.coroutines.flow.StateFlow<com.baraa.masroof.application.maintenance.LedgerWork> = _ledgerWork

    private fun historyCorrectionDue(): Boolean = onboardingPreferencesRepository.isOnboardingCompleted() &&
        appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).getInt(HISTORY_CORRECTED, 0) < HISTORY_CORRECTION_VERSION

    private fun historyFailures(preferences: android.content.SharedPreferences): Int =
        // Kept with the version it counts: a later correction starts from none.
        preferences.getString(HISTORY_FAILURES, null)?.split(':')?.takeIf { it.first() == HISTORY_CORRECTION_VERSION.toString() }?.last()?.toIntOrNull() ?: 0

    private fun countHistoryFailure() {
        val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
        preferences.edit().putString(HISTORY_FAILURES, "$HISTORY_CORRECTION_VERSION:${historyFailures(preferences) + 1}").commit()
    }

    /** The process is going down with an uncaught error. One that ends a correction counts, like an error it caught itself. */
    fun onCrash() {
        if (!correctingHistory) return
        correctingHistory = false
        countHistoryFailure()
    }

    /** Many movements are changing at once: what is worked out from the whole ledger waits for the end of it. */
    internal val ledgerPassRunning: Boolean get() = ledgerPasses.get() > 0
    private val ledgerPasses = java.util.concurrent.atomic.AtomicInteger()

    private suspend fun <T> ledgerPass(pass: suspend () -> T): T {
        ledgerPasses.incrementAndGet()
        try { return pass() } finally {
            if (ledgerPasses.decrementAndGet() == 0) com.baraa.masroof.engine.bank.interpretation.ReadingMemory.release()
        }
    }

    private suspend fun historyPass() = historyLock.withLock { ledgerPass {
        correctHistoryAfterUpdateBestEffort()
        readLearnedBanksBestEffort()
        rereadWaitingAfterUpdateBestEffort()
        runAutoReviewBestEffort()
        // Only now is a waiting message one that waits for the owner.
        settleHistory()
    } }

    /** The owner opened the app again: a correction an error stopped is tried now, not only when the process starts. */
    fun retryHistoryCorrection() {
        if (!_ledgerWork.compareAndSet(com.baraa.masroof.application.maintenance.LedgerWork.RETRY, com.baraa.masroof.application.maintenance.LedgerWork.UPDATING)) return
        keepRunningInBackground()
        applicationScope.launch { historyPass() }
    }

    /** Leaving the app must not stop the correction. Without the system's help it still runs while the app is open. */
    private fun keepRunningInBackground() {
        try {
            com.baraa.masroof.application.maintenance.HistoryCorrectionWorker.enqueue(WorkManager.getInstance(appContext))
        } catch (e: Exception) {
            appLogService.warn(AppLogCategories.TRANSACTION, "History correction only while open: ${e.javaClass.simpleName}")
        }
    }

    private fun settleHistory() {
        val due = historyCorrectionDue()
        val gaveUp = due && historyFailures(appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)) >= HISTORY_MAX_FAILURES
        val waited = _ledgerWork.value.countsWait
        _ledgerWork.value = when {
            gaveUp -> com.baraa.masroof.application.maintenance.LedgerWork.GAVE_UP
            due -> com.baraa.masroof.application.maintenance.LedgerWork.RETRY
            else -> com.baraa.masroof.application.maintenance.LedgerWork.NONE
        }
        // Screens loaded while it ran showed nothing waiting; they count again now.
        if (waited) maintenanceCompletionSignal.notifyCompleted()
    }

    /**
     * [change] on a ledger whose correction is over: done, or given up after its failures. One that is still due is made
     * first, under the lock every correction takes: a statement compared with movements that are about to change would
     * say the wrong thing about them.
     */
    private suspend fun <T> onCorrectedLedger(change: suspend () -> T): T = historyLock.withLock {
        while (historyCorrectionDue()) {
            val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
            val failures = historyFailures(preferences)
            if (failures >= HISTORY_MAX_FAILURES) break
            // Stopped without an error of its own (no room for the copy, a start that is not over): nothing may be applied yet.
            check(correctHistoryAfterUpdateBestEffort() || historyFailures(preferences) > failures) { "The correction after the update is not over" }
        }
        if (_ledgerWork.value == com.baraa.masroof.application.maintenance.LedgerWork.RETRY) settleHistory()
        // What stands beside a line he added by hand is noted before the statement's changes let more messages be read.
        statementLinesCovered.observe()
        change()
    }

    /**
     * Once after an update that changed how messages are read or posted ([com.baraa.masroof.application.maintenance.HistoryCorrection]).
     * The mark is saved last: a pass that stopped starts over the next time the app is opened. Returns whether it ran to its end.
     *
     * Only an error or a crash counts as a failure. A start that ended in the middle, because the owner closed the app or the
     * system needed its memory, says nothing about the correction, so it is never what makes the app give up.
     */
    internal suspend fun correctHistoryAfterUpdateBestEffort(): Boolean {
        if (!startupFinancialReady() || !onboardingPreferencesRepository.isOnboardingCompleted()) return false
        val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
        if (!preferences.getBoolean(PAY_LATER_READ, false) && readPayLaterHistory()) preferences.edit().putBoolean(PAY_LATER_READ, true).commit()
        if (preferences.getInt(HISTORY_CORRECTED, 0) >= HISTORY_CORRECTION_VERSION) return false
        val failures = historyFailures(preferences)
        if (failures >= HISTORY_MAX_FAILURES) {
            appLogService.warn(AppLogCategories.TRANSACTION, "History correction after update failed $failures times: the old movements stay")
            if (!autoReviewStarted.get()) settleHistory()
            return false
        }
        return try {
            keepLedgerBeforeCorrection(preferences)
            correctingHistory = true
            messagePatternsWorkflow.load()
            statementLinesCovered.observe()
            val result = messagePatternStore.readingOnce { historyCorrection.run() }
            correctingHistory = false
            enrichExchangeRatesBestEffort()
            preferences.edit().putInt(HISTORY_CORRECTED, HISTORY_CORRECTION_VERSION).remove(HISTORY_FAILURES).remove(HISTORY_STARTS_BEFORE).commit()
            appLogService.info(AppLogCategories.TRANSACTION, "History corrected after update: read=${result.reread} rebuilt=${result.rebuilt} " +
                "kept=${result.kept} heldMillis=${result.heldMillis}")
            if (!autoReviewStarted.get()) settleHistory()
            maintenanceCompletionSignal.notifyCompleted()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // The old movements still stand; it is tried again. A database that is closing for a restart is no failure, and
            // neither is a copy that found no room. Anything else counts, also what is thrown on and ends the process.
            val failed = correctingHistory && e !is com.baraa.masroof.data.room.DatabaseRestartRequiredException
            correctingHistory = false
            if (failed) countHistoryFailure()
            if (e !is Exception && e !is OutOfMemoryError) throw e
            appLogService.warn(AppLogCategories.TRANSACTION, "History correction after update stopped: ${e.javaClass.simpleName}")
            if (!autoReviewStarted.get()) settleHistory()
            false
        } finally {
            correctingHistory = false
        }
    }

    /**
     * The ledger and the message formats as the older version left them, kept once in the app's own storage before
     * anything changes them. A failure stops the correction: it never starts without a way back.
     */
    private suspend fun keepLedgerBeforeCorrection(preferences: android.content.SharedPreferences) {
        val name = preferences.getString(HISTORY_COPY, null) ?: "v$HISTORY_CORRECTION_VERSION-${clock.now().toEpochMilli()}".also {
            check(preferences.edit().putString(HISTORY_COPY, it).commit())
        }
        databaseBackupService.keepLedgerCopy(java.io.File(ledgerCopies, name), listOf(java.io.File(appContext.filesDir, "message-patterns/definitions.json")))
    }

    /** What the automatic passes keep beside the ledger; the copy before an update's changes carries them too. */
    private val filesBesideLedger: List<java.io.File> get() = listOf(java.io.File(appContext.filesDir, "auto-review/decisions.json"), java.io.File(appContext.filesDir, "statements/journal.json"))

    /**
     * Before this version's own changes to an existing ledger (waiting messages read again, a bank's one account set up,
     * salaries corrected), all of it is kept once. False when it could not be: then none of them starts, and the next
     * pass tries again.
     */
    private suspend fun keepLedgerBeforeUpdateChanges(): Boolean = updateCopyLock.withLock {
        val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
        if (preferences.getInt(UPDATE_COPY_VERSION, 0) >= UPDATE_CHANGES_VERSION) return true
        try {
            if (financialTransactionRepository.listAll().isNotEmpty()) {
                // The copy an earlier version made is the ledger of that day, not the one this version is about to change.
                val name = preferences.getString(UPDATE_COPY, null)?.takeIf { it.startsWith("u$UPDATE_CHANGES_VERSION-") } ?: "u$UPDATE_CHANGES_VERSION-${clock.now().toEpochMilli()}".also {
                    check(preferences.edit().putString(UPDATE_COPY, it).commit())
                }
                databaseBackupService.keepLedgerCopy(java.io.File(ledgerCopies, name), listOf(java.io.File(appContext.filesDir, "message-patterns/definitions.json")) + filesBesideLedger, withBalances = true)
            }
            preferences.edit().putInt(UPDATE_COPY_VERSION, UPDATE_CHANGES_VERSION).commit()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogService.warn(AppLogCategories.TRANSACTION, "The ledger could not be kept before the update's changes: ${e.javaClass.simpleName}")
            false
        }
    }
    private val updateCopyLock = kotlinx.coroutines.sync.Mutex()

    /** The [UPDATE_CHANGES_VERSION] he went back from; a correction that was already there then is not made again by a later version. */
    private fun updateTakenBack(): Int = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).getInt(UPDATE_WENT_BACK, 0)

    private fun wentBackFromUpdate(): Boolean = updateTakenBack() >= UPDATE_CHANGES_VERSION

    private fun ledgerBeforeUpdateChanges(): java.io.File? = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).getString(UPDATE_COPY, null)
        ?.let { java.io.File(ledgerCopies, it) }?.takeIf { java.io.File(it, MasroofDatabase.NAME).isFile }

    /** The ledger kept before the correction: when it was kept, and how many movements were made since. */
    class OlderLedger(val directory: java.io.File, val keptAt: java.time.Instant, val movementsSince: Int)

    suspend fun olderLedger(): OlderLedger? {
        val copy = ledgerBeforeCorrection() ?: return null
        // The name is the version and the moment it was made.
        val keptAt = java.time.Instant.ofEpochMilli(copy.name.substringAfterLast('-').toLongOrNull() ?: java.io.File(copy, MasroofDatabase.NAME).lastModified())
        return OlderLedger(copy, keptAt, financialTransactionRepository.listAll().count { it.occurredAt.isAfter(keptAt) })
    }

    /** The copy kept before the correction of this ledger, while it is still there and the correction was done. */
    fun ledgerBeforeCorrection(): java.io.File? {
        // The newest way back comes first; the one before the correction is there again after it.
        ledgerBeforeUpdateChanges()?.let { return it }
        val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
        if (preferences.getInt(HISTORY_CORRECTED, 0) < HISTORY_CORRECTION_VERSION) return null
        return preferences.getString(HISTORY_COPY, null)?.let { java.io.File(ledgerCopies, it) }?.takeIf { java.io.File(it, MasroofDatabase.NAME).isFile }
    }

    /**
     * Puts back the ledger and the message formats as they were before the correction, and restarts. The correction is
     * not done again by itself. Messages that arrived since are read again from the inbox, like after any gap.
     */
    suspend fun returnToLedgerBeforeCorrection(): com.baraa.masroof.application.backup.BackupImportOutcome {
        val copy = ledgerBeforeCorrection() ?: return com.baraa.masroof.application.backup.BackupImportOutcome.Failed
        if (copy == ledgerBeforeUpdateChanges()) return databaseBackupService.returnToLedgerCopy(copy) {
            for (file in filesBesideLedger) java.io.File(copy, file.name).let { kept -> if (kept.isFile) kept.copyTo(file, overwrite = true) else file.delete() }
            appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).edit().remove(UPDATE_COPY).putInt(UPDATE_WENT_BACK, UPDATE_CHANGES_VERSION).commit()
        }
        return databaseBackupService.returnToLedgerCopy(copy) {
            appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE).edit().remove(HISTORY_COPY).commit()
        }
    }

    /** Never backed up by Android and never exported. */
    internal val ledgerCopies: java.io.File get() = java.io.File(appContext.noBackupFilesDir, "ledger-before-correction")

    /** Tamara's and Tabby's messages are not stored with the bank messages, so their older orders are read from the inbox. Returns whether it was read. */
    private fun readPayLaterHistory(): Boolean {
        return try {
            for (row in smsDataSource.queryInbox(null)) if (row is com.baraa.masroof.sms.datasource.InboxRow.Valid)
                payLaterIntake.offer(row.record.sender, row.record.body, row.record.receivedAt)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without permission to the inbox it is tried again at the next start.
            appLogService.warn(AppLogCategories.SCAN, "Pay-later history not read: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * The messages of a bank this version is the first to read were never stored, so its older ones are read from the inbox
     * once, from the day the ledger starts. The automatic pass that follows gives them the lines a statement of that bank
     * already added ([com.baraa.masroof.application.statement.StatementUploads.meetLateMessages]), so nothing counts twice.
     * The mark is saved last: without permission, or stopped in the middle, it is read again at the next start.
     */
    internal suspend fun readLearnedBanksBestEffort() {
        if (!startupFinancialReady() || !onboardingPreferencesRepository.isOnboardingCompleted() || updateTakenBack() >= LEARNED_BANKS_SINCE) return
        val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
        val read = preferences.getStringSet(LEARNED_BANKS_READ, null).orEmpty()
        val banks = BANKS_LEARNED_LATER - read
        if (banks.isEmpty()) return
        try {
            val start = rawSmsRepository.listIdsByReceivedAt().firstOrNull()?.let { rawSmsRepository.getById(it) }?.receivedAt
            if (start != null) {
                if (!keepLedgerBeforeUpdateChanges()) return
                // A line he added by hand before is noted first: the message that tells of it takes its place.
                statementLinesCovered.observe()
                val result = messagePatternStore.readingOnce { historicalSmsScanner.scan(receivedAfter = start, bankScopes = banks.mapTo(hashSetOf(), ::Bank), readPayLater = false) }
                // Stored by a reading that was stopped before anything was worked out from them.
                if (result.duplicates > 0) refreshDerivedState()
                if (result.inserted + result.duplicates > 0) maintenanceCompletionSignal.notifyCompleted()
                val incomplete = result.failed > 0 || result.failure is com.baraa.masroof.application.sms.SmsScanFailure.PermissionDenied ||
                    result.failure is com.baraa.masroof.application.sms.SmsScanFailure.ProviderError
                if (incomplete) {
                    appLogService.warn(AppLogCategories.SCAN, "Older messages of a new bank not all read: tried again at the next start")
                    return
                }
            }
            preferences.edit().putStringSet(LEARNED_BANKS_READ, read + banks).commit()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogService.warn(AppLogCategories.SCAN, "Older messages of a new bank not read: ${e.javaClass.simpleName}")
        }
    }

    /**
     * An update may bring formats that read messages already waiting. Only those are read again, once per update and in
     * the background: never a message the user decided or corrected, never one that already counts. It starts over if it
     * was interrupted, because the mark is saved last and reading a message twice changes nothing.
     */
    internal suspend fun rereadWaitingAfterUpdateBestEffort() {
        if (!startupFinancialReady() || !onboardingPreferencesRepository.isOnboardingCompleted()) return
        try {
            messagePatternsWorkflow.load()
            val preferences = appContext.getSharedPreferences(AUTO_REVIEW_PREFS, Context.MODE_PRIVATE)
            val current = com.baraa.masroof.engine.bank.interpretation.RuleInterpreter.VERSION + ":" +
                com.baraa.masroof.engine.bank.patterns.PatternFactInterpreter(
                    com.baraa.masroof.engine.bank.patterns.MessagePatternConfiguration(banks = bundledPatternBanks)).fingerprint
            if (preferences.getString(WAITING_READ_WITH, null) == current || wentBackFromUpdate()) return
            if (!keepLedgerBeforeUpdateChanges()) return
            // One that was posted once and is unread since has no question open, and nothing else would ever read it again.
            val settledOnce = reviewRepository.listAll().filter { it.resolutionKind == com.baraa.masroof.domain.model.ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED }
            val waiting = (reviewRepository.listRequired().filter { it.resolutionKind == null } + settledOnce).filter { it.kind == com.baraa.masroof.domain.model.ReviewKind.NEEDS_REVIEW &&
                it.reasons.none(com.baraa.masroof.domain.model.ExplicitBankSelection::isSelection) }.map { it.rawSmsId }
            val corrected = userCorrectionRepository.listForRawSmsIds(waiting).mapTo(hashSetOf()) { it.targetRawSmsId }
            val unread = parsedEventRepository.listByRawSmsIds(waiting).filter { it.event.parseStatus == com.baraa.masroof.domain.model.ParseStatus.REVIEW_REQUIRED }
                .map { it.event.rawSmsId }.filter { it !in corrected && !financialTransactionRepository.isRawSmsLinked(it) }
            if (unread.isNotEmpty()) ledgerPass { messagePatternStore.readingOnce { storedSmsReprocessor.reprocess(unread) } }
            preferences.edit().putString(WAITING_READ_WITH, current).apply()
            if (unread.isNotEmpty()) maintenanceCompletionSignal.notifyCompleted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The mark is not saved, so the next start tries again.
            appLogService.warn(AppLogCategories.REVIEW, "Reading waiting messages after an update stopped: ${e.javaClass.simpleName}")
        }
    }

    internal suspend fun runAutoReviewBestEffort() {
        if (!startupFinancialReady() || !keepLedgerBeforeUpdateChanges()) return
        try {
            autoReviewWorkflow.runPass()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // An automatic pass never blocks the user; the next completion tries again.
            appLogService.warn(AppLogCategories.REVIEW, "Auto review pass failed: ${e.javaClass.simpleName}")
        }
    }

    private val missedSmsCatchUpScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Once per process, when the user opens the app ready to use: only a user launch brings a stopped app back. */
    fun scheduleMissedSmsCatchUp() {
        if (!onboardingPreferencesRepository.isOnboardingCompleted() || !missedSmsCatchUpScheduled.compareAndSet(false, true)) return
        applicationScope.launch { liveSmsIntake.scheduleMissedSmsCatchUp() }
    }

    private suspend fun enrichExchangeRatesBestEffort() {
        try {
            if (exchangeRateEnrichmentWorkflow.enrichPending().persisted > 0) maintenanceCompletionSignal.notifyCompleted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogService.warn(AppLogCategories.TRANSACTION, "Exchange-rate enrichment failed: ${e.javaClass.simpleName}")
        }
    }

    /** Test barrier: initial pending scheduling must finish before a capture halt is armed. */
    suspend fun awaitPostStartupBackgroundWorkForTesting() {
        checkNotNull(startupMaintenanceJob) { "Startup maintenance has not been launched" }.join()
    }

    /** Background financial writes wait for, and require, a successful integrity repair. */
    private suspend fun startupFinancialReady(): Boolean = awaitStartupMaintenance() == StartupMaintenanceOutcome.READY

    /** Returns the safety outcome of the initial startup maintenance attempt. */
    suspend fun awaitStartupMaintenance(): StartupMaintenanceOutcome =
        startupMaintenanceOutcome.filterNotNull().first().let {
            if (shutdownStage == "OPEN") it else StartupMaintenanceOutcome.BLOCKED
        }
}

/** Lets a burst of processing finish before one automatic review pass reads the queue. */
private const val AUTO_REVIEW_SETTLE_MS = 2_000L

/** `blockedPatterns` key of a biller the user said does not pay his financing; it is never learned again. */
private const val LEARNED_BILLER_PREFIX = "biller|"

/** `blockedPatterns` key of a message whose join with another the user undid. */
private const val JOIN_PREFIX = "join|"

private const val AUTO_REVIEW_PREFS = "auto_review"

/** The last [HISTORY_CORRECTION_VERSION] this ledger went through. */
private const val HISTORY_CORRECTED = "history_corrected"

/** `version:count` of the times an error stopped a correction. */
private const val HISTORY_FAILURES = "history_correction_failures"
private const val HISTORY_MAX_FAILURES = 3

/**
 * 0.4.0 counted every start here, so closing the app three times made it give up. The count is not read any more: such
 * a ledger is corrected after all, and one already corrected is not touched.
 */
private const val HISTORY_STARTS_BEFORE = "history_correction_attempts"

/** The folder of the copy kept before the correction of this ledger. */
private const val HISTORY_COPY = "history_correction_copy"

/** Raised when a version changes an existing ledger by itself outside the correction: the ledger is kept once before it. */
private const val UPDATE_CHANGES_VERSION = 3

/** The [UPDATE_CHANGES_VERSION] that brought each correction. */
private const val OWN_TRANSFERS_SINCE = 1
private const val LEARNED_BANKS_SINCE = 2

/** The last [UPDATE_CHANGES_VERSION] whose copy was made, or was not needed. */
private const val UPDATE_COPY_VERSION = "update_copy_version"

/** The folder of that copy. */
private const val UPDATE_COPY = "update_copy"

/** The last [UPDATE_CHANGES_VERSION] the owner took back. */
private const val UPDATE_WENT_BACK = "update_went_back"

/** Whether the inbox was read once for Tamara's and Tabby's older orders. */
private const val PAY_LATER_READ = "pay_later_history_read"

/**
 * Banks an update taught the app to read. Every bank that gets its first message formats after 0.4.6 belongs here: an
 * existing ledger never stored its messages, and without this only the next one would be seen.
 */
internal val BANKS_LEARNED_LATER = setOf("BANK_ALRAJHI")

/** The ones of [BANKS_LEARNED_LATER] whose older messages were read into this ledger. */
private const val LEARNED_BANKS_READ = "learned_banks_read"

/** Raised when a change of the reading or posting rules must also reach movements already posted. */
private const val HISTORY_CORRECTION_VERSION = 1

/** What read the waiting messages last: they are read again once when an update brings another engine or other formats. */
private const val WAITING_READ_WITH = "waiting_read_with"
