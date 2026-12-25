package com.baraa.masroof.application.credit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** Through the real [AppContainer], so the cards registry and the card's due are the ones the app uses. Invented bank cards and amounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SupplementaryCardDueTest {
    private val bank = Bank("BANK_SAB")
    private val told = Instant.now().minusSeconds(5 * 86_400)

    /** Regression: what a supplementary card bought after the primary card's last balance was missing from what is owed on them. */
    @Test fun whatTheSecondCardBoughtAfterTheLastBalanceIsOwedToo() = fixture { c ->
        for (last4 in listOf("1111", "2222", "3333")) CardReference(bank, last4).let { card ->
            c.cardRegistryRepository.setOwnership(card, OwnershipStatus.OWNED)
            c.cardRegistryRepository.updateCardType(card, CardType.CREDIT)
        }
        c.cardRegistryRepository.setPrimaryCard(CardReference(bank, "1111"))
        c.cardRegistryRepository.setSupplementaryCard(CardReference(bank, "2222"), "1111")
        c.cardCompanionWorkflow.setup(bank, "1111", BigDecimal("1000"), 25)
        suspend fun moved(id: String, type: FinancialTransactionType, amount: String, days: Long, from: String? = null, to: String? = null) =
            c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id, type, Money.of(amount, Currency.SAR), told.plusSeconds(days * 86_400),
                from?.let { "card:BANK_SAB:$it" }, to?.let { "card:BANK_SAB:$it" }, "Shop", null, null, emptyList(), occurredAtZone = "Asia/Riyadh"))
        suspend fun owed() = c.cardCompanionWorkflow.dues(listOf(bank to "1111"),
            mapOf(CardCompanionWorkflow.cardKey(bank, "1111") to CardCompanionWorkflow.SmsFacts(available = Money.of("900", Currency.SAR), availableAt = told))).values.single().amountHalalas
        moved("own", FinancialTransactionType.EXPENSE, "10", 1, from = "1111")
        assertEquals(110_00L, owed())
        moved("second", FinancialTransactionType.EXPENSE, "40", 2, from = "2222")
        assertEquals("its purchase", 150_00L, owed())
        moved("back", FinancialTransactionType.REFUND, "15", 3, to = "2222")
        assertEquals("what came back to it", 135_00L, owed())
        // Already inside the balance the bank said, and a card with a limit of its own.
        moved("before", FinancialTransactionType.EXPENSE, "70", -1, from = "2222")
        moved("other", FinancialTransactionType.EXPENSE, "80", 2, from = "3333")
        assertEquals("nothing else", 135_00L, owed())
    }

    private fun fixture(block: suspend (AppContainer) -> Unit) = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val storage = "second-card-${UUID.randomUUID()}"
        val container = AppContainer(TestStorageContext(host, storage), smsDataSourceOverride = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = emptySequence()
        })
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = false
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(60_000) { container.awaitStartupMaintenance() })
            block(container)
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            File(host.filesDir, storage).deleteRecursively()
        }
    }
}
