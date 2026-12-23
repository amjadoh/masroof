package com.baraa.masroof.bank.contract

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.application.ingestion.SmsIngestionResult
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.CardConfiguration
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardRole
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.LoanReference
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ReviewStatus
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone
import java.util.TreeMap

/**
 * The owner's private measurement. It runs only when `MASROOF_PRIVATE_SMS` names a local export of the phone's
 * messages (a JSON list of `from`, `date` in epoch milliseconds, `body`) and `MASROOF_PRIVATE_REPORT` names a file
 * outside this repository to write to; otherwise it does nothing. No message, name, account or amount is in this file.
 *
 * The messages go through the application itself, not a chain rebuilt here: one [AppContainer] with its shipped
 * patterns, pattern protection, ownership discovery, reconciliation, the review queue, the automatic review pass,
 * the account added from a transfer that carries the owner's name, and the Tamara and Tabby reader.
 *
 * The order is the phone's:
 * 1. the inbox import of the first run (`HistoricalSmsScanner`) for everything older than the last
 *    `MASROOF_PRIVATE_LIVE_DAYS` days (30 when not given);
 * 2. the first-run ownership step, standing in for what the owner ticks on the phone: every account, card and
 *    financing the import found on his side of a bank's own message is his, except those in
 *    `MASROOF_PRIVATE_NOT_MINE` (`BANK_ID=last4,...`, a relative's account or card that the same bank also reports);
 *    each card gets the type in `MASROOF_PRIVATE_CARDS` (`BANK_ID=last4:CREDIT|DEBIT|PREPAID,...`), else the type
 *    the app itself suggests from the card's messages, else debit; then the review queue refresh that step ends with;
 * 3. the bank account set-up screen's own workflow for each bank in `MASROOF_PRIVATE_ACCOUNTS`
 *    (`BANK_ID=last4,...`): that account receives the bank's messages that name none; then the automatic review
 *    passes until they settle;
 * 4. the remaining days one message at a time, oldest first, as they arrive live, and the automatic passes again.
 *
 * With `MASROOF_PRIVATE_LEDGER` naming a folder that holds a ledger an older version built from the same messages
 * (`masroof.db` and `definitions.json`), nothing is imported: that ledger is opened as after an update, the correction
 * pass runs, then the automatic passes, and the same report is written of what it became. Nothing is ticked or answered
 * for the owner there: what still asks him, on any screen, is counted under `asks`. `MASROOF_PRIVATE_GAVE_UP=1` first
 * puts that ledger where 0.4.0 left one it had given up correcting.
 *
 * With `MASROOF_PRIVATE_STATEMENTS` naming a folder of the owner's statement files, they are then uploaded together
 * through the app's own upload, the report is written of what the ledger became, and beside it: what each file proved,
 * what was added, corrected and left, how long it took, and whether a second upload changes anything.
 *
 * With `MASROOF_PRIVATE_FACTS` naming a table of what his banks show now, it is uploaded after them.
 *
 * The report says, for each bank and month, what came in, what went out, what moved between the owner's own
 * containers, what paid a commitment, what is doubtful, and what was read but reached no movement; then what still
 * asks the owner, the accounts and cards (bank and last four only), the commitments with their dates, the pay-later
 * schedules and each account's balance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FiveBankPrivateMeasureTest {
    @Test
    fun privateMessages_reportIncomeSpendingOwnTransfersAndDoubtfulPerBankAndMonth() {
        val source = System.getenv("MASROOF_PRIVATE_SMS")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile } ?: return
        val target = System.getenv("MASROOF_PRIVATE_REPORT")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        val repository = generateSequence(File("").absoluteFile) { it.parentFile }.firstOrNull { File(it, ".git").exists() }
        assertFalse("The report must be written outside the repository",
            repository != null && target.absoluteFile.toPath().normalize().startsWith(repository.toPath()))
        val accounts = System.getenv("MASROOF_PRIVATE_ACCOUNTS").orEmpty().split(',').mapNotNull { pair ->
            val (bank, last4) = pair.split('=').map(String::trim).takeIf { it.size == 2 } ?: return@mapNotNull null
            bank to last4
        }.toMap()
        val notMine = System.getenv("MASROOF_PRIVATE_NOT_MINE").orEmpty().split(',').map { it.trim().replace('=', ':') }.filter { it.isNotEmpty() }.toSet()
        val cardTypes = System.getenv("MASROOF_PRIVATE_CARDS").orEmpty().split(',').mapNotNull { entry ->
            val (card, type) = entry.trim().split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
            card.replace('=', ':') to (CardType.entries.firstOrNull { it.name == type } ?: return@mapNotNull null)
        }.toMap()
        val liveDays = System.getenv("MASROOF_PRIVATE_LIVE_DAYS")?.trim()?.toLongOrNull() ?: 30L
        val messages = Json.parseToJsonElement(source.readText(Charsets.UTF_8).removePrefix("\uFEFF")).jsonArray
            .map { it.jsonObject }
            .map { ProviderSmsRecord(null, it.getValue("from").jsonPrimitive.content, it.getValue("body").jsonPrimitive.content,
                Instant.ofEpochMilli(it.getValue("date").jsonPrimitive.long)) }
            .filter { it.sender.isNotBlank() && it.body.isNotEmpty() }
            .sortedBy { it.receivedAt }
        if (messages.isEmpty()) return

        val zoneBefore = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE))
        val host = ApplicationProvider.getApplicationContext<Context>()
        // The real messages live only in this folder while the test runs.
        val storage = File(host.filesDir, STORAGE)
        storage.deleteRecursively()
        val inbox = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> =
                messages.asSequence().filter { receivedAfter == null || it.receivedAt >= receivedAfter }.map { InboxRow.Valid(it) }
        }
        val context = TestStorageContext(host, STORAGE)
        val older = System.getenv("MASROOF_PRIVATE_LEDGER")?.takeIf { it.isNotBlank() }?.let(::File)
        // A ledger kept whole at the end of an earlier run (`MASROOF_PRIVATE_KEEP_AFTER`) comes with its own settings too.
        val whole = older != null && File(older, "prefs").isDirectory
        if (older != null && whole) File(older, "prefs").copyRecursively(preferenceFiles(host), overwrite = true)
        if (older != null) {
            older.listFiles().orEmpty().filter { it.name.startsWith("masroof.db") }.forEach { it.copyTo(context.getDatabasePath(it.name), overwrite = true) }
            File(older, "definitions.json").copyTo(File(context.filesDir, "message-patterns/definitions.json"), overwrite = true)
            // A ledger a version with the correction already corrected comes with that version's own files and is not corrected again.
            File(older, "files").takeIf { it.isDirectory }?.copyRecursively(context.filesDir, overwrite = true)
        }
        if (older != null && !whole) {
            if (File(older, "corrected").exists()) context.getSharedPreferences("auto_review", Context.MODE_PRIVATE).edit().putInt("history_corrected", 1).commit()
            // The older version finished its own one-time repair on its first start; the files do not carry that mark.
            context.getSharedPreferences(com.baraa.masroof.application.maintenance.MaintenancePreferences.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putInt(com.baraa.masroof.application.maintenance.MaintenancePreferences.KEY_TRANSFER_INTEGRITY_REPAIR_VERSION,
                    com.baraa.masroof.application.maintenance.TransferIntegrityRepairCoordinator.CURRENT_VERSION).commit()
        }
        val backup = System.getenv("MASROOF_PRIVATE_BACKUP")?.takeIf { it.isNotBlank() }?.let(::File)
        if (backup != null) restoreBackup(host, context, inbox, backup, System.getenv("MASROOF_PRIVATE_BACKUP_CORRECT") == "1")
        val container = AppContainer(context, smsDataSourceOverride = inbox)
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            // The passes run here, at the points the phone runs them, so the result does not depend on timing.
            container.autoReviewEnabled = false
            runBlocking {
                if (older != null || backup != null) measureUpdated(container, messages, target)
                else measure(container, messages, OwnerSetUp(accounts, notMine, cardTypes), liveDays, target)
            }
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            storage.deleteRecursively()
            TimeZone.setDefault(zoneBefore)
        }
        assertTrue(target.isFile)
    }

    /**
     * `MASROOF_PRIVATE_BACKUP`: a backup the phone itself exported, its passphrase in the file `pw` beside it. It is put in
     * place by the app's own restore. A backup made after the correction is measured as it is, unless
     * `MASROOF_PRIVATE_BACKUP_CORRECT=1` asks for the correction again, to time it.
     */
    private fun restoreBackup(host: Context, context: Context, inbox: SmsDataSource, backup: File, correct: Boolean) {
        val container = AppContainer(context, smsDataSourceOverride = inbox, restartAfterRestore = {})
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = false
            runBlocking {
                container.runStartupMaintenance()
                assertEquals(StartupMaintenanceOutcome.READY, withTimeout(120_000) { container.awaitStartupMaintenance() })
                assertEquals(com.baraa.masroof.application.backup.BackupImportOutcome.SuccessNeedsRestart, container.databaseBackupService.importFrom(
                    android.net.Uri.fromFile(backup), File(backup.parentFile, "pw").readText().trim().toCharArray(), false))
            }
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
        }
        if (!correct) context.getSharedPreferences("auto_review", Context.MODE_PRIVATE).edit().putInt("history_corrected", 1).commit()
    }

    /** What the owner chooses on the phone; keys are `BANK_ID:last4`. */
    private class OwnerSetUp(val bankAccounts: Map<String, String>, val notMine: Set<String>, val cardTypes: Map<String, CardType>)

    /** Every account, card and financing found and not decided yet is the owner's, except what he said is not. */
    private suspend fun tickOwnership(container: AppContainer, owner: OwnerSetUp): String {
        val ownership = container.onboardingOwnershipWorkflow
        val found = ownership.loadSnapshot()
        for (candidate in found.accounts.filter { it.ownership == OwnershipStatus.UNKNOWN && it.discoveredFromSms }) {
            val account = AccountReference(candidate.bank, candidate.suffix)
            if ("${candidate.bank.id}:${candidate.suffix}" in owner.notMine) ownership.markAccountExternal(account) else ownership.confirmAccountOwned(account)
        }
        var suggestedTypes = 0
        var assumedDebit = 0
        for (candidate in found.cards.filter { it.ownership == OwnershipStatus.UNKNOWN && it.discoveredFromSms }) {
            val card = CardReference(candidate.bank, candidate.suffix)
            val key = "${candidate.bank.id}:${candidate.suffix}"
            if (key in owner.notMine) {
                ownership.markCardExternal(card)
                continue
            }
            ownership.confirmCardOwned(card)
            if (candidate.cardType != null) continue
            val type = owner.cardTypes[key] ?: container.settingsRegistryWorkflow.suggestedCardType(card)?.also { suggestedTypes++ }
                ?: CardType.DEBIT.also { assumedDebit++ }
            container.settingsRegistryWorkflow.configureCard(card, CardConfiguration(network = null, type = type,
                role = CardRole.STANDALONE.takeIf { type == CardType.CREDIT }))
        }
        for (loan in container.loanRegistryRepository.listAll().filter { it.ownership == OwnershipStatus.UNKNOWN }) {
            container.settingsRegistryWorkflow.confirmLoanOwned(LoanReference(loan.bank, loan.loanType))
        }
        return "accounts=${found.accounts.size} cards=${found.cards.size} card_types_suggested=$suggestedTypes card_types_assumed_debit=$assumedDebit"
    }

    private suspend fun measureUpdated(container: AppContainer, messages: List<ProviderSmsRecord>, target: File) {
        container.runStartupMaintenance()
        assertEquals(StartupMaintenanceOutcome.READY, withTimeout(120_000) { container.awaitStartupMaintenance() })
        container.onboardingPreferencesRepository.setOnboardingCompleted(true)
        val steps = TreeMap<String, String>()
        suspend fun posted() = container.financialTransactionRepository.let { all -> all.listRawSmsIdsForTransactions(all.listAll().map { it.id }) }
        val before = posted()
        steps["1_older_statement_lines"] = container.financialTransactionRepository.listAll().count { it.id.startsWith("statement:") }.toString()
        steps["1_older_movements"] = container.financialTransactionRepository.listAll().size.toString()
        if (System.getenv("MASROOF_PRIVATE_GAVE_UP") == "1") {
            // 0.4.0 counted three starts that were only closed, gave up, and went on to its automatic passes.
            container.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE).edit().putString("history_correction_attempts", "1:3").commit()
            steps["1_passes_after_giving_up"] = autoReview(container)
        }
        val started = System.nanoTime()
        steps["2_correction"] = container.correctHistoryAfterUpdateBestEffort().toString() + " seconds=" + (System.nanoTime() - started) / 1_000_000_000
        val waiting = System.nanoTime()
        container.rereadWaitingAfterUpdateBestEffort()
        steps["2_waiting_read_seconds"] = ((System.nanoTime() - waiting) / 1_000_000_000).toString()
        steps["3_refresh"] = refresh(container)
        steps["4_auto_review"] = autoReview(container)
        steps["4_doubtful"] = container.autoReviewWorkflow.standing().let { all -> "${all.size} " + all.filter { it.amount.currency == Currency.SAR }.fold(BigDecimal.ZERO) { sum, it -> sum + it.amount.amount } }
        steps["2_log"] = container.appLogService.readAll().map { it.message }.filter { "istory" in it }.joinToString("; ")
        steps["5_asks"] = asks(container)
        val gone = before - posted()
        val reviews = container.reviewRepository.listAll().associateBy { it.rawSmsId }
        val set = container.autoDecisionStore.load().records.filter { it.activeQuiet }.associate { it.rawSmsId to it.reason }
        steps["5_posted_before_not_after"] = "${gone.size}: " + container.parsedEventRepository.listByRawSmsIds(gone)
            .groupingBy { "${it.event.bank.id}/${it.event.messageFamily}/${it.event.parseStatus}/${reviews[it.event.rawSmsId]?.reasons?.joinToString("+")}/${set[it.event.rawSmsId]}" }.eachCount()
        steps["5_posted_after_not_before"] = (posted() - before).size.toString()
        // The ledger as this version leaves it, for measuring the next version from it.
        System.getenv("MASROOF_PRIVATE_LEDGER_KEEP")?.takeIf { it.isNotBlank() }?.let(::File)?.let { kept ->
            container.databaseBackupService.keepLedgerCopy(kept, listOf(File(container.applicationContext.filesDir, "message-patterns/definitions.json")))
            container.applicationContext.filesDir.copyRecursively(File(kept, "files"), overwrite = true)
            File(kept, "corrected").writeText("")
        }
        uploadStatements(container, steps)
        steps["9_asks_after_upload"] = asks(container)
        readInHisBanks(container, steps)
        steps["D_auto_review"] = autoReview(container)
        // `MASROOF_PRIVATE_CARD_LIMITS` (`BANK_ID:last4=limit,...`): what he typed on the card's own screen, which no backup carries.
        System.getenv("MASROOF_PRIVATE_CARD_LIMITS")?.split(',')?.filter { '=' in it }?.forEach { entry ->
            val (card, limit) = entry.split('=')
            val bank = com.baraa.masroof.domain.model.Bank.fromId(card.substringBefore(':'))
            container.cardCompanionWorkflow.setLimit(bank, card.substringAfter(':'), BigDecimal(limit))
            container.cardCompanionWorkflow.load(bank, card.substringAfter(':'), com.baraa.masroof.application.credit.CardCompanionWorkflow.SmsFacts())
        }
        val overview = container.dashboardService.loadCurrentOverview()
        steps["D_card_dues"] = (overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows).filter { it.source == com.baraa.masroof.application.dashboard.CommitmentDashboardSource.CREDIT_CARD }
            .map { "${it.amount.amount} ${it.expectedDate} ${it.status} estimate=${it.beforeStatement}" }.toString()
        steps["D_asks"] = asks(container)
        System.getenv("MASROOF_PRIVATE_KEEP_AFTER")?.takeIf { it.isNotBlank() }?.let(::File)?.let { kept ->
            kept.deleteRecursively()
            container.databaseBackupService.keepLedgerCopy(kept, listOf(File(container.applicationContext.filesDir, "message-patterns/definitions.json")))
            container.applicationContext.filesDir.copyRecursively(File(kept, "files"), overwrite = true)
            preferenceFiles(ApplicationProvider.getApplicationContext()).listFiles { file -> file.name.startsWith(STORAGE) }.orEmpty()
                .forEach { it.copyTo(File(kept, "prefs/${it.name}"), overwrite = true) }
        }
        report(container, messages, steps, emptyList(), target)
    }

    private fun preferenceFiles(host: Context) = File(host.dataDir, "shared_prefs")

    /** Everything a screen or a notification would ask him, by where it shows. */
    private suspend fun asks(container: AppContainer): String {
        val needs = container.autoReviewWorkflow.needsYou()
        val metrics = container.notificationCenterMetricsWorkflow
        val overview = container.dashboardService.loadCurrentOverview()
        val alerts = com.baraa.masroof.application.credit.CommitmentPaymentAlerts.alerts(overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows,
            overview.accountBalances, java.time.LocalDate.now(ZONE)).map { it.kind.name + it.payments.map { part -> part.key } }
        return listOf("needs_you" to needs.total,
            "home_formats" to com.baraa.masroof.presentation.patterns.PendingApprovals.count(container.messagePatternsWorkflow.catalog(), needs.askingFormats),
            "home_review" to overview.summary.reviewRequiredCount, "review_list" to container.reviewWorkflowService.listRequiredReviews().size,
            "bell_review" to metrics.requiredReviewCount(), "bell_cards" to metrics.unregisteredCardCount(), "bell_accounts" to metrics.unregisteredAccountCount(),
            "home_cards" to container.dashboardRegistryWorkflow.listUnknownCards().size,
            "settings_loans" to container.loanRegistryRepository.listAll().count { it.ownership == OwnershipStatus.UNKNOWN },
            "foreign_left_out" to overview.summary.excludedOtherCurrencyCount, "alerts" to alerts,
            "loans_late" to overview.loansOverview?.loans.orEmpty().sumOf { loan -> loan.dues.orEmpty().count { it.late } },
            "home_doubt_line" to (com.baraa.masroof.application.dashboard.DoubtfulMovements.total(overview.doubtfulMovements)?.amount ?: "none"),
            "home_statement_ask" to container.balanceDrift.find().map { "${it.bankId}:${it.difference}" },
            "home_shortfalls" to (overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows).count { it.source == com.baraa.masroof.application.dashboard.CommitmentDashboardSource.ACCOUNT_OVERDRAFT },
            "home_no_name_or_english" to (overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows).filter { it.source != com.baraa.masroof.application.dashboard.CommitmentDashboardSource.SCHEDULE &&
                it.source != com.baraa.masroof.application.dashboard.CommitmentDashboardSource.USER }.map { it.displayName }.distinct(),
            "doubtful_counted" to container.autoReviewWorkflow.standing().size).joinToString(" ") { "${it.first}=${it.second}" }
    }

    private suspend fun measure(container: AppContainer, messages: List<ProviderSmsRecord>, owner: OwnerSetUp,
        liveDays: Long, target: File) {
        container.runStartupMaintenance()
        assertEquals(StartupMaintenanceOutcome.READY, withTimeout(120_000) { container.awaitStartupMaintenance() })
        val steps = TreeMap<String, String>()

        // 1. The first-run import.
        val liveFrom = messages.last().receivedAt.minus(Duration.ofDays(liveDays)).takeIf { liveDays > 0 && it > messages.first().receivedAt }
        val scan = container.historicalSmsScanner.scan(receivedBefore = liveFrom)
        steps["1_import"] = "scanned=${scan.scanned} inserted=${scan.inserted} parsed=${scan.parsed} review=${scan.reviewRequired} " +
            "nonFinancial=${scan.nonFinancial} unsupported=${scan.unsupported} notRelevant=${scan.notRelevant} failed=${scan.failed} " +
            "failure=${scan.failure?.let { it::class.java.simpleName }}"

        // 2. The first-run ownership step, and the refresh it ends with.
        steps["2_ownership"] = tickOwnership(container, owner)
        steps["2_refresh"] = refresh(container)

        // 3. The bank account set-up, then the automatic passes.
        val patterns = container.messagePatternsWorkflow
        val setUpFailures = mutableListOf<String>()
        for ((bank, last4) in owner.bankAccounts) {
            try {
                // A bank the app reads no messages for (its account only receives or sends transfers): the owner adds it by hand.
                if (patterns.load().banks.none { it.bankId == bank }) {
                    container.onboardingOwnershipWorkflow.confirmAccountOwned(AccountReference(com.baraa.masroof.domain.model.Bank.fromId(bank), last4))
                    continue
                }
                val account = patterns.confirmPatternAccount(bank, last4)
                patterns.configureBankAccount(patterns.load().generation, bank, account.id, Currency.SAR.name, personalLoan = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                setUpFailures += "$bank: ${e.where()}"
            }
        }
        steps["3_bank_account"] = "failures=$setUpFailures".masked()
        steps["3_refresh"] = refresh(container)
        steps["3_auto_review"] = autoReview(container)

        // 4. The last days arrive one at a time.
        val live = TreeMap<String, Int>()
        val failReasons = mutableListOf<String>()
        // `MASROOF_PRIVATE_HELD_DAYS`: the last days' messages come only after the statements were applied.
        val heldFrom = System.getenv("MASROOF_PRIVATE_HELD_DAYS")?.trim()?.toLongOrNull()?.let { messages.last().receivedAt.minus(Duration.ofDays(it)) }
        suspend fun arrive(message: ProviderSmsRecord) {
            container.payLaterIntake.offer(message.sender, message.body, message.receivedAt)
            val raw = runCatching { AndroidSmsMapper.toRawSms(message) }.getOrNull() ?: return
            val result = container.processRawSmsUseCase.ingest(raw, logOutcome = false)
            live.merge(result::class.java.simpleName, 1, Int::plus)
            if (result is SmsIngestionResult.Failed && failReasons.size < 5) {
                failReasons += (result.message + " | " + (result.cause?.let { it::class.java.simpleName } ?: "")).masked()
            }
        }
        if (liveFrom != null) messages.filter { it.receivedAt >= liveFrom && (heldFrom == null || it.receivedAt < heldFrom) }.forEach { arrive(it) }
        steps["4_live"] = live.toString()
        steps["4_refresh"] = refresh(container)
        steps["4_auto_review"] = autoReview(container)

        uploadStatements(container, steps)
        readInHisBanks(container, steps)
        if (heldFrom != null) {
            live.clear()
            messages.filter { it.receivedAt >= heldFrom }.forEach { arrive(it) }
            steps["A_late_messages"] = live.toString()
            steps["A_refresh"] = refresh(container)
            steps["A_auto_review"] = autoReview(container)
            steps["A_ends_left_open"] = container.statementJournal.applied().flatMap { it.ends }.filterNot { it.answered }.groupingBy { it.date.take(7) }.eachCount().toSortedMap().toString()
            agreement(container, steps, "A")
        }
        report(container, messages, steps, failReasons, target)
    }

    /** The same statements compared with the ledger as it is now: what they would still change, and each month's difference in riyals. */
    private suspend fun agreement(container: AppContainer, steps: MutableMap<String, String>, step: String) {
        val files = System.getenv("MASROOF_PRIVATE_STATEMENTS")?.takeIf { it.isNotBlank() }?.let(::File)?.listFiles { file -> file.extension in setOf("pdf", "csv", "zip") }?.sortedBy { it.name } ?: return
        val plan = container.statementUploads.preview(files.map { com.baraa.masroof.application.statement.PickedStatement(it.name) { it.inputStream() } }).plan
        steps["${step}_statements_again"] = "added=${plan.added.size} corrected=${plan.corrected.size} undetermined=${plan.undetermined.size} changes_nothing=${plan.changesNothing}"
        val rows = container.financialTransactionRepository.listAll().associateBy { it.id }
        val taken = plan.settled.values.toSet()
        steps["${step}_month_differences"] = plan.lines.groupBy { it.account.bank.id + (if (it.account.card) ":card " else " ") + YearMonth.from(it.date) }.mapNotNull { (key, lines) ->
            val own = lines.first().account.containerId
            val kept = lines.mapNotNull { rows[plan.settled[it.id]] }.distinctBy { it.id }
            val fees = kept.mapNotNull { rows[com.baraa.masroof.domain.assembly.TransactionAssembler.feeCompanionId(it.id)] }.filter { it.sourceContainerId == own && it.id !in taken }
            val ledger = (kept + fees).fold(java.math.BigDecimal.ZERO) { sum, it -> sum + if (it.destinationContainerId == own) it.amount.amount else it.amount.amount.negate() }
            (lines.fold(java.math.BigDecimal.ZERO) { sum, it -> sum + it.signed } - ledger).takeIf { it.signum() != 0 }?.let { "$key=$it" }
        }.toString()
        steps["${step}_app_only"] = plan.appOnly.groupingBy { YearMonth.from(it.occurredAt.atZone(ZONE)).toString() + " " + it.type }.eachCount().toSortedMap().toString()
    }

    /** The app's own whole refresh of derived state; when it stops, one direct pass names the place. */
    private suspend fun refresh(container: AppContainer): String = try {
        container.refreshReviewQueue()
        "complete"
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        val direct = runCatching { container.transactionReconciliationService.reconcileStoredEventsDetailed() }
        "incomplete: ${e.where()}; direct pass: " + direct.fold({ "${it.summary}" }, { it.where() })
    }

    /** The automatic pass, repeated while it still changes something, as it repeats on the phone after each change. */
    private suspend fun autoReview(container: AppContainer): String {
        val passes = mutableListOf<String>()
        repeat(MAX_PASSES) {
            val pass = container.autoReviewWorkflow.runPass()
            passes += "approved=${pass.approvedPatterns} quieted=${pass.quietedMessages} shownAgain=${pass.shownAgain}"
            if (!pass.changed) return passes.joinToString("; ")
        }
        return passes.joinToString("; ") + "; not settled"
    }

    /** The owner's statements, picked together and applied with one tap. Counts, kinds, months and times only. */
    private suspend fun uploadStatements(container: AppContainer, steps: MutableMap<String, String>) {
        val files = System.getenv("MASROOF_PRIVATE_STATEMENTS")?.takeIf { it.isNotBlank() }?.let(::File)?.listFiles { file -> file.extension in setOf("pdf", "csv", "zip") }
            ?.sortedBy { it.name } ?: return
        val picked = files.map { file -> com.baraa.masroof.application.statement.PickedStatement(file.name) { file.inputStream() } }
        val memory = { Runtime.getRuntime().run { (totalMemory() - freeMemory()) / 1_048_576 } }
        val before = memory()
        val started = System.nanoTime()
        val preview = container.statementUploads.preview(picked)
        steps["7_statement_read"] = "files=${files.size} refused=${preview.refused.map { it.reason to it.named?.bank?.id }} installments=${preview.plan.installments.sumOf { it.amounts.size }} identified=${preview.plan.identified.values.map { it.bank.id }} ms=${(System.nanoTime() - started) / 1_000_000} memory_mb=$before..${memory()}"
        val applying = System.nanoTime()
        val plan = container.statementUploads.apply(preview)
        steps["7_statement_applied"] = "ms=${(System.nanoTime() - applying) / 1_000_000} new_accounts=${plan.accounts.filter { it.isNew }.map { it.account.bank.id }}"
        fun month(tx: FinancialTransaction) = YearMonth.from(tx.occurredAt.atZone(ZONE)).toString()
        for (account in plan.accounts) {
            val here = plan.lines.filter { it.account == account.account }
            val added = plan.added.mapTo(hashSetOf()) { it.id }
            val fixed = plan.corrected.mapTo(hashSetOf()) { it.before.id }
            val name = account.account.bank.id + if (account.account.card) ":card" else ":account"
            steps["8_$name"] = "lines=${here.size} matched_before=${here.count { plan.settled[it.id].let { id -> id != null && id !in added && id !in fixed } }}" +
                " corrected=${here.count { plan.settled[it.id] in fixed }} added=${here.count { plan.settled[it.id] in added }}" +
                " left_by_owner=${plan.leftByOwner.count { it.account == account.account }} unsettled=${here.count { it.id !in plan.settled && it !in plan.leftByOwner }}"
        }
        steps["9_undetermined"] = plan.undetermined.size.toString()
        steps["9_added_kinds"] = plan.added.groupingBy { month(it) + " " + it.type }.eachCount().toSortedMap().toString()
        steps["9_corrected_kinds"] = plan.corrected.groupingBy { month(it.before) + " " + it.before.type + "->" + it.after.type + " " + it.reasons }.eachCount().toSortedMap().toString()
        steps["9_app_only_kinds"] = plan.appOnly.groupingBy { month(it) + " " + it.type }.eachCount().toSortedMap().toString()
        // What became of every line that names the owner: money between his own accounts is neither income nor spending.
        System.getenv("MASROOF_PRIVATE_OWNER_WORDS")?.takeIf { it.isNotBlank() }?.let { Regex(it, RegexOption.IGNORE_CASE) }?.let { words ->
            val rows = container.financialTransactionRepository.listAll().associateBy { it.id }
            steps["9_lines_naming_owner"] = plan.lines.filter { words.containsMatchIn(it.entry.description) }.groupingBy { line ->
                val tx = rows[plan.settled[line.id]]
                "${line.account.bank.id} ${line.kind} ${if (line.signed.signum() < 0) "out" else "in"} -> ${tx?.type}" + if (tx?.id in plan.added.map { it.id }) " added" else ""
            }.eachCount().toSortedMap().toString()
            val months = plan.lines.groupBy { line -> line.account.bank.id + (if (line.account.card) ":card " else " ") + YearMonth.from(line.date) }
            // Per statement and month: what the lines say moved in and out, and what the ledger says for the same lines.
            steps["9_month_differences"] = months.mapNotNull { (key, lines) ->
                val container0 = lines.first().account.containerId
                val stated = lines.fold(java.math.BigDecimal.ZERO) { sum, it -> sum + it.signed }
                val kept = lines.mapNotNull { rows[plan.settled[it.id]] }.distinctBy { it.id }
                val fees = kept.mapNotNull { rows[com.baraa.masroof.domain.assembly.TransactionAssembler.feeCompanionId(it.id)] }.filter { fee -> fee.sourceContainerId == container0 && kept.none { it.id == fee.id } }
                val ledger = (kept + fees).fold(java.math.BigDecimal.ZERO) { sum, it -> sum + if (it.destinationContainerId == container0) it.amount.amount else it.amount.amount.negate() }
                (stated - ledger).takeIf { it.signum() != 0 }?.let { "$key=$it" }
            }.toString()
        }
        steps["9_refresh"] = refresh(container)
        steps["9_auto_review"] = autoReview(container)
        container.learnFromStatement(plan)
        val again = container.statementUploads.preview(picked).plan
        steps["9_second_upload"] = "added=${again.added.size} corrected=${again.corrected.size} changes_nothing=${again.changesNothing}"
        steps["9_questions"] = container.autoReviewWorkflow.needsYou().total.toString()
    }

    /**
     * `MASROOF_PRIVATE_FACTS`: a table of what his banks show now, applied after the statements, so the report can say how
     * far each balance was from it before the figure itself was written.
     */
    private suspend fun readInHisBanks(container: AppContainer, steps: MutableMap<String, String>) {
        val file = System.getenv("MASROOF_PRIVATE_FACTS")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        suspend fun balances() = container.dashboardService.loadCurrentOverview().accountBalances.associate { "${it.bank.id}:${it.maskedNumber}" to it.balance.amount }
        fun left() = container.paymentScheduleBook.schedules().associate { it.id to it }
        val before = balances()
        val schedules = left()
        val picked = listOf(com.baraa.masroof.application.statement.PickedStatement(file.name) { file.inputStream() })
        val preview = container.statementUploads.preview(picked)
        steps["C_facts_read"] = "refused=${preview.refused.map { it.reason }} there=${preview.plan.actuals != null}"
        container.statementUploads.apply(preview)
        val after = balances()
        steps["C_balance_gaps_before"] = after.map { (key, now) -> "$key=" + (before[key]?.let { now - it } ?: "none") }.toString()
        steps["C_schedules"] = "before=${schedules.size} after=${left().size} over=${(schedules.keys - left().keys).size} new=${(left().keys - schedules.keys).size} rewritten=${left().count { (id, it) -> schedules[id].let { old -> old != null && old != it } }}"
        steps["C_again"] = "changes_nothing=${container.statementUploads.preview(picked).plan.changesNothing}"
    }

    private suspend fun report(container: AppContainer, messages: List<ProviderSmsRecord>, steps: Map<String, String>,
        failReasons: List<String>, target: File) {
        val records = container.parsedEventRepository.listAll()
        val eventById = records.associateBy { it.event.id }
        val transactions = container.financialTransactionRepository.listAll()
        val cells = TreeMap<String, TreeMap<String, Cell>>()
        fun cell(bank: String?, month: YearMonth) = cells.getOrPut(bank ?: "UNKNOWN") { TreeMap() }.getOrPut(month.toString()) { Cell() }
        val posted = hashSetOf<String>()
        val movements = mutableListOf<JsonObject>()
        val ownerNames = container.ownAccountFromHolder.ownerNames()
        val riyals = com.baraa.masroof.application.dashboard.TransactionSarEquivalentResolver(
            com.baraa.masroof.application.dashboard.ForeignSarMarketRateProvider { _, _ -> null })
            .resolve(transactions, records, container.rawSmsRepository.getByIds(records.map { it.event.rawSmsId }).associateBy { it.id })
        for (tx in transactions) {
            posted += tx.linkedParsedEventIds
            val month = YearMonth.from(tx.occurredAt.atZone(ZONE))
            val eventBank = tx.linkedParsedEventIds.firstNotNullOfOrNull { eventById[it]?.event?.bank?.id }
            val from = bankOf(tx.sourceContainerId)
            val to = bankOf(tx.destinationContainerId)
            // Foreign amounts as the dashboard itself shows them in riyals.
            val sar = sar(tx) ?: riyals[tx.id]?.sarAmount?.amount
            val bucket = when (tx.type) {
                FinancialTransactionType.INCOME, FinancialTransactionType.EXTERNAL_TRANSFER_IN -> "income"
                FinancialTransactionType.REFUND -> "refunds"
                FinancialTransactionType.EXPENSE, FinancialTransactionType.BILL_PAYMENT, FinancialTransactionType.FEE,
                FinancialTransactionType.CASH_WITHDRAWAL, FinancialTransactionType.EXTERNAL_TRANSFER_OUT -> "spending"
                FinancialTransactionType.LOAN_REPAYMENT ->
                    if (FinanceCompanyPolicy.isSettlement(tx)) "financing_paid_off_by_transfer" else "commitment_payments"
                FinancialTransactionType.CREDIT_CARD_PAYMENT -> "commitment_payments"
                FinancialTransactionType.ADJUSTMENT ->
                    if (FinanceCompanyPolicy.insideOriginalType(tx) != null) "inside_financing_not_counted" else "other"
                else -> if (from != null || to != null) "own_transfers" else "other"
            }
            movements += buildJsonObject {
                put("at", tx.occurredAt.atZone(ZONE).toLocalDateTime().toString())
                put("type", tx.type.name)
                put("bucket", bucket)
                put("amount", tx.amount.amount.toPlainString())
                put("currency", tx.amount.currency.name)
                put("sar", sar?.setScale(2, RoundingMode.HALF_EVEN)?.toPlainString())
                put("from", tx.sourceContainerId)
                put("to", tx.destinationContainerId)
                put("message_bank", eventBank)
                put("families", tx.linkedParsedEventIds.mapNotNull { eventById[it]?.event?.messageFamily?.name }.joinToString(","))
                put("messages", tx.linkedParsedEventIds.size)
                // Why money in from no known account stayed income: what the reading gave the own-account finder (no text).
                val lead = tx.linkedParsedEventIds.firstNotNullOfOrNull { eventById[it] }
                if (tx.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN && lead != null) {
                    val e = lead.event
                    val suffix = e.sourceAccountRef?.maskedNumber?.trim()?.trim('*', 'x', 'X').orEmpty()
                    put("in_source_named", e.sourceAccountRef != null); put("in_source_bank", e.sourceAccountRef?.bank?.id)
                    put("in_suffix_len", suffix.length); put("in_suffix_digits", suffix.isNotEmpty() && suffix.all(Char::isDigit))
                    put("in_network", e.bankNetworkType?.name)
                    put("in_full_name", com.baraa.masroof.domain.matching.TransactionMatcher.isFullHolderName(e.counterparty))
                    put("in_owner_name", ownerNames.any { com.baraa.masroof.domain.matching.TransactionMatcher.sameHolderName(it, e.counterparty) })
                    // How the sender's name relates to the learned owner names: word counts and shared words only, never text.
                    val words = e.counterparty?.uppercase()?.trim()?.split(Regex("\\s+")).orEmpty()
                    put("in_name_words", words.size); put("in_name_latin", words.any { w -> w.any { it in 'A'..'Z' } })
                    put("in_name_relation", ownerNames.map { name ->
                        val own = name.uppercase().trim().split(Regex("\\s+"))
                        val shared = words.count { it in own }
                        "${own.size}w/${if (own.any { w -> w.any { it in 'A'..'Z' } }) "L" else "A"}/shared$shared" +
                            (if (words.size >= 2 && own.take(words.size) == words) "/prefix" else "") +
                            (if (own.size >= 2 && words.take(own.size) == own) "/starts" else "")
                    }.sorted().joinToString(";"))
                }
                if (tx.type == FinancialTransactionType.BILL_PAYMENT && lead != null) {
                    // The biller as a bank (from the shipped bank names) or a short public biller code; never free text.
                    val biller = listOfNotNull(lead.details.biller, lead.details.billerCode, tx.merchant).joinToString(" ")
                    put("biller_bank", billerBank(biller))
                    put("biller_code", (lead.details.billerCode ?: lead.details.biller)?.trim()?.takeIf { it.length in 1..4 && it.all(Char::isDigit) })
                    put("biller_finance_company", FinanceCompanyPolicy.isFinanceCompany(biller))
                }
            }
            if (sar == null) {
                cell(from ?: to ?: eventBank, month).foreign++
                continue
            }
            when (bucket) {
                "income", "refunds" -> cell(to ?: from ?: eventBank, month).add(bucket, tx, sar)
                "own_transfers" -> {
                    // Money between the owner's own containers: it leaves one bank and reaches another, and is neither spending nor income.
                    if (from != null) cell(from, month).add("own_transfers_out", tx, sar)
                    if (to != null) cell(to, month).add("own_transfers_in", tx, sar)
                }
                else -> cell(from ?: to ?: eventBank, month).add(bucket, tx, sar)
            }
        }

        // Still asking the owner, and what was set aside as doubtful.
        val quiet = container.autoDecisionStore.quietReviewIds()
        val needsYou = container.autoReviewWorkflow.needsYou()
        val waiting = container.reviewRepository.listRequired().filter { it.status == ReviewStatus.REQUIRED && it.id !in quiet }
        val reviewRows = mutableListOf<JsonObject>()
        for (review in waiting) {
            val raw = container.rawSmsRepository.getById(review.rawSmsId)
            val event = records.firstOrNull { it.event.rawSmsId == review.rawSmsId }?.event
            val month = raw?.receivedAt?.let { YearMonth.from(it.atZone(ZONE)) }
            if (month != null) cell(event?.bank?.id, month).waitingReviews++
            reviewRows += buildJsonObject {
                put("at", raw?.receivedAt?.atZone(ZONE)?.toLocalDateTime()?.toString())
                put("bank", event?.bank?.id)
                put("kind", review.kind.name)
                put("reasons", review.reasons.joinToString(",").masked())
                put("family", event?.messageFamily?.name)
                put("parse_status", event?.parseStatus?.name)
                put("amount", event?.amount?.amount?.toPlainString())
            }
        }
        val doubtful = container.autoReviewWorkflow.standing()
        val decisionsById = container.autoDecisionStore.load().records.associateBy { it.id }
        val reader = com.baraa.masroof.engine.bank.patterns.PatternFactInterpreter(
            (AppContainer::class.java.getDeclaredField("messagePatternStore").apply { isAccessible = true }.get(container)
                as com.baraa.masroof.data.patterns.MessagePatternStore).load())
        val templates = container.messagePatternsWorkflow.load().banks.associate { bank ->
            bank.bankId to bank.currentPatterns.filter { it.roleProfile == null } }
        val rawById = container.rawSmsRepository.getByIds(doubtful.mapNotNull { decisionsById[it.id]?.rawSmsId }).associateBy { it.id }
        val reviewReasons = container.reviewRepository.listAll().associate { it.rawSmsId to it.reasons.joinToString(",") }
        for (movement in doubtful) {
            val bucket = cell(movement.bankId, YearMonth.from(movement.occurredAt.atZone(ZONE)))
            bucket.doubtfulCount++
            if (movement.amount.currency == Currency.SAR) bucket.doubtfulAmount = bucket.doubtfulAmount.add(movement.amount.amount)
        }
        // A message that was read but reached no movement (waiting for its other side, or held back): not in any total above.
        val unposted = mutableListOf<JsonObject>()
        for (record in records) {
            val event = record.event
            if (event.id in posted || event.parseStatus != ParseStatus.SUCCESS) continue
            if (event.messageFamily.name in INFORMATIONAL) continue
            val at = container.rawSmsRepository.getById(event.rawSmsId)?.receivedAt ?: continue
            val amount = event.amount?.takeIf { it.currency == Currency.SAR }?.amount ?: BigDecimal.ZERO
            val bucket = cell(event.bank.id, YearMonth.from(at.atZone(ZONE)))
            bucket.unpostedCount++
            bucket.unpostedAmount = bucket.unpostedAmount.add(amount)
            unposted += buildJsonObject {
                put("at", at.atZone(ZONE).toLocalDateTime().toString())
                put("bank", event.bank.id)
                put("family", event.messageFamily.name)
                put("direction", event.direction?.name)
                put("amount", event.amount?.amount?.toPlainString())
                put("currency", event.amount?.currency?.name)
                put("source", event.sourceAccountRef?.let { "${it.bank.id}:${it.maskedNumber}" })
                put("destination", event.destinationAccountRef?.let { "${it.bank.id}:${it.maskedNumber}" })
                put("card", event.cardRef?.last4)
            }
        }

        val decisions = container.autoDecisionStore.load().records
        val addedByName = decisions.filter { it.kind == AutoDecisionRecord.KIND_ACCOUNT_ADDED && it.undoneAtEpochMillis == null }
            .mapTo(hashSetOf()) { "${it.bankId}:${it.accountLast4}" }
        val schedules = container.paymentScheduleStore.all()
        val states = PaymentSchedules.states(schedules, transactions, ZONE)
        val overview = runCatching { container.dashboardService.loadCurrentOverview() }
        val json = buildJsonObject {
            put("messages", messages.size)
            put("first_message", messages.first().receivedAt.atZone(ZONE).toLocalDate().toString())
            put("last_message", messages.last().receivedAt.atZone(ZONE).toLocalDate().toString())
            put("steps", JsonObject(steps.mapValues { JsonPrimitive(it.value) }))
            put("live_fail_reasons", JsonArray(failReasons.map { JsonPrimitive(it) }))
            put("stored_messages", container.rawSmsRepository.listIdsByReceivedAt().size)
            put("read_events", JsonObject(records.groupingBy { "${it.event.bank.id}:${it.event.parseStatus.name}" }.eachCount().toSortedMap().mapValues { JsonPrimitive(it.value) }))
            put("owner_names_known", ownerNames.size)
            put("transactions", transactions.size)
            put("needs_you", buildJsonObject {
                put("total", needsYou.total)
                put("messages", needsYou.messages)
                put("format_questions", JsonArray(needsYou.patterns.map { buildJsonObject {
                    put("bank", it.bankId); put("format", it.label); put("reason", it.reason.name); put("waiting", it.waiting)
                } }))
                put("doubtful_marks", needsYou.doubtful)
                put("doubtful_amount", needsYou.doubtfulAmount?.amount?.toPlainString())
                put("waiting_by_kind_and_reason", JsonObject(waiting.groupingBy { "${it.kind.name}:${it.reasons.sorted().joinToString("+").masked()}" }
                    .eachCount().toSortedMap().mapValues { JsonPrimitive(it.value) }))
                put("set_aside", JsonObject(decisions.filter { it.activeQuiet }.groupingBy { it.reason }.eachCount().toSortedMap().mapValues { JsonPrimitive(it.value) }))
                put("formats_approved_automatically", decisions.count { it.kind == AutoDecisionRecord.KIND_PATTERN_APPROVED && it.undoneAtEpochMillis == null })
            })
            put("accounts", JsonArray(container.accountRegistryRepository.listAll().sortedBy { "${it.bank.id}:${it.maskedNumber}" }.map { buildJsonObject {
                put("bank", it.bank.id); put("last4", it.maskedNumber); put("ownership", it.ownership.name); put("type", it.accountType.name)
                put("added_from_owner_name", "${it.bank.id}:${it.maskedNumber}" in addedByName)
                put("from_message", it.firstSeenRawSmsId != null)
            } }))
            put("cards", JsonArray(container.cardRegistryRepository.listAll().sortedBy { "${it.bank.id}:${it.last4}" }.map { buildJsonObject {
                put("bank", it.bank.id); put("last4", it.last4); put("ownership", it.ownership.name); put("type", it.cardType?.name)
                put("linked_account", it.linkedAccountMaskedNumber)
            } }))
            put("financings", JsonArray(container.loanRegistryRepository.listAll().map { buildJsonObject {
                put("bank", it.bank.id); put("type", it.loanType.name); put("ownership", it.ownership.name)
            } }))
            put("banks", JsonObject(cells.mapValues { (_, months) -> JsonObject(months.mapValues { (_, cell) -> cell.json() }) }))
            overview.onFailure { put("overview_failed", it::class.java.simpleName) }
            overview.onSuccess { current ->
                put("commitments", JsonArray(current.commitmentsOverview.rows.map { row -> buildJsonObject {
                    put("source", row.source.name); put("name", row.displayName); put("amount", row.amount.amount.toPlainString())
                    put("expected", row.expectedDate?.toString()); put("status", row.status.name)
                    put("installment", row.installmentNumber); put("of", row.installmentCount)
                    put("schedule_remaining", row.scheduleRemaining?.amount?.toPlainString())
                    put("paid_by_movement", row.paymentTransactionId != null)
                } }))
                put("financing_balances", JsonArray(current.loansOverview?.loans.orEmpty().map { loan -> buildJsonObject {
                    put("bank", loan.bank.id); put("type", loan.loanType.name)
                    put("remaining", loan.remainingBalance?.amount?.toPlainString())
                    put("as_of", loan.remainingBalanceAsOf?.atZone(ZONE)?.toLocalDate()?.toString())
                    put("installment", loan.latestInstallmentAmount?.amount?.toPlainString())
                    put("needs_balance", loan.needsBalance); put("principal_left", loan.principalLeft?.amount?.toPlainString())
                    put("end", loan.end?.reason?.name); put("ended_on", loan.end?.on?.toString())
                    put("day_known", loan.dues != null); put("late", loan.dues.orEmpty().filter { it.late }.joinToString(",") { it.on.toString() })
                    put("next", loan.dues.orEmpty().firstOrNull { !it.late }?.on?.toString())
                } }))
                put("financings_finished", JsonArray(current.loansOverview?.finished.orEmpty().map { loan -> buildJsonObject {
                    put("bank", loan.bank.id); put("end", loan.end?.reason?.name); put("ended_on", loan.end?.on?.toString())
                    put("recorded_paid", loan.recordedPaid?.amount?.toPlainString())
                } }))
                put("balances", JsonArray(current.accountBalances.map { balance -> buildJsonObject {
                    put("bank", balance.bank.id); put("last4", balance.maskedNumber)
                    put("reference", balance.opening.amount.toPlainString()); put("as_of", balance.asOfDate.toString())
                    put("movement_since", balance.movementSinceOpening.amount.toPlainString())
                    put("now", balance.opening.amount.add(balance.movementSinceOpening.amount).toPlainString())
                    put("includes_doubtful", balance.includesDoubtful)
                } }))
            }
            // The last balance each account's own messages stated, whatever the screens derive from it.
            put("last_stated_balances", JsonArray(records.filter { it.details.availableBalance != null || it.details.negativeAvailableBalance != null }
                .mapNotNull { record ->
                    val event = record.event
                    val own = event.cardRef?.let { "card:${it.bank.id}:${it.last4}" }
                        ?: (if (event.direction?.name == "INCOMING") event.destinationAccountRef else event.sourceAccountRef)
                            ?.let { "account:${it.bank.id}:${it.maskedNumber}" } ?: return@mapNotNull null
                    val at = container.rawSmsRepository.getById(event.rawSmsId)?.receivedAt ?: return@mapNotNull null
                    Triple(own, at, record.details.availableBalance?.amount ?: record.details.negativeAvailableBalance!!.amount.negate())
                }.groupBy { it.first }.toSortedMap().map { (own, stated) ->
                    val last = stated.maxBy { it.second }
                    buildJsonObject { put("container", own); put("balance", last.third.toPlainString()); put("as_of", last.second.atZone(ZONE).toLocalDate().toString()) }
                }))
            put("pay_later", JsonArray(states.groupBy { it.schedule.id }.values.map { payments ->
                val schedule = payments.first().schedule
                buildJsonObject {
                    put("origin", schedule.origin.name)
                    put("store", schedule.name)
                    put("total", schedule.total?.amount?.toPlainString())
                    put("confirmed", schedule.confirmed)
                    put("remaining", payments.first().remaining.amount.toPlainString())
                    put("payments", JsonArray(payments.sortedBy { it.payment.number }.map { state ->
                        buildJsonObject {
                            put("number", state.payment.number)
                            put("due", state.payment.dueDate.toString())
                            put("amount", state.amount.amount.toPlainString())
                            put("paid_on", state.paidOn?.toString())
                            put("by_debit", state.paidBy != null)
                        }
                    }))
                }
            }))
            put("doubtful", JsonArray(doubtful.map { buildJsonObject {
                put("at", it.occurredAt.atZone(ZONE).toLocalDateTime().toString()); put("bank", it.bankId)
                put("amount", it.amount.amount.toPlainString()); put("currency", it.amount.currency.name)
                put("incoming", it.incoming); put("account", it.accountLast4); put("own_move", it.ownMove)
                // Why it was set aside, in the app's own words: no message text.
                val decision = decisionsById[it.id]
                put("reason", decision?.reason); put("pattern", decision?.patternLabel)
                val event = decision?.rawSmsId?.let { id -> records.firstOrNull { record -> record.event.rawSmsId == id }?.event }
                put("family", event?.messageFamily?.name); put("parse_status", event?.parseStatus?.name)
                put("event_reasons", event?.confidence?.reasons?.joinToString(",")?.masked())
                // The engine's own problem codes for a message it named but could not finish (codes only).
                val raw = decision?.rawSmsId?.let { id -> rawById[id] }
                // Which kinds of title the message has, from a fixed word list (never the text itself).
                raw?.body?.lineSequence()?.firstOrNull { it.isNotBlank() }?.lowercase()?.let { title ->
                    put("title_kinds", TITLE_KINDS.filterValues { words -> words.any { title.contains(it) } }.keys.joinToString(","))
                }
                if (raw != null && event != null && event.parseStatus != ParseStatus.SUCCESS) put("engine_codes", runCatching {
                    reader.interpretRouted(com.baraa.masroof.engine.bank.MessageInput("measure", raw.sender, raw.body, raw.receivedAt, true),
                        com.baraa.masroof.finance.value.BankId(event.bank.id)).diagnostics.map { it.code }.distinct().joinToString(",")
                }.getOrElse { it::class.java.simpleName }.masked())
                put("review_reasons", decision?.rawSmsId?.let { id -> reviewReasons[id] }?.masked())
                if (raw != null) put("nearest_format", nearestFormat(templates[it.bankId].orEmpty(), raw.body))
            } }))
            put("waiting_reviews", JsonArray(reviewRows))
            put("format_approval", formatApprovalDiagnostics(container))
            put("read_but_not_posted", JsonArray(unposted))
            put("movements", JsonArray(movements))
        }
        target.absoluteFile.parentFile?.mkdirs()
        target.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), json), Charsets.UTF_8)
        println("Private measure written (no message contents): ${messages.size} messages, ${transactions.size} movements, " +
            "${needsYou.total} questions left")
    }

    /** One bank in one month. Amounts in riyals; [byType] is the same money by movement type. */
    private class Cell {
        val totals = TreeMap<String, BigDecimal>()
        val byType = TreeMap<String, BigDecimal>()
        var foreign = 0
        var doubtfulCount = 0
        var doubtfulAmount: BigDecimal = BigDecimal.ZERO
        var waitingReviews = 0
        var unpostedCount = 0
        var unpostedAmount: BigDecimal = BigDecimal.ZERO

        fun add(bucket: String, tx: FinancialTransaction, sar: BigDecimal) {
            totals.merge(bucket, sar, BigDecimal::add)
            byType.merge("$bucket:${tx.type.name}", sar, BigDecimal::add)
        }

        fun json() = buildJsonObject {
            for (name in BUCKETS) put(name, (totals[name] ?: BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("doubtful_messages", doubtfulCount)
            put("doubtful_amount", doubtfulAmount.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("waiting_reviews", waitingReviews)
            put("read_but_not_posted", unpostedCount)
            put("read_but_not_posted_amount", unpostedAmount.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString())
            put("foreign_currency_movements_not_summed", foreign)
            put("by_type", JsonObject(byType.mapValues { JsonPrimitive(it.value.setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString()) }))
        }
    }

    private fun bankOf(containerId: String?): String? = containerId?.split(':')?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /** Riyals, or the riyal value the app already applied to a foreign amount; null when it has none. */
    private fun sar(tx: FinancialTransaction): BigDecimal? = when {
        tx.amount.currency == Currency.SAR -> tx.amount.amount
        tx.appliedExchangeRate != null -> tx.amount.amount.multiply(tx.appliedExchangeRate)
        else -> null
    }

    /** Where a failure came from: its type, its text without numbers, and the first application frames. Never message text. */
    private fun Throwable.where(): String = generateSequence(this) { it.cause }.take(3).joinToString(" <- ") { error ->
        val incomplete = error as? com.baraa.masroof.application.transaction.ReconciliationIncompleteException
        "${error::class.java.simpleName}(${error.message.orEmpty().masked().take(80)}${incomplete?.let { " count=${it.failureCount} stage=${it.stage}" }.orEmpty()}) at " +
            error.stackTrace.filter { it.className.startsWith("com.baraa.masroof") }.take(4).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }
    }

    /** Diagnostic text never carries a long number. */
    /**
     * Why each known format still waits: the automatic pass's own answer, and what the approval preview says for its
     * waiting examples (error kind only, never text). Reads the container's private workflows by reflection.
     */
    private suspend fun formatApprovalDiagnostics(container: AppContainer): JsonArray {
        fun field(name: String, owner: Any = container): Any? =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner).let { if (it is Lazy<*>) it.value else it }
        val store = field("messagePatternStore") as com.baraa.masroof.data.patterns.MessagePatternStore
        val pending = field("pendingPatternsWorkflow\$delegate") as com.baraa.masroof.application.patterns.PendingPatternsWorkflow
        val approval = field("patternApprovalWorkflow\$delegate") as com.baraa.masroof.application.patterns.PatternApprovalWorkflow
        @Suppress("UNCHECKED_CAST")
        val asks = (field("lastStillAsks", container.autoReviewWorkflow) as List<com.baraa.masroof.application.patterns.PatternStillAsks>)
            .associateBy { "${it.bankId}|${it.patternId}" }
        val config = container.databaseAccessGate.withAccess { store.load() }
        return JsonArray(config.banks.flatMap { bank ->
            bank.currentPatterns.filter(com.baraa.masroof.application.patterns.AutoPatternApproval::awaitsApproval).map { pattern ->
                buildJsonObject {
                    put("bank", bank.bankId); put("pattern", pattern.id); put("label", pattern.label)
                    put("still_asks", asks["${bank.bankId}|${pattern.id}"]?.reason?.name)
                    put("waiting", asks["${bank.bankId}|${pattern.id}"]?.waiting)
                    val account = approval.accounts(bank.bankId).singleOrNull()
                    put("one_account", account != null)
                    val examples = runCatching { pending.approvalExamples(bank.bankId, config.generation, pattern.id) }
                    put("examples", examples.getOrNull()?.size ?: -1)
                    examples.exceptionOrNull()?.let { put("examples_error", it::class.java.simpleName) }
                    val operation = com.baraa.masroof.application.patterns.PatternOperation.entries.first { it.name == pattern.label }
                    val references = pattern.parts.filterIsInstance<com.baraa.masroof.engine.bank.patterns.FieldSlot>()
                        .filter { !it.ignored && it.field == "account_reference" }.mapTo(linkedSetOf()) { it.field }
                    put("previews", examples.getOrNull().orEmpty().take(5).map { example ->
                        runCatching { approval.preview(config.generation, bank.bankId, pattern.id, operation,
                            account?.id.takeIf { operation !in setOf(com.baraa.masroof.application.patterns.PatternOperation.PURCHASE,
                                com.baraa.masroof.application.patterns.PatternOperation.REFUND) }, example.body, null, references, null, null) }
                            .fold({ "ok:acct=${it.accountLast4 != null}" }, { e ->
                                (e as? com.baraa.masroof.application.patterns.PatternApprovalException)?.problem?.name ?: e::class.java.simpleName })
                    }.groupingBy { it }.eachCount().entries.joinToString(",") { "${it.key}x${it.value}" })
                }
            }
        })
    }

    /**
     * The shipped format closest to a message none read: its id, how many of its own fixed parts appear in order, and
     * the line counts. It says where the format stops fitting and nothing about what the message says.
     */
    private fun nearestFormat(formats: List<com.baraa.masroof.engine.bank.patterns.SavedMessagePattern>, body: String): String? {
        fun fold(text: String) = com.baraa.masroof.parsing.normalizer.MessageNormalizer().normalize(text).comparisonBody
        val text = fold(body)
        return formats.map { format ->
            val fixed = format.parts.filterIsInstance<com.baraa.masroof.engine.bank.patterns.StaticText>()
                .flatMap { it.value.split('\n') }.map { fold(it).trim().trimEnd(':').trim() }.filter { it.isNotEmpty() }
            var from = 0
            val found = fixed.takeWhile { part -> text.indexOf(part, from).also { if (it >= 0) from = it + part.length } >= 0 }.size
            Triple(format, found, "${format.id}:$found/${fixed.size} lines=${body.trim().lines().size}/${format.parts.filterIsInstance<com.baraa.masroof.engine.bank.patterns.StaticText>().sumOf { it.value.count { c -> c == '\n' } } + 1} ${misfits(format, text, ::fold)}")
        }.filter { it.second > 0 }.maxByOrNull { it.second }?.third
    }

    /** Which slots of [format] do not fit what stands between its fixed parts, by slot name only. */
    private fun misfits(format: com.baraa.masroof.engine.bank.patterns.SavedMessagePattern, text: String, fold: (String) -> String): String {
        val parts = format.parts
        var from = 0
        val found = mutableListOf<String>()
        for (index in 1 until parts.size step 2) {
            val slot = parts[index] as com.baraa.masroof.engine.bank.patterns.FieldSlot
            val before = fold((parts[index - 1] as com.baraa.masroof.engine.bank.patterns.StaticText).value.substringAfterLast('\n')).trim().trimEnd(':').trim()
            val line = if (before.isEmpty()) text.indexOf('\n', from).takeIf { it >= 0 }?.plus(1) ?: from
                else text.indexOf(before, from).takeIf { it >= 0 }?.plus(before.length) ?: return (found + "${slot.field}:absent").joinToString("+")
            val end = text.indexOf('\n', line).let { if (it < 0) text.length else it }
            // How the fixed word meets its value (a colon, a space, nothing), and whether its line starts with it.
            if (before.isNotEmpty()) {
                val lineStart = text.lastIndexOf('\n', line - 1) + 1
                val meets = when (text.getOrNull(line)) { ':' -> "colon"; ' ' -> "space"; '\n', null -> "end"; else -> "joined" }
                found += "${slot.field}~$meets${if (text.substring(lineStart, line - before.length).isBlank()) "" else "~mid-line"}"
            } else if (text.substring(from, line).isNotBlank()) found += "${slot.field}~more-before"
            val value = text.substring(line, end).trim().trimStart(':').trim()
            if (!Regex(slot.kind.pattern("0".repeat(slot.width.coerceAtLeast(1)))).matches(value)) found += "${slot.field}:${if (value.isEmpty()) "empty" else "other"}"
            from = end
        }
        return found.joinToString("+").ifEmpty { "all-fit" }
    }

    /** The bank a biller text names, by the bank names the app ships; null when none. */
    private fun billerBank(text: String): String? {
        val folded = text.lowercase()
        return BANK_NAMES.entries.firstOrNull { (_, names) -> names.any { folded.contains(it) } }?.key
    }

    private fun String.masked() = replace(Regex("\\d{4,}"), "<n>").take(900)

    private companion object {
        val ZONE: ZoneId = ZoneId.of("Asia/Riyadh")
        const val STORAGE = "private-measure"
        const val MAX_PASSES = 8
        val TITLE_KINDS = mapOf(
            "code" to listOf("رمز", "otp", "code", "كلمة مرور"), "declined" to listOf("مرفوض", "رفض", "غير ناجح", "declined", "غير كاف", "insufficient"),
            "purchase" to listOf("شراء", "purchase", "pos"), "in" to listOf("وارد", "استلام", "received", "added", "إضافة", "اضافة", "إيداع", "ايداع"),
            "out" to listOf("صادر", "دفع", "sent", "تحويل", "transfer"), "withdrawal" to listOf("سحب"), "refund" to listOf("استرداد", "refund", "عكس"),
            "notice" to listOf("تم ", "تفعيل", "تسجيل", "تذكير", "عزيز"))
        val BANK_NAMES = mapOf(
            "BANK_EMIRATES_NBD" to listOf("emirates", "الإمارات", "الامارات"), "BANK_D360" to listOf("d360", "دال"),
            "BANK_SNB" to listOf("الأهلي", "الاهلي", "snb"), "BANK_ALRAJHI" to listOf("rajhi", "الراجحي"),
            "BANK_SAB" to listOf("sab", "ساب", "الأول"), "BANK_ALINMA" to listOf("inma", "الإنماء", "الانماء"))
        val INFORMATIONAL = setOf("OTP", "NON_FINANCIAL", "BALANCE_NOTICE")
        val BUCKETS = listOf("income", "spending", "refunds", "own_transfers_out", "own_transfers_in", "commitment_payments",
            "financing_paid_off_by_transfer", "inside_financing_not_counted", "other")
    }
}
