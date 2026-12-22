package com.baraa.masroof.application

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/**
 * A bank that reports one debit twice (a plain «outgoing transfer», then the installment or the fee minutes later)
 * must count it once. Through the real [AppContainer] wiring, messages arriving live, with invented messages.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SameOperationTwoNoticesTest {
    @Test
    fun installmentAndFeeEachReportedAlsoAsAPlainTransfer_countOnceAndAnUnrelatedTransferStays() = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val inbox = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = emptySequence()
        }
        val container = AppContainer(TestStorageContext(host, STORAGE), smsDataSourceOverride = inbox)
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = false
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(60_000) { container.awaitStartupMaintenance() })

            // The owner's account in that bank, set up on the bank account screen with its personal financing.
            val patterns = container.messagePatternsWorkflow
            val account = patterns.confirmPatternAccount(BANK, "1234")
            patterns.configureBankAccount(patterns.load().generation, BANK, account.id, "SAR", personalLoan = true)

            val messages = listOf(
                "t1" to (transfer("100.00") to "2026-09-15T09:30:00Z"),
                "i1" to (installment("100.00", "12:39") to "2026-09-15T09:39:00Z"),
                "t2" to (transfer("40.00") to "2026-09-15T09:50:00Z"),
                "f2" to (fee("40.00", "12:54") to "2026-09-15T09:54:00Z"),
                // Another day, another amount: a real transfer that stays.
                "t3" to (transfer("75.00") to "2026-09-16T07:00:00Z"),
            )
            val raw = mutableMapOf<String, String>()
            for ((key, message) in messages) {
                val (body, at) = message
                val sms = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, SENDER, body, Instant.parse(at)))
                raw[key] = sms.id
                container.processRawSmsUseCase.ingest(sms, logOutcome = false)
            }

            fun check(stage: String) = runBlocking {
                val ledger = container.financialTransactionRepository
                val all = ledger.listAll().map { "${it.type} ${it.amount} ${it.sourceContainerId} ${it.destinationContainerId} ${it.occurredAt} ${it.linkedParsedEventIds.size}" }
                val installment = ledger.findByRawSmsId(raw.getValue("i1"))
                assertNotNull("$stage: the installment posts", installment)
                assertEquals("$stage: the plain notice joins the installment $all", installment!!.id, ledger.findByRawSmsId(raw.getValue("t1"))?.id)
                assertEquals(FinancialTransactionType.LOAN_REPAYMENT, installment.type)
                val fee = ledger.findByRawSmsId(raw.getValue("f2"))
                assertNotNull("$stage: the fee posts", fee)
                assertEquals("$stage: the plain notice joins the fee", fee!!.id, ledger.findByRawSmsId(raw.getValue("t2"))?.id)
                assertEquals(FinancialTransactionType.FEE, fee.type)
                assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, ledger.findByRawSmsId(raw.getValue("t3"))?.type)
                val fromAccount = ledger.listAll().filter { it.sourceContainerId?.startsWith("account:$BANK:") == true }
                assertEquals("$stage: ${fromAccount.map { it.type to it.amount }}", 3, fromAccount.size)
            }
            check("live")
            container.refreshReviewQueue()
            check("after the whole refresh")
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            File(host.filesDir, STORAGE).deleteRecursively()
        }
    }

    // No time line: the notice is dated by its arrival, minutes before the installment, as on the phone.
    private fun transfer(amount: String) = "حوالة صادرة\nمن: XX1234\nمبلغ: $amount SAR"
    private fun installment(amount: String, time: String) =
        "خصم قسط تمويل\nPersonal Finance : نوع التمويل\n$amount : القسط المستحق\n1500.00 : اجمالي المبلغ المتبقي\nXX1234 : رقم الحساب\n2026-09-15 : التاريخ\n$time : الوقت"
    private fun fee(amount: String, time: String) =
        "خصم رسوم\n$amount SAR : المبلغ، العملة\nLATEFEES : السبب\nXX1234 : رقم الحساب\n2026-09-15 : التاريخ\n$time : الوقت"

    private companion object {
        const val STORAGE = "same-operation-two-notices"
        const val BANK = "BANK_EMIRATES_NBD"
        const val SENDER = "EmiratesNBD"
    }
}
