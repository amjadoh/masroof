package com.baraa.masroof.application

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.application.review.auto.AutoDecisionKind
import com.baraa.masroof.application.review.auto.AutoUndoResult
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardConfiguration
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardRole
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.TimeZone

/** What one message leaves open and others prove, through the real [AppContainer]. Every value is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProofsFromOtherMessagesTest {
    private val zone = ZoneId.of("Asia/Riyadh")

    @Test
    fun aCardRepaymentNamingTheAccountsLastDigitsPostsAndTheTransferThatFedItDoesNotHideIt() = fixture { c ->
        setUp(c, SAB, "4321", "6543")
        // The reference scan reads the last months only, so the messages are recent.
        val start = Instant.now().minus(Duration.ofDays(5))
        fun stamp(at: Instant) = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(at)
        val paidAt = start.plus(Duration.ofMinutes(4))
        c.send("in", "SAB", "إيداع حوالة واردة (سريع)\nمن: فلان بن فلان الاختبار\nالبنك الأهلي السعودي\nإلى: 4321\nآيبان: 7777\nمبلغ: SAR 300.00\nفي: ${stamp(start)}", start)
        val paid = c.send("paid", "SAB", "بطاقة إئتمانية: تسديد\nبطاقة: ***6543;VISA\nمبلغ: 300.00 SAR\nمن: ***321\nفي: ${stamp(paidAt)}", paidAt)
        settle(c)
        val payment = c.financialTransactionRepository.findByRawSmsId(paid)
        assertNotNull("standing=${c.autoReviewWorkflow.standing()}", payment)
        assertEquals(FinancialTransactionType.CREDIT_CARD_PAYMENT, payment!!.type)
        assertEquals("account:$SAB:4321", payment.sourceContainerId)
        assertEquals("card:$SAB:6543", payment.destinationContainerId)
        assertTrue(c.autoReviewWorkflow.standing().isEmpty())
        // The link is in the log and can be taken back; it is not made again.
        val link = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.PATTERN_APPROVED && it.patternLabel == "CARD_PAYMENT" }
        assertEquals("4321", link.accountLast4)
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(link.id))
        assertEquals(0, c.autoReviewWorkflow.runPass().approvedPatterns)
    }

    @Test
    fun aDoubtfulPaymentStillCountsBesideTheSameAmountThatCameInMinutesBefore() = fixture { c ->
        // No account ends with the digits the message names, so nothing is linked and the payment stays doubtful.
        setUp(c, SAB, "4999", "6543")
        c.send("in", "SAB", "إيداع حوالة واردة (سريع)\nمن: فلان بن فلان الاختبار\nالبنك الأهلي السعودي\nإلى: 4999\nآيبان: 7777\nمبلغ: SAR 300.00\nفي: 2026-10-05 12:00:00", at("2026-10-05T09:00:00Z"))
        c.send("paid", "SAB", "بطاقة إئتمانية: تسديد\nبطاقة: ***6543;VISA\nمبلغ: 300.00 SAR\nمن: ***321\nفي: 2026-10-05 12:04:00", at("2026-10-05T09:04:00Z"))
        settle(c)
        assertEquals(listOf(false), c.autoReviewWorkflow.standing().map { it.incoming })
    }

    @Test
    fun cashBackIntoAShopsWalletIsNotAMovement() = fixture { c ->
        c.send("cashback", "SAB", "عزيزنا العميل،\nلقد حصلت على استرداد نقدي بقيمة SAR 41.20 في محفظة متجر الاختبار الخاصة بك في شهر October.", at("2026-10-02T07:47:00Z"))
        settle(c)
        assertTrue(c.autoReviewWorkflow.standing().isEmpty())
    }

    @Test
    fun aYearlyCardFeeStaysOnItsCard() = fixture { c ->
        setUp(c, SAB, "4321", "6543")
        val fee = c.send("fee", "SAB", "عزيزي العميل,\nتم خصم مبلغ Annual Fee + VAT من بطاقة الأول Visa Test الائتمانية (6543).\nالمبلغ: 57.50 ريال سعودي\nالتاريخ: 30/09/2026", at("2026-09-30T14:38:00Z"))
        settle(c)
        val row = c.financialTransactionRepository.findByRawSmsId(fee)
        assertEquals(FinancialTransactionType.FEE, row?.type)
        assertEquals("card:$SAB:6543", row?.sourceContainerId)
    }

    @Test
    fun aRepaymentWithOnlyItsCodePostsWhenTheCardsLimitProvesItAndACancelledOneDoesNot() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), at("2026-05-09T09:00:00Z"))
        val code = c.send("code", SNB_SENDER, code("300"), at("2026-05-10T09:00:00Z"))
        c.send("p2", SNB_SENDER, purchase("30", "10/05/26 15:00", "310.00"), at("2026-05-10T12:00:00Z"))
        val cancelled = c.send("cancelled", SNB_SENDER, code("500"), at("2026-05-11T09:00:00Z"))
        c.send("p3", SNB_SENDER, purchase("10", "11/05/26 15:00", "300.00"), at("2026-05-11T12:00:00Z"))
        settle(c)
        val payment = c.financialTransactionRepository.findByRawSmsId(code)
        assertNotNull(payment)
        assertEquals(FinancialTransactionType.CREDIT_CARD_PAYMENT, payment!!.type)
        assertEquals("300.00", payment.amount.amount.setScale(2).toPlainString())
        assertEquals("account:$SNB:2345", payment.sourceContainerId)
        assertEquals("card:$SNB:8765", payment.destinationContainerId)
        assertNull(c.financialTransactionRepository.findByRawSmsId(cancelled))
        // A whole refresh keeps it although its message is a code, and another pass adds nothing.
        c.refreshReviewQueue()
        assertEquals(payment.id, c.financialTransactionRepository.findByRawSmsId(code)?.id)
        assertEquals(0, c.autoReviewWorkflow.runPass().proven)
        val decision = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.CARD_PAYMENT_PROVEN }
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(decision.id))
        assertNull(c.financialTransactionRepository.findByRawSmsId(code))
        assertEquals(0, c.autoReviewWorkflow.runPass().proven)
    }

    @Test
    fun cardBillsThatFeedAFinancingInAnotherBankCountOnce() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        setUp(c, FIN, "1234", null, personalLoan = true)
        val first = c.send("b1", SNB_SENDER, bill("700.00", "905", "27/03/26 10:00"), at("2026-03-27T07:00:00Z"))
        val firstDebit = c.send("d1", FIN_SENDER, installment("700.00", "2026-04-01", "00:10"), at("2026-03-31T21:12:00Z"))
        settle(c)
        // One match may be chance: it is still a bill.
        assertEquals(FinancialTransactionType.BILL_PAYMENT, c.posted(first).type)
        val second = c.send("b2", SNB_SENDER, bill("760.00", "905", "26/04/26 10:00"), at("2026-04-26T07:00:00Z"))
        val other = c.send("b3", SNB_SENDER, bill("61.00", "911", "26/04/26 10:01"), at("2026-04-26T07:01:00Z"))
        val fee = c.send("d2", FIN_SENDER, lateFee("60.00", "2026-04-28", "20:00"), at("2026-04-28T17:02:00Z"))
        val secondDebit = c.send("d3", FIN_SENDER, installment("700.00", "2026-05-01", "00:10"), at("2026-04-30T21:12:00Z"))
        settle(c)
        for (id in listOf(first, second)) {
            assertEquals(FinancialTransactionType.LOAN_REPAYMENT, c.posted(id).type)
            assertEquals("card:$SNB:8765", c.posted(id).sourceContainerId)
            assertEquals("loan:$FIN:PERSONAL", c.posted(id).destinationContainerId)
        }
        assertEquals(FinancialTransactionType.BILL_PAYMENT, c.posted(other).type)
        for (id in listOf(firstDebit, fee, secondDebit)) assertNotNull(id, FinanceCompanyPolicy.insideOriginalType(c.posted(id)))
        // Taking it back returns everything to how it was, and it is not learned again.
        val learned = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.LOAN_BILLER_LEARNED }
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(learned.id))
        settle(c)
        assertEquals(FinancialTransactionType.BILL_PAYMENT, c.posted(first).type)
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, c.posted(firstDebit).type)
    }

    @Test
    fun stcFormatsPostByThemselvesAndFillingTheWalletIsNotIncome() = fixture { c ->
        val wallet = c.messagePatternsWorkflow.confirmPatternAccount(STC, "7123")
        c.messagePatternsWorkflow.configureBankAccount(c.messagePatternsWorkflow.load().generation, STC, wallet.id, "SAR", personalLoan = false)
        ownCard(c, STC, "4545", CardType.PREPAID)
        val at = at("2026-10-12T15:06:00Z")
        val bought = c.send("buy", STC_SENDER, "شراء mada (Atheer)\nعبر:*4545\nبـ:37 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06", at)
        val from = c.send("in", STC_SENDER, "حوالة داخلية واردة\nبـ:84.25 ر.س\nمن: فلان الاختبار\nحساب:5512*\nفي:12/10/26 18:06", at)
        // The account line may name the owner's own wallet instead of the sender's.
        c.send("in-own", STC_SENDER, "حوالة داخلية واردة\nبـ:15.00 ر.س\nمن: فلان الاختبار\nحساب:7123*\nفي:12/10/26 18:07", at)
        val to = c.send("out", STC_SENDER, "حوالة داخلية صادرة\nبـ: 133.40ر.س\nإلى: فلان الاختبار\nحساب:5514*\nفي:12/10/26 18:06", at)
        val filled = c.send("fill", STC_SENDER, "إضافة أموال لحسابك\nبـ:1,750.00 ر.س\nعبر:*6621\nفي:12/10/26 18:06", at)
        val sarie = c.send("sarie", STC_SENDER, "حوالة واردة (سريع)\n2310.75 رس\nمن TESTBANK\nمن فلان بن فلان الاختبار\nحساب *123\n12-10-2026 18:06\nمرجع *QX12", at)
        val declined = c.send("declined", STC_SENDER, "رصيد غير كافي\nشراء\nعبر:*4545\nبـ:999 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06", at)
        settle(c)
        val asks = c.autoReviewWorkflow.needsYou().patterns.toString()
        assertEquals(FinancialTransactionType.EXPENSE, c.posted(bought).type)
        assertEquals("card:$STC:4545", c.posted(bought).sourceContainerId)
        for (id in listOf(from, sarie)) {
            assertNotNull(asks, c.financialTransactionRepository.findByRawSmsId(id))
            assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, c.posted(id).type)
            assertEquals("account:$STC:7123", c.posted(id).destinationContainerId)
        }
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, c.posted(to).type)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, c.posted(filled).type)
        assertEquals("account:$STC:7123", c.posted(filled).destinationContainerId)
        assertNull(c.financialTransactionRepository.findByRawSmsId(declined))
        assertTrue(c.autoReviewWorkflow.standing().toString(), c.autoReviewWorkflow.standing().isEmpty())
    }

    @Test
    fun aPurchaseThatNamesNoCardNeverAsksWhoseCardItIsAndADeclinedOneCountsNowhere() = fixture { c ->
        val wallet = c.messagePatternsWorkflow.confirmPatternAccount(STC, "7123")
        c.messagePatternsWorkflow.configureBankAccount(c.messagePatternsWorkflow.load().generation, STC, wallet.id, "SAR", personalLoan = false)
        c.send("no-card", STC_SENDER, "شراء\nبـ:92 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06", at("2026-10-12T15:06:00Z"))
        c.send("declined", STC_SENDER, "شراء مرفوض رصيد غير كافي\nبـ:16 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:07", at("2026-10-12T15:07:00Z"))
        settle(c)
        c.refreshReviewQueue()
        settle(c)
        assertEquals(c.reviewRepository.listRequired().map { it.reasons }.toString(), 0, c.autoReviewWorkflow.needsYou().total)
        assertEquals(listOf("92.00"), c.autoReviewWorkflow.standing().map { it.amount.amount.setScale(2).toPlainString() })
    }

    @Test
    fun aWalletFilledFromTheOwnersCardIsOneMoveNotAPurchaseAndAnotherCardsPurchaseStays() = fixture { c ->
        val wallet = c.messagePatternsWorkflow.confirmPatternAccount(STC, "7123")
        c.messagePatternsWorkflow.configureBankAccount(c.messagePatternsWorkflow.load().generation, STC, wallet.id, "SAR", personalLoan = false)
        setUp(c, SNB, "2345", "8765")
        ownCard(c, SNB, "4141", CardType.CREDIT)
        val paid = c.send("card", SNB_SENDER, purchase("250", "12/10/26 18:05", "310.00"), at("2026-10-12T15:05:00Z"))
        val filled = c.send("fill", STC_SENDER, "إضافة أموال لحسابك\nبـ:250.00 ر.س\nعبر:*8765\nفي:12/10/26 18:06", at("2026-10-12T15:06:00Z"))
        // The same amount from another card minutes later, and a filling whose card nobody reported.
        val shop = c.send("shop", SNB_SENDER, purchase("250", "12/10/26 18:10", "90.00").replace("8765", "4141"), at("2026-10-12T15:10:00Z"))
        val alone = c.send("alone", STC_SENDER, "إضافة أموال لحسابك\nبـ:75.00 ر.س\nعبر:*9090\nفي:13/10/26 18:06", at("2026-10-13T15:06:00Z"))
        settle(c)
        c.refreshReviewQueue()
        val move = c.posted(filled)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, move.type)
        assertEquals("card:$SNB:8765", move.sourceContainerId)
        assertEquals("account:$STC:7123", move.destinationContainerId)
        assertEquals(move.id, c.posted(paid).id)
        assertEquals(FinancialTransactionType.EXPENSE, c.posted(shop).type)
        assertNull(c.posted(alone).sourceContainerId)
    }

    private fun at(value: String) = Instant.parse(value)
    private fun code(amount: String) = "لا تشارك رمز التفعيل 0000\nسداد بطاقة إئتمانية\nمبلغ SAR $amount"
    private fun purchase(amount: String, time: String, left: String) =
        "شراء-POS\nبـ$amount SAR\nمن متجر الاختبار\nإئتمانية **8765 (أثير)\nفي $time\nالصرف المتبقي $left SAR"
    private fun bill(amount: String, biller: String, time: String) =
        "سداد فاتورة\nبطاقة ائتمانية **8765\nمبلغ $amount SAR\nمفوتر $biller\nفي $time\nالرصيد المتبقي 900.00 SAR"
    private fun installment(amount: String, day: String, time: String) =
        "خصم قسط تمويل\nPersonal Finance : نوع التمويل\n$amount : القسط المستحق\n1500.00 : اجمالي المبلغ المتبقي\nXX1234 : رقم الحساب\n$day : التاريخ\n$time : الوقت"
    private fun lateFee(amount: String, day: String, time: String) =
        "خصم رسوم\n$amount SAR : المبلغ، العملة\nLATEFEES : السبب\nXX1234 : رقم الحساب\n$day : التاريخ\n$time : الوقت"

    private suspend fun AppContainer.send(id: String, sender: String, body: String, at: Instant): String {
        val sms = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, sender, body, at))
        processRawSmsUseCase.ingest(sms, logOutcome = false)
        checkNotNull(rawSmsRepository.getById(sms.id)) { "not stored: $id" }
        return sms.id
    }

    private suspend fun AppContainer.posted(id: String): FinancialTransaction =
        requireNotNull(financialTransactionRepository.findByRawSmsId(id)) { "not posted: ${rawSmsRepository.getById(id)?.body}" }

    private suspend fun settle(c: AppContainer) {
        c.refreshReviewQueue()
        repeat(5) { if (!c.autoReviewWorkflow.runPass().changed) return }
    }

    private suspend fun setUp(c: AppContainer, bank: String, account: String, card: String?, personalLoan: Boolean = false) {
        val patterns = c.messagePatternsWorkflow
        val owned = patterns.confirmPatternAccount(bank, account)
        patterns.configureBankAccount(patterns.load().generation, bank, owned.id, "SAR", personalLoan = personalLoan)
        if (card != null) ownCard(c, bank, card, CardType.CREDIT)
    }

    private suspend fun ownCard(c: AppContainer, bank: String, last4: String, type: CardType) {
        val card = CardReference(Bank(bank), last4)
        c.onboardingOwnershipWorkflow.confirmCardOwned(card)
        c.settingsRegistryWorkflow.configureCard(card, CardConfiguration(network = null, type = type,
            role = CardRole.STANDALONE.takeIf { type == CardType.CREDIT }))
    }

    private fun fixture(block: suspend (AppContainer) -> Unit) = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val storage = "proofs-${java.util.UUID.randomUUID()}"
        val inbox = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = emptySequence()
        }
        // The phone's zone: a bank with no fixed zone of its own writes local time.
        val zoneBefore = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        val container = AppContainer(TestStorageContext(host, storage), smsDataSourceOverride = inbox)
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
            TimeZone.setDefault(zoneBefore)
        }
    }

    private companion object {
        const val SAB = "BANK_SAB"
        const val SNB = "BANK_SNB"
        const val SNB_SENDER = "SNB-AlAhli"
        const val STC = "BANK_STC"
        const val STC_SENDER = "STC Bank"
        const val FIN = "BANK_EMIRATES_NBD"
        const val FIN_SENDER = "EmiratesNBD"
    }
}
