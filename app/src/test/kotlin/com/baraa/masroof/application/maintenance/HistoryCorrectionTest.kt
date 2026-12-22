package com.baraa.masroof.application.maintenance

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.sms.model.ProviderSmsRecord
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

    private class HistoryCorrectionParts(private val c: AppContainer) {
        fun correction(readAgain: suspend (Int, com.baraa.masroof.domain.model.RawSms) -> com.baraa.masroof.application.ingestion.SmsIngestionResult =
            { _, raw -> c.processStoredSmsUseCase.rereadForCorrection(raw) }, afterReconcile: () -> Unit = {}): HistoryCorrection {
            var read = 0
            return HistoryCorrection(c.rawSmsRepository, c.parsedEventRepository, c.reviewRepository, c.userCorrectionRepository, c.financialTransactionRepository,
                c.commitmentRepository, c.processingRetryRepository, upgradeRules = {}, readAgain = { readAgain(read++, it) }, discoverOwnership = { c.discoverFromStoredEvents() },
                reconcileAll = { c.transactionReconciliationService.reconcileStoredEventsDetailed().also { afterReconcile() } },
                updateReviews = { c.reviewWorkflowService.completeReconciliation(it) }, inTransaction = { work -> c.withDatabaseTransaction(work) })
        }
    }

    private fun older(inbox: List<ProviderSmsRecord> = emptyList(), block: suspend (AppContainer) -> Unit) =
        UpgradeLedger.open(prepare = ::storedLedger, inbox = inbox, configure = { it.autoReviewEnabled = false }, block = block)

    private fun storedLedger(context: Context) {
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
            if (tx.id == UpgradeLedger.ADDED || messages.any { it in UpgradeLedger.decided }) null else "$messages ${line(tx)}"
        }.sorted()
    }

    private fun line(tx: FinancialTransaction) = "${tx.type} ${tx.amount.amount.setScale(2, RoundingMode.HALF_EVEN)} ${tx.amount.currency} " +
        "${tx.sourceContainerId} -> ${tx.destinationContainerId} ${tx.occurredAt} ${tx.categoryId}"
}
