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
                { it.correction(readAgain = { n, raw -> if (n >= 9) error("stopped") else c.processStoredSmsUseCase.rereadForCorrection(raw) }) },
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
    fun aWriteRightAfterTheCorrectionIsNoSignThatItWasUndone() {
        older { c ->
            val touched = HistoryCorrectionParts(c).correction(inTransaction = { work ->
                c.withDatabaseTransaction { work() }
                // The owner, or a message, reaches one of the corrected movements before it is looked at again.
                val one = c.financialTransactionRepository.listAll().first { it.linkedParsedEventIds.isNotEmpty() }
                c.financialTransactionRepository.update(one.copy(merchant = "Named right after"))
            })
            assertTrue(touched.run().rebuilt > 0)
        }
    }

    @Test
    fun theOwnerCanGoBackToTheLedgerBeforeTheCorrectionAndItIsNotCorrectedAgain() {
        older { c ->
            val before = all(c)
            val formats = File(c.applicationContext.filesDir, "message-patterns/definitions.json")
            val formatsBefore = formats.readText()
            assertNull("nothing to go back to before it ran", c.ledgerBeforeCorrection())
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            assertTrue(all(c) != before)
            val database = c.applicationContext.getDatabasePath("masroof.db")
            assertEquals(com.baraa.masroof.application.backup.BackupImportOutcome.SuccessNeedsRestart, c.returnToLedgerBeforeCorrection())
            assertEquals(formatsBefore, formats.readText())
            SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT id, type, amountDecimal FROM financial_transaction ORDER BY id", null).use { rows ->
                    val now = generateSequence { if (rows.moveToNext()) Triple(rows.getString(0), rows.getString(1), rows.getString(2)) else null }.toList()
                    assertEquals(before.size, now.size)
                }
            }
            val preferences = c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE)
            assertEquals("the correction stays marked as done", 1, preferences.getInt("history_corrected", 0))
            assertNull("the way back is used once", c.ledgerBeforeCorrection())
        }
    }

    /**
     * A ledger corrected already is still changed by a later version (waiting messages, a bank's one account, salaries):
     * all of it is kept first, nothing starts without that, and going back brings back what lies beside the ledger too.
     */
    @Test
    fun aCorrectedLedgerIsKeptBeforeALaterVersionChangesItAndHeCanGoBackToAllOfIt() {
        older { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            val decisions = File(c.applicationContext.filesDir, "auto-review/decisions.json")
            fun kept() = c.ledgerCopies.listFiles().orEmpty().filter { it.name.startsWith("u") }
            fun opening(amount: String) = c.accountOpeningBalanceStore.save(com.baraa.masroof.application.dashboard.AccountOpeningBalance(UpgradeLedger.SNB, "2345", amount, "SAR", "2026-05-01"))
            opening("500.00")
            val before = all(c)
            val decided = decisions.takeIf { it.isFile }?.readText()
            // No room for it: neither pass starts.
            val aside = File(c.ledgerCopies.parentFile, "aside")
            assertTrue(c.ledgerCopies.renameTo(aside))
            c.ledgerCopies.writeText("in the way")
            c.rereadWaitingAfterUpdateBestEffort()
            c.runAutoReviewBestEffort()
            assertEquals(before, all(c))
            assertEquals(decided, decisions.takeIf { it.isFile }?.readText())
            assertTrue(c.ledgerCopies.delete() && aside.renameTo(c.ledgerCopies))

            c.rereadWaitingAfterUpdateBestEffort()
            c.runAutoReviewBestEffort()
            assertTrue("the passes decided something", decisions.readText() != decided)
            c.runAutoReviewBestEffort()
            val copy = kept().single()
            assertEquals(copy, c.ledgerBeforeCorrection())
            opening("999.00")

            assertEquals(com.baraa.masroof.application.backup.BackupImportOutcome.SuccessNeedsRestart, c.returnToLedgerBeforeCorrection())
            assertEquals(decided, decisions.takeIf { it.isFile }?.readText())
            assertEquals("500.00", c.accountOpeningBalanceStore.load().single { it.maskedNumber == "2345" }.amount)
            SQLiteDatabase.openDatabase(c.applicationContext.getDatabasePath("masroof.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM financial_transaction", null).use { it.moveToFirst(); assertEquals(before.size, it.getInt(0)) }
            }
            assertTrue("the way back before the correction is there again", c.ledgerBeforeCorrection()!!.name.startsWith("v"))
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

    /**
     * The whole way of an updated phone, in both orders: a statement applied while the correction had given up and the
     * correction after it, or the correction first. Then messages that come late, then the statement taken back.
     */
    @Test
    fun aStatementAndTheCorrectionGiveTheSameTotalsInEitherOrderAndWithLateMessages() {
        class Way(val afterBoth: Map<String, String>, val afterLate: Map<String, String>, val afterUndo: Map<String, String>)
        fun way(statementFirst: Boolean?): Way {
            var way: Way? = null
            older { c ->
                val preferences = c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE)
                suspend fun apply() { c.statementUploads.apply(c.statementUploads.preview(listOf(octoberStatement()))); settle(c) }
                if (statementFirst == true) {
                    preferences.edit().putString("history_correction_failures", "1:3").commit()
                    apply()
                    assertFalse("nothing was corrected by applying", preferences.contains("history_corrected"))
                    assertStatementAgrees(c, "applied before the correction")
                    preferences.edit().remove("history_correction_failures").commit()
                }
                assertTrue(c.correctHistoryAfterUpdateBestEffort())
                settle(c)
                if (statementFirst == false) apply()
                if (statementFirst != null) assertStatementAgrees(c, "both, statementFirst=$statementFirst")
                val both = totals(c)
                late(c)
                repeat(2) { c.statementUploads.meetLateMessages() }
                if (statementFirst != null) assertStatementAgrees(c, "late, statementFirst=$statementFirst")
                val late = totals(c)
                if (statementFirst != null) { assertEquals(0, c.statementUploads.undoLast()?.kept); settle(c) }
                way = Way(both, late, totals(c))
            }
            return requireNotNull(way)
        }
        val statementFirst = way(true)
        val correctionFirst = way(false)
        val noStatement = way(null)
        assertEquals(correctionFirst.afterBoth, statementFirst.afterBoth)
        assertEquals(correctionFirst.afterLate, statementFirst.afterLate)
        // A late message is about a movement the statement told of already: it moves no total.
        assertEquals(correctionFirst.afterBoth, correctionFirst.afterLate)
        assertEquals(noStatement.afterLate, correctionFirst.afterUndo)
        assertEquals(noStatement.afterLate, statementFirst.afterUndo)
    }

    /** Applying waits for the correction instead of comparing the statement with movements that are about to change. */
    @Test
    fun aStatementAppliedWhileTheCorrectionIsDueIsAppliedAfterIt() {
        older { c ->
            c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE).edit().putString("history_correction_attempts", "1:3").commit()
            c.statementUploads.apply(c.statementUploads.preview(listOf(octoberStatement())))
            assertEquals(1, c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE).getInt("history_corrected", 0))
            settle(c)
            assertStatementAgrees(c, "applied after it")
        }
    }

    /**
     * The owner's own way: a corrected ledger, an order and a payment after he read his banks, his statements with those
     * figures, one tap, then purchases the statement does not know, and undo. Every figure is compared at every step.
     */
    @Test
    fun statementsWithHisFiguresThenNewPurchasesThenUndoKeepEveryFigure() {
        val riyals = com.baraa.masroof.core.money.Currency.SAR
        fun order(id: String, store: String, first: String) = com.baraa.masroof.application.commitment.PaymentSchedule(id, com.baraa.masroof.application.commitment.PaymentScheduleOrigin.TAMARA, store,
            com.baraa.masroof.application.commitment.PaymentSchedules.monthly(java.time.LocalDate.parse(first), List(3) { com.baraa.masroof.core.money.Money.of("75.00", riyals) }))
        val figures = com.baraa.masroof.application.statement.PickedStatement("figures.csv") { ("# masroof-statement-v1\n# actualAt=2026-11-01T10:00:00\n# actualBalance=${UpgradeLedger.STC};7123;1000.00\n" +
            "# payLater=TAMARA;1\n# order=Listed Store;2;3;75.00;2026-11-03;150.00\n").toByteArray().inputStream() }
        suspend fun bought(c: AppContainer) = message(c, "riyal-after", FinancialTransactionType.EXPENSE, "30.00", "2026-11-02", wallet)
        suspend fun later(c: AppContainer) {
            message(c, "dollar-after", FinancialTransactionType.EXPENSE, "20.00", "2026-11-02", wallet, foreign = true, rate = false)
            message(c, "riyal-later", FinancialTransactionType.EXPENSE, "12.00", "2026-11-03", wallet)
            repeat(2) { c.statementUploads.meetLateMessages() }
        }
        suspend fun balance(c: AppContainer) = c.dashboardService.loadCurrentOverview().accountBalances.singleOrNull { it.maskedNumber == "7123" }?.balance?.amount?.toPlainString()
        suspend fun november(c: AppContainer) = totals(c).filterKeys { it.startsWith("2026-11") }

        // The same messages with no statement at all: where the undo must lead back to.
        var without: Map<String, String> = emptyMap()
        older { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort()); settle(c)
            bought(c); later(c); settle(c)
            without = totals(c)
        }
        older { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort()); settle(c)
            c.paymentScheduleStore.put(order("listed", "Listed Store", "2026-10-03"))
            c.paymentScheduleStore.put(order("after", "Bought After", "2026-11-02"))
            c.paymentScheduleBook.markPaid("listed", 2, java.time.LocalDate.parse("2026-11-03"))
            bought(c)
            val orders = c.paymentScheduleBook.schedules().toSet()
            val opening = balance(c)
            val files = listOf(octoberStatement("2026-10-31,DEBIT,80.00,شراء متجر"), figures)
            val preview = c.statementUploads.preview(files)
            assertTrue("${preview.refused}", preview.refused.isEmpty())
            c.statementUploads.apply(preview)
            settle(c)
            assertStatementAgrees(c, "applied", "10.50")
            assertEquals("what he bought after reading comes off once", "970.00", balance(c))
            assertEquals(mapOf("2026-11 EXPENSE" to "30.00").values.toList(), november(c).values.toList())
            assertEquals(setOf("Listed Store", "Bought After"), c.paymentScheduleBook.schedules().map { it.name }.toSet())
            assertEquals(java.time.LocalDate.parse("2026-11-03"), c.paymentScheduleBook.schedules().single { it.id == "listed" }.payments[1].markedPaidOn)

            later(c)
            settle(c)
            assertStatementAgrees(c, "new purchases", "10.50")
            // Thirty and twelve riyals, and twenty dollars at the peg: none of them is the line of the thirty-first.
            assertEquals(listOf("117.00"), november(c).values.toList())
            assertTrue("the same files change nothing", c.statementUploads.preview(files).plan.let { it.added.isEmpty() && it.corrected.isEmpty() && it.actuals == null })

            assertEquals(0, c.statementUploads.undoLast()?.kept)
            settle(c)
            assertEquals(without, totals(c))
            assertEquals(orders, c.paymentScheduleBook.schedules().toSet())
            assertEquals(opening, balance(c))
        }
    }

    private val wallet = "account:${UpgradeLedger.STC}:7123"

    /** Everything that moved on the wallet in October: what its messages tell of, and what no message told of yet. */
    private fun octoberStatement(vararg more: String) = com.baraa.masroof.application.statement.PickedStatement("october.csv") {
        ("# masroof-statement-v1\n# periodStart=2026-10-01\n# periodEnd=2026-10-31\nbankId,accountMasked,bookedAt,direction,amount,currency,description\n" +
            listOf("2026-10-12,DEBIT,300.00,سحب صراف", "2026-10-12,DEBIT,7.00,رسوم سحب", "2026-10-13,CREDIT,250.00,اضافة اموال", "2026-10-14,DEBIT,37.00,شراء متجر",
                "2026-10-15,DEBIT,133.40,حوالة صادرة", "2026-10-18,DEBIT,61.00,شراء متجر", "2026-10-19,DEBIT,76.10,شراء متجر دولي", "2026-10-20,DEBIT,45.00,سحب صراف",
                "2026-10-21,CREDIT,500.00,حوالة واردة من SA0045000000000000004321").plus(more).joinToString("\n") { row ->
                row.split(',').let { (date, side, amount, text) -> "${UpgradeLedger.STC},7123,$date,$side,$amount,SAR,$text" } } + "\n").toByteArray().inputStream()
    }

    private suspend fun message(c: AppContainer, id: String, type: FinancialTransactionType, amount: String, date: String, source: String?, destination: String? = null, foreign: Boolean = false, rate: Boolean = foreign) {
        val at = Instant.parse("${date}T09:00:00Z")
        val bank = com.baraa.masroof.domain.model.Bank((source ?: destination)?.split(':')?.get(1) ?: UpgradeLedger.STC)
        val money = com.baraa.masroof.core.money.Money.of(amount, if (foreign) com.baraa.masroof.core.money.Currency.USD else com.baraa.masroof.core.money.Currency.SAR)
        c.rawSmsRepository.insertIfAbsent(com.baraa.masroof.domain.model.RawSms("raw-$id", "x", "late $id", at, "raw-$id", com.baraa.masroof.sms.hash.SmsBodyHasher.sha256Hex("late $id")))
        c.parsedEventRepository.save(com.baraa.masroof.domain.model.ParsedEvent("event-$id", "raw-$id", bank, com.baraa.masroof.domain.model.MessageFamily.PURCHASE,
                if (destination != null) com.baraa.masroof.domain.model.MoneyDirection.INCOMING else com.baraa.masroof.domain.model.MoneyDirection.OUTGOING, money, null, null, null, null, "Shop", null, at, null,
                com.baraa.masroof.domain.model.Confidence(1.0), com.baraa.masroof.domain.model.ParseStatus.SUCCESS), com.baraa.masroof.parsing.model.ParsedEventDetails())
        c.financialTransactionRepository.save(FinancialTransaction("late-$id", type, money, at, source, destination, "Shop", null, null, listOf("event-$id"),
                "3.75".toBigDecimal().takeIf { rate }, com.baraa.masroof.domain.model.ExchangeRateSource.entries.first().takeIf { rate }, UpgradeLedger.zone.id), listOf("raw-$id"))
    }

    /** A riyal purchase, a foreign one, one that names no account, and the two sides of a transfer between his accounts. */
    private suspend fun late(c: AppContainer) {
        suspend fun message(id: String, type: FinancialTransactionType, amount: String, day: Int, source: String?, destination: String? = null, foreign: Boolean = false) =
            message(c, id, type, amount, "2026-10-%02d".format(day), source, destination, foreign)
        message("riyal", FinancialTransactionType.EXPENSE, "61.00", 18, wallet)
        message("dollar", FinancialTransactionType.EXPENSE, "20.00", 19, wallet, foreign = true)
        message("nowhere", FinancialTransactionType.CASH_WITHDRAWAL, "45.00", 20, null)
        message("in", FinancialTransactionType.EXTERNAL_TRANSFER_IN, "500.00", 21, null, wallet)
        message("out", FinancialTransactionType.EXTERNAL_TRANSFER_OUT, "500.00", 21, "account:${UpgradeLedger.SAB}:4321")
    }

    /** What the wallet's October comes to is what its statement says, to the halala. */
    private suspend fun assertStatementAgrees(c: AppContainer, step: String, stated: String = "90.50") {
        val from = Instant.parse("2026-09-30T21:00:00Z"); val to = Instant.parse("2026-10-31T21:00:00Z")
        val rows = c.financialTransactionRepository.listOccurredBetween(from, to)
        val moved = rows.fold(java.math.BigDecimal.ZERO) { sum, tx ->
            fun mine(id: String?) = id == wallet || id == "card:${UpgradeLedger.STC}:4545"
            when { mine(tx.sourceContainerId) == mine(tx.destinationContainerId) -> sum; mine(tx.sourceContainerId) -> sum - tx.amount.amount; else -> sum + tx.amount.amount }
        }
        assertEquals(step + rows.sortedBy { it.occurredAt }.joinToString("") { "\n${it.id} ${it.type} ${it.amount.amount} ${it.sourceContainerId} -> ${it.destinationContainerId}" }, stated, moved.setScale(2).toPlainString())
    }

    /** By month and kind, in riyals: transfers between his own accounts stand apart from what came in and went out. */
    private suspend fun totals(c: AppContainer): Map<String, String> = c.financialTransactionRepository.listAll().groupBy { "${it.occurredAt.atZone(UpgradeLedger.zone).let { at -> "${at.year}-${at.monthValue}" }} ${it.type}" }
        .mapValues { (_, rows) -> rows.fold(java.math.BigDecimal.ZERO) { sum, tx -> sum + tx.amount.amount * if (tx.amount.currency == com.baraa.masroof.core.money.Currency.SAR) java.math.BigDecimal.ONE else "3.75".toBigDecimal() }.setScale(2).toPlainString() }
        .toSortedMap()

    @Test
    fun aBankReadForTheFirstTimeBringsItsOlderMessagesOnceAndItsStatementLinesGiveWay() {
        val inbox = listOf(
            // Before the ledger starts: it stays out, like everything else of that time.
            rajhi("حوالة داخلية واردة\nمبلغ:SAR 333\nالى:1111\nمن:اسم مخترع\nمن:2222\nفي:26-1-9 12:00", "2026-01-09T09:00:00Z"),
            rajhi("حوالة داخلية واردة\nمبلغ:SAR 300\nالى:1111\nمن:اسم مخترع\nمن:2222\nفي:26-8-9 12:00", "2026-08-09T09:00:00Z"),
            rajhi("رمز مؤقت:0000\nلـ :تحويل محلي - التطبيق\nالمبلغ:SAR 700.00", "2026-08-10T08:59:00Z"),
            rajhi("حوالة محلية صادرة\nمصرف:SNB\nمن:1111\nمبلغ:SAR 700\nالى:اسم مخترع\nالى:2222\nالرسوم:SAR 0.58\nفي:26-8-10 12:00", "2026-08-10T09:00:00Z"),
            rajhi("قسط شركة تمويلية\nمبلغ: SAR 500.25\nمن: 1111\n26/9/27 10:15", "2026-09-27T07:15:00Z"),
            // The owner closed this order since: its old reminder must not open it again.
            ProviderSmsRecord(null, "Tamara", "دفعة قادمة بقيمة 75.00 SAR لطلبك من متجر تجريبي مستحقة خلال يومين", Instant.parse("2026-09-28T09:00:00Z")),
        )
        var closed = true
        var asked = 0
        UpgradeLedger.open(prepare = ::storedLedger, inbox = inbox, configure = { it.autoReviewEnabled = false },
            beforeInbox = { asked++; if (closed) throw com.baraa.masroof.sms.datasource.SmsPermissionException() }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            settle(c)
            // Until now the app knew this account from its statement only.
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            val statement = "# masroof-statement-v1\n# periodStart=2026-08-01\n# periodEnd=2026-08-31\n" +
                "bankId,accountMasked,bookedAt,direction,amount,currency,description\n" +
                "BANK_ALRAJHI,1111,2026-08-09,CREDIT,300.00,SAR,حوالة واردة\n" +
                "BANK_ALRAJHI,1111,2026-08-10,DEBIT,700.00,SAR,حوالة صادرة\n" +
                "BANK_ALRAJHI,1111,2026-08-10,DEBIT,0.58,SAR,رسوم حوالة\n"
            val plan = c.statementUploads.preview(listOf(com.baraa.masroof.application.statement.PickedStatement("statement.csv") { statement.toByteArray().inputStream() }))
            assertTrue("${plan.refused}", plan.refused.isEmpty())
            c.statementUploads.apply(plan)
            assertEquals(3, ofRajhi(c).size)
            val others = all(c) - ofRajhi(c).map(::line).toSet()
            val waiting = c.autoReviewWorkflow.needsYou().total
            val orders = c.paymentScheduleStore.all()

            c.readLearnedBanksBestEffort()
            assertEquals("the inbox was closed", 3, ofRajhi(c).size)
            closed = false
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("EXTERNAL_TRANSFER_IN 300.00", "EXTERNAL_TRANSFER_OUT 700.00", "FEE 0.58", "LOAN_REPAYMENT 500.25"), kinds(c))
            for (tx in ofRajhi(c).filter { it.type != FinancialTransactionType.FEE }) {
                assertEquals("${tx.type} stands on its message", 1, c.financialTransactionRepository.listRawSmsIds(tx.id).size)
            }
            assertEquals(others, all(c) - ofRajhi(c).map(::line).toSet())
            assertEquals("Tamara and Tabby are not read again", orders, c.paymentScheduleStore.all())
            assertEquals("nothing new waits for the owner", waiting, c.autoReviewWorkflow.needsYou().total)
            assertTrue("the way back is the ledger this version found", c.ledgerBeforeCorrection()!!.name.startsWith("u2-"))

            val times = asked
            c.readLearnedBanksBestEffort()
            assertEquals("read once", times, asked)
        }
    }

    @Test
    fun theOtherSideOfHisOwnTransferComesWithTheOlderMessagesAndJoinsIt() {
        val out = rajhi("حوالة محلية صادرة\nمصرف:SNB\nمن:1111\nمبلغ:SAR 800\nالى:اسم مخترع\nالى:2345\nالرسوم:SAR 0.58\nفي:26-9-12 12:00", "2026-09-12T09:00:00Z")
        UpgradeLedger.open(prepare = ::storedLedger, inbox = listOf(out), configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            val received = com.baraa.masroof.sms.mapper.AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, "SNB-AlAhli",
                "حوالة واردة محلية\nمبلغ 800 SAR\nمن حساب *1111\nلحساب *2345\nبنك RAJHI BANK\nفي 12/09/26 12:01", Instant.parse("2026-09-12T09:01:00Z")))
            c.processRawSmsUseCase.ingest(received, logOutcome = false)
            settle(c)
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("FEE 0.58", "SELF_TRANSFER 800.00"), kinds(c))
            assertEquals(2, c.financialTransactionRepository.listRawSmsIds(ofRajhi(c).single { it.type == FinancialTransactionType.SELF_TRANSFER }.id).size)
        }
    }

    @Test
    fun aReadingOfANewBankThatWasStoppedInTheMiddleIsFinishedAtTheNextStart() {
        val message = rajhi("حوالة داخلية واردة\nمبلغ:SAR 300\nالى:1111\nمن:اسم مخترع\nمن:2222\nفي:26-8-9 12:00", "2026-08-09T09:00:00Z")
        UpgradeLedger.open(prepare = ::storedLedger, inbox = listOf(message), configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            // Stored, and the app was gone before anything was worked out from it.
            c.historicalSmsBatchProcessor.startBatch(bankScopes = setOf(com.baraa.masroof.domain.model.Bank("BANK_ALRAJHI")))
                .ingest(com.baraa.masroof.sms.mapper.AndroidSmsMapper.toRawSms(message))
            assertTrue(ofRajhi(c).isEmpty())
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("EXTERNAL_TRANSFER_IN 300.00"), kinds(c))
        }
    }

    /** A bank with new formats that is missing from [com.baraa.masroof.application.BANKS_LEARNED_LATER] would show an updated ledger nothing until its next message. */
    @Test
    fun everyBankThatGotItsFormatsLaterIsReadBack() {
        val readBefore = setOf("BANK_ALINMA", "BANK_ALJAZIRA", "BANK_BARQ", "BANK_EMIRATES_NBD", "BANK_SAB", "BANK_SNB", "BANK_STC")
        val bundled = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>().assets.list("bank-patterns").orEmpty()
            .filter { it.endsWith(".patterns.json") }.mapTo(hashSetOf()) { it.removeSuffix(".patterns.json") }
        assertEquals(bundled - readBefore, com.baraa.masroof.application.BANKS_LEARNED_LATER)
    }

    private fun rajhi(body: String, at: String) = ProviderSmsRecord(null, "AlRajhiBank", body, Instant.parse(at))

    private suspend fun ofRajhi(c: AppContainer) = c.financialTransactionRepository.listAll()
        .filter { "account:BANK_ALRAJHI:1111" in listOf(it.sourceContainerId, it.destinationContainerId) }

    private suspend fun kinds(c: AppContainer) = ofRajhi(c).map { "${it.type} ${it.amount.amount.setScale(2, RoundingMode.HALF_EVEN)}" }.sorted()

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
