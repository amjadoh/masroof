package com.baraa.masroof.application.maintenance

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.data.preferences.SharedPrefsOnboardingPreferencesRepository
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.sms.model.ProviderSmsRecord
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.RoundingMode
import java.time.Instant

/** A ledger version 0.3.33 built, opened by this version: it ends as a new install would build it, and the owner's word stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HistoryCorrectionTest {
    @Test
    fun aLedgerOfAnOlderVersionEndsAsANewOneFromTheSameMessagesAndTheOwnersDecisionsStay() {
        var expected = emptyList<String>()
        UpgradeLedger.open(configure = { it.autoReviewEnabled = false }) { c ->
            UpgradeLedger.build(c, ::settle)
            UpgradeLedger.decide(c)
            settle(c)
            expected = automatic(c)
        }
        older { c ->
            val before = decided(c)
            assertEquals(UpgradeLedger.decided.size + 1, before.size)
            assertTrue("the older ledger already equals the new one: this proves nothing", automatic(c) != expected)
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            settle(c)
            assertEquals(expected.joinToString("\n"), automatic(c).joinToString("\n"))

            assertEquals(before, decided(c))
            assertNull(c.financialTransactionRepository.findByRawSmsId(raw("ignored")))
            assertEquals(ReviewResolutionKind.USER_NON_FINANCIAL, c.reviewRepository.findByRawSmsId(raw("ignored"))?.resolutionKind)
            assertEquals("Shop the owner named", c.userCorrectionRepository.latestForRawSmsId(raw("renamed"))?.correctedMerchant)
            assertEquals(FinancialTransactionType.BILL_PAYMENT, c.financialTransactionRepository.findByRawSmsId(raw("retyped"))?.type)
            // The commitment he made follows its movement, which is now one row with the wallet's message.
            val commitment = c.commitmentRepository.listAll().single()
            assertEquals(c.financialTransactionRepository.findByRawSmsId(raw("wallet-card"))?.id, commitment.sourceTransactionId)
            assertEquals(c.financialTransactionRepository.findByRawSmsId(raw("wallet-fill"))?.id, commitment.sourceTransactionId)

            // The line he added for a message 0.3.33 could not read: its message counts now, once, and the line can come back.
            assertNull(c.financialTransactionRepository.getById(UpgradeLedger.ADDED_UNREAD))
            assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, c.financialTransactionRepository.findByRawSmsId(raw("wallet-out"))?.type)
            val covered = c.autoReviewWorkflow.decisions(1_000).single { it.kind == com.baraa.masroof.application.review.auto.AutoDecisionKind.STATEMENT_LINE_COVERED }
            assertEquals(com.baraa.masroof.application.review.auto.AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(covered.id))
            settle(c)
            assertEquals("Added from a statement too", c.financialTransactionRepository.getById(UpgradeLedger.ADDED_UNREAD)?.merchant)

            // Once per ledger, and again it would change nothing.
            assertFalse(c.correctHistoryAfterUpdateBestEffort())
            assertTrue(c.processingRetryRepository.listRetryableRawSmsIds(com.baraa.masroof.domain.model.ProcessingRetryMode.HISTORICAL_BATCH).isEmpty())
        }
    }

    @Test
    fun aPassThatStopsAnywhereLosesNothingAndTheNextOneFinishes() {
        older { c ->
            val before = all(c)
            // It stops while messages are read again, then while the movements are being made.
            for (stop in listOf<(HistoryCorrectionParts) -> HistoryCorrection>(
                { it.correction(readAgain = { n, raw -> if (n == 9) error("stopped") else c.processStoredSmsUseCase.rereadForCorrection(raw) }) },
                { it.correction(afterReconcile = { error("stopped") }) },
            )) {
                assertTrue(runCatching { stop(HistoryCorrectionParts(c)).run() }.isFailure)
                assertEquals(before, all(c))
            }
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            settle(c)
            val once = all(c)
            HistoryCorrectionParts(c).correction().run()
            settle(c)
            assertEquals(once, all(c))
            assertTrue(once != before)
        }
    }

    @Test
    fun aNewLedgerHasNothingToCorrectAndOlderPayLaterOrdersAreReadFromTheInbox() {
        UpgradeLedger.open(configure = { it.autoReviewEnabled = false }) { c -> assertFalse(c.correctHistoryAfterUpdateBestEffort()) }
        val order = ProviderSmsRecord(null, "Tamara", "تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", Instant.parse("2026-03-14T09:00:00Z"))
        older(listOf(order)) { c ->
            assertTrue(c.paymentScheduleStore.all().isEmpty())
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            assertEquals(3, c.paymentScheduleStore.all().single().payments.size)
        }
    }

    @Test
    fun theOlderLedgerIsKeptOnceBeforeAnythingChangesAndWithoutItNothingStarts() {
        older { c ->
            val before = all(c)
            val formats = File(c.applicationContext.filesDir, "message-patterns/definitions.json")
            // No room for the copy: nothing starts, and it does not count as a start.
            c.ledgerCopies.parentFile!!.mkdirs()
            c.ledgerCopies.writeText("in the way")
            repeat(4) { assertFalse(c.correctHistoryAfterUpdateBestEffort()) }
            assertEquals(before, all(c))
            assertTrue(c.ledgerCopies.delete())

            val formatsBefore = formats.readText()
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            assertTrue(formats.readText() != formatsBefore)
            val copy = c.ledgerCopies.listFiles().orEmpty().single()
            assertEquals(setOf("masroof.db", "definitions.json"), copy.list().orEmpty().toSet())
            assertEquals(formatsBefore, File(copy, "definitions.json").readText())
            SQLiteDatabase.openDatabase(File(copy, "masroof.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM financial_transaction", null).use { it.moveToFirst(); assertEquals(before.size, it.getInt(0)) }
            }
            // Asked again, the same copy stays.
            val stamp = File(copy, "masroof.db").lastModified()
            c.databaseBackupService.keepLedgerCopy(copy, emptyList())
            assertEquals(stamp, File(copy, "masroof.db").lastModified())
        }
    }

    /** Regression: 0.4.0 counted every start, so closing the app three times made it give up for good. */
    @Test
    fun aLedgerThatGaveUpAfterThreeStartsIsCorrectedAndOnceOnly() {
        older { c ->
            val preferences = c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE)
            val copy = File(c.ledgerCopies, "v1-1000").apply { mkdirs() }
            File(copy, "masroof.db").writeText("the first copy")
            preferences.edit().putString("history_correction_attempts", "1:3").putString("history_correction_copy", "v1-1000").commit()
            assertEquals(LedgerWork.UPDATING, c.ledgerWork.value)
            val before = all(c)
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            assertTrue(all(c) != before)
            assertEquals(LedgerWork.NONE, c.ledgerWork.value)
            assertEquals("the first way back stays as it was", "the first copy", File(copy, "masroof.db").readText())
            assertEquals(listOf("v1-1000"), c.ledgerCopies.list()!!.toList())
            assertNull(preferences.getString("history_correction_attempts", null))
            assertFalse("done once", c.correctHistoryAfterUpdateBestEffort())
        }
    }

    @Test
    fun aStartThatWasEndedIsNoFailureAndThreeErrorsAre() {
        older { c ->
            val preferences = c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE)
            fun failures() = preferences.getString("history_correction_failures", null)
            // Ended in the middle, as when the app is closed or the system takes its memory.
            repeat(4) {
                assertNull(kotlinx.coroutines.withTimeoutOrNull(50) { c.correctHistoryAfterUpdateBestEffort() })
            }
            assertNull(failures())
            assertEquals(LedgerWork.UPDATING, c.ledgerWork.value)

            val formats = File(c.applicationContext.filesDir, "message-patterns/definitions.json")
            val kept = formats.readText()
            formats.writeText("broken")
            for (n in 1..2) {
                assertFalse(c.correctHistoryAfterUpdateBestEffort())
                assertEquals("1:$n", failures())
                assertEquals(LedgerWork.RETRY, c.ledgerWork.value)
            }
            assertFalse(c.correctHistoryAfterUpdateBestEffort())
            assertEquals(LedgerWork.GAVE_UP, c.ledgerWork.value)
            assertFalse(c.correctHistoryAfterUpdateBestEffort())
            assertEquals("1:3", failures())
            formats.writeText(kept)
        }
    }

    /** A crash in the middle ends the process before anything can be caught: the crash handler counts it, and only then. */
    @Test
    fun aCrashDuringTheCorrectionCountsAndAnyOtherCrashDoesNot() {
        older { c ->
            val preferences = c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE)
            fun failures() = preferences.getString("history_correction_failures", null)
            c.onCrash()
            assertNull("nothing was being corrected", failures())
            val correcting = c.javaClass.getDeclaredField("correctingHistory").apply { isAccessible = true }
            correcting.setBoolean(c, true)
            c.onCrash()
            assertEquals("1:1", failures())
            c.onCrash()
            assertEquals("once for one crash", "1:1", failures())
            // A start that was ended leaves the mark down, so a crash after it says nothing about the correction.
            assertNull(kotlinx.coroutines.withTimeoutOrNull(50) { c.correctHistoryAfterUpdateBestEffort() })
            c.onCrash()
            assertEquals("1:1", failures())
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.onCrash()
            assertNull(failures())
        }
    }

    /** An Error that is thrown on, and may end the process, is counted first, and once. */
    @Test
    fun anErrorThatIsThrownOnIsCountedBeforeIt() {
        older { c ->
            val failing = HistoryCorrectionParts(c).correction(readAgain = { _, _ -> throw StackOverflowError("invented") })
            c.javaClass.getDeclaredField("historyCorrection\$delegate").apply { isAccessible = true }.set(c, lazyOf(failing))
            assertTrue(runCatching { c.correctHistoryAfterUpdateBestEffort() }.exceptionOrNull() is StackOverflowError)
            c.onCrash()
            assertEquals("1:1", c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE).getString("history_correction_failures", null))
        }
    }

    /** The system is asked to keep the correction going as the start ends, without waiting for the correction or the rates. */
    @Test
    fun aStartWithACorrectionToDoAsksTheSystemToKeepItGoing() {
        UpgradeLedger.open(prepare = ::storedLedger) { c ->
            val works = androidx.work.WorkManager.getInstance(androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>())
            kotlinx.coroutines.withTimeout(60_000) {
                while (works.getWorkInfosForUniqueWork(HistoryCorrectionWorker.UNIQUE_WORK_NAME).get().isEmpty()) kotlinx.coroutines.delay(20)
            }
            assertEquals(LedgerWork.NONE, kotlinx.coroutines.withTimeout(120_000) { c.ledgerWork.first { it != LedgerWork.UPDATING } })
        }
    }

    /** After an error the owner sees his numbers, and opening the app again tries once more without a new process. */
    @Test
    fun openingTheAppAgainRetriesACorrectionThatAnErrorStopped() {
        older { c ->
            val formats = File(c.applicationContext.filesDir, "message-patterns/definitions.json")
            val kept = formats.readText()
            formats.writeText("broken")
            assertFalse(c.correctHistoryAfterUpdateBestEffort())
            assertEquals(LedgerWork.RETRY, c.ledgerWork.value)
            assertTrue("counted again while nothing runs", c.notificationCenterMetricsWorkflow.requiredReviewCount() > 0)
            formats.writeText(kept)
            c.retryHistoryCorrection()
            c.retryHistoryCorrection()
            assertEquals(LedgerWork.NONE, kotlinx.coroutines.withTimeout(120_000) { c.ledgerWork.first { it != LedgerWork.UPDATING } })
            assertEquals(1, c.appLogService.readAll().count { "History corrected after update" in it.message })
            c.retryHistoryCorrection()
            assertEquals("nothing left to retry", LedgerWork.NONE, c.ledgerWork.value)
        }
    }

    /** What the older version left waiting is not a number for the owner to chase before the correction is over. */
    @Test
    fun nothingIsCountedAsWaitingUntilTheCorrectionIsOver() {
        older { c ->
            val waiting = c.reviewRepository.countRequired()
            assertTrue(waiting > 0)
            assertEquals(0, c.notificationCenterMetricsWorkflow.requiredReviewCount())
            assertEquals(0, c.dashboardService.loadCurrentOverview().summary.reviewRequiredCount)
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.autoReviewWorkflow.runPass()
            assertEquals(c.autoReviewWorkflow.needsYou().messages, c.notificationCenterMetricsWorkflow.requiredReviewCount())
        }
    }

    @Test
    fun aReviewUpdateThatStopsOrATransactionUndoneInSilenceIsNotDone() {
        older { c ->
            val before = all(c)
            val stopped = { throw com.baraa.masroof.application.transaction.ReconciliationIncompleteException(1, "masked",
                com.baraa.masroof.application.transaction.ReconciliationCompletionPolicy.STAGE_REVIEW_UPDATE) }
            assertTrue(runCatching { HistoryCorrectionParts(c).correction(updateReviews = { stopped() }).run() }.isFailure)
            assertEquals(before, all(c))
            // What was written inside is gone when the transaction ends, and nothing threw: it must not count as done.
            var inside = 0
            val silent = HistoryCorrectionParts(c).correction(inTransaction = { work ->
                runCatching { c.withDatabaseTransaction { work(); inside = all(c).count { it !in before }; error("undone") } }
            })
            assertTrue(runCatching { silent.run() }.isFailure)
            assertTrue(inside > 0)
            assertEquals(before, all(c))
        }
    }

    @Test
    fun aMessageThatWasNotPostedKeepsItsRetry() {
        older { c ->
            val failed = raw("card-fee")
            c.processingRetryRepository.markRequired(listOf(failed, raw("bought")), Instant.parse("2026-10-20T09:00:00Z"), com.baraa.masroof.domain.model.ProcessingRetryMode.HISTORICAL_BATCH)
            HistoryCorrectionParts(c).correction(report = { it.copy(summary = it.summary.copy(failed = 1), failedRawSmsIds = setOf(failed)) }).run()
            assertEquals(listOf(failed), c.processingRetryRepository.listRetryableRawSmsIds(com.baraa.masroof.domain.model.ProcessingRetryMode.HISTORICAL_BATCH))
        }
    }

    @Test
    fun payLaterOrdersAreReadOnceTheInboxOpens() {
        val order = ProviderSmsRecord(null, "Tamara", "تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", Instant.parse("2026-03-14T09:00:00Z"))
        var closed = true
        UpgradeLedger.open(prepare = ::storedLedger, inbox = listOf(order), beforeInbox = { if (closed) throw SecurityException("no permission") },
            configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            assertTrue(c.paymentScheduleStore.all().isEmpty())
            closed = false
            assertFalse("the ledger is corrected already", c.correctHistoryAfterUpdateBestEffort())
            assertEquals(1, c.paymentScheduleStore.all().size)
        }
    }

    @Test
    fun aCardTheOlderVersionNeverReadIsTheOwnersFromHisOnlyAccountAndNothingAsks() {
        older { c ->
            c.cardRegistryRepository.delete(com.baraa.masroof.domain.model.CardReference(com.baraa.masroof.domain.model.Bank(UpgradeLedger.STC), "4545"))
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            settle(c)
            assertEquals("card:${UpgradeLedger.STC}:4545", c.financialTransactionRepository.findByRawSmsId(raw("wallet-buy"))?.sourceContainerId)
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            assertEquals(0, c.notificationCenterMetricsWorkflow.unregisteredCardCount())
        }
    }

    private class HistoryCorrectionParts(private val c: AppContainer) {
        fun correction(readAgain: suspend (Int, com.baraa.masroof.domain.model.RawSms) -> com.baraa.masroof.application.ingestion.SmsIngestionResult =
            { _, raw -> c.processStoredSmsUseCase.rereadForCorrection(raw) }, afterReconcile: suspend () -> Unit = {},
            report: (com.baraa.masroof.application.transaction.ReconciliationReport) -> com.baraa.masroof.application.transaction.ReconciliationReport = { it },
            updateReviews: suspend (com.baraa.masroof.application.transaction.ReconciliationReport) -> Unit = { c.reviewWorkflowService.completeReconciliation(it) },
            inTransaction: suspend (suspend () -> Unit) -> Unit = { work -> c.withDatabaseTransaction(work) }): HistoryCorrection {
            var read = 0
            return HistoryCorrection(c.rawSmsRepository, c.parsedEventRepository, c.reviewRepository, c.userCorrectionRepository, c.financialTransactionRepository,
                c.commitmentRepository, c.processingRetryRepository, upgradeRules = {}, readAgain = { readAgain(read++, it) }, discoverOwnership = { c.discoverFromStoredEvents() },
                reconcileAll = { c.transactionReconciliationService.reconcileStoredEventsDetailed().also { afterReconcile() }.let(report) },
                updateReviews = updateReviews, inTransaction = inTransaction)
        }
    }

    private fun older(inbox: List<ProviderSmsRecord> = emptyList(), block: suspend (AppContainer) -> Unit) =
        UpgradeLedger.open(prepare = ::storedLedger, inbox = inbox, configure = { it.autoReviewEnabled = false }, block = block)

    private fun storedLedger(context: Context) {
        // The owner had set the older version up, so the update starts with a correction to do.
        SharedPrefsOnboardingPreferencesRepository(context.getSharedPreferences(SharedPrefsOnboardingPreferencesRepository.PREFS_NAME, Context.MODE_PRIVATE))
            .setOnboardingCompleted(true)
        fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/upgrade/0.3.33/$name")) { name }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val file = context.getDatabasePath("masroof.db").apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db -> resource("ledger.sql").split(";\n").filter { it.isNotBlank() }.forEach { db.execSQL(it) } }
        File(context.filesDir, "message-patterns").apply { mkdirs() }.resolve("definitions.json").writeText(resource("definitions.json"))
    }

    private fun raw(id: String) = UpgradeLedger.message(id).raw.id

    private suspend fun settle(c: AppContainer) {
        c.refreshReviewQueue()
        repeat(6) { if (!c.autoReviewWorkflow.runPass().changed) return }
    }

    private suspend fun decided(c: AppContainer): List<FinancialTransaction> =
        UpgradeLedger.decided.map { requireNotNull(c.financialTransactionRepository.findByRawSmsId(raw(it))) } +
            requireNotNull(c.financialTransactionRepository.getById(UpgradeLedger.ADDED)).also { assertNotNull(it) }

    private suspend fun all(c: AppContainer) = c.financialTransactionRepository.listAll().map(::line).sorted()

    /** Every movement the owner said nothing about: its messages' names, what it is, how much, where from and to, and when. */
    private suspend fun automatic(c: AppContainer): List<String> {
        val names = UpgradeLedger.messages.associate { it.raw.id to it.id }
        return c.financialTransactionRepository.listAll().mapNotNull { tx ->
            val messages = c.financialTransactionRepository.listRawSmsIds(tx.id).map { names.getValue(it) }.sorted()
            if (tx.id == UpgradeLedger.ADDED || tx.id == UpgradeLedger.ADDED_UNREAD || messages.any { it in UpgradeLedger.decided }) null else "$messages ${line(tx)}"
        }.sorted()
    }

    private fun line(tx: FinancialTransaction) = "${tx.type} ${tx.amount.amount.setScale(2, RoundingMode.HALF_EVEN)} ${tx.amount.currency} " +
        "${tx.sourceContainerId} -> ${tx.destinationContainerId} ${tx.occurredAt} ${tx.categoryId}"
}
