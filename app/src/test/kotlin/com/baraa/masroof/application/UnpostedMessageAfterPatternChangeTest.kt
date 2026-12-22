package com.baraa.masroof.application

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.application.review.ReviewWorkflowService
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardConfiguration
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardRole
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/**
 * A message read completely that still waits (here: for its card's owner) must post when its answer comes, even if
 * the pattern configuration was saved in between. Through the real [AppContainer] wiring, with an invented message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UnpostedMessageAfterPatternChangeTest {
    @Test
    fun purchaseWaitingForItsCard_postsAfterAnotherBanksAccountSetUpChangedThePatterns() = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val inbox = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> =
                sequenceOf(InboxRow.Valid(ProviderSmsRecord(null, "SNB-AlAhli", PURCHASE, Instant.parse("2026-09-15T09:30:00Z"))))
        }
        val container = AppContainer(TestStorageContext(host, STORAGE), smsDataSourceOverride = inbox)
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = false
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(60_000) { container.awaitStartupMaintenance() })

            assertEquals(1, container.historicalSmsScanner.scan().parsed)
            assertTrue("The purchase waits for its card's owner", container.financialTransactionRepository.listAll().isEmpty())

            // Any save of the pattern configuration: here another bank's account set-up.
            val patterns = container.messagePatternsWorkflow
            val account = patterns.confirmPatternAccount("BANK_BARQ", "5678")
            patterns.configureBankAccount(patterns.load().generation, "BANK_BARQ", account.id, "SAR", personalLoan = false)

            // The owner answers: the card is his.
            val card = CardReference(Bank("BANK_SNB"), "4321")
            container.onboardingOwnershipWorkflow.confirmCardOwned(card)
            container.settingsRegistryWorkflow.configureCard(card, CardConfiguration(network = null, type = CardType.CREDIT, role = CardRole.STANDALONE))
            container.reviewWorkflowService.reconcileOwnershipChange(ReviewWorkflowService.OwnershipChange.Card(card))

            assertEquals("25.50", container.financialTransactionRepository.listAll().single().amount.amount.toPlainString())
            // The whole refresh finishes too; before, it stopped on this message every time.
            container.refreshReviewQueue()
            assertEquals(1, container.financialTransactionRepository.listAll().size)
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            File(host.filesDir, STORAGE).deleteRecursively()
        }
    }

    private companion object {
        const val STORAGE = "unposted-after-pattern-change"
        const val PURCHASE = "شراء-POS\nبـ25.50 SAR\nمن TEST SHOP\nإئتمانية **4321 (أثير)\nفي 2026-09-15 12:30\nالصرف المتبقي 900 SAR"
    }
}
