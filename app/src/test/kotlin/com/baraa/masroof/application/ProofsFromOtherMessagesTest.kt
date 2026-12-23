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
import com.baraa.masroof.domain.model.OwnershipStatus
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

    /** An update brought a format: messages waiting since before it are read once, and what the user decided stays. */
    @Test
    fun waitingMessagesAreReadAgainOnceAfterAnUpdateAndTheUsersDecisionsStay() = fixture { c ->
        c.onboardingPreferencesRepository.setOnboardingCompleted(true)
        ownCard(c, STC, "4545", CardType.PREPAID)
        fun body(amount: String) = "شراء mada (Atheer)\nعبر:*4545\nبـ:$amount SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06"
        suspend fun asBeforeTheUpdate(id: String, text: String): String {
            val sms = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, STC_SENDER, text, at("2026-10-12T15:06:00Z")))
            c.processRawSmsUseCase.ingest(sms, logOutcome = false)
            c.financialTransactionRepository.deleteIfExclusiveRawSmsLink(sms.id)
            val read = requireNotNull(c.parsedEventRepository.findByRawSmsId(sms.id)) { id }
            c.parsedEventRepository.save(read.event.copy(messageFamily = com.baraa.masroof.domain.model.MessageFamily.UNKNOWN, amount = null, cardRef = null,
                purchaseChannel = null, merchant = null, parseStatus = com.baraa.masroof.domain.model.ParseStatus.REVIEW_REQUIRED))
            c.reviewRepository.upsertRequired(sms.id, com.baraa.masroof.domain.model.ReviewKind.NEEDS_REVIEW, listOf("unknown_message_family"), at("2026-10-12T15:06:00Z"))
            return sms.id
        }
        val waiting = asBeforeTheUpdate("waiting", body("37"))
        val ignored = asBeforeTheUpdate("ignored", body("38"))
        c.reviewWorkflowService.resolveAsNonFinancial(c.reviewRepository.findByRawSmsId(ignored)!!.id)
        c.rereadWaitingAfterUpdateBestEffort()
        assertEquals("37.00", c.posted(waiting).amount.amount.setScale(2).toPlainString())
        assertNull(c.financialTransactionRepository.findByRawSmsId(ignored))
        // Once per update: a later start reads nothing again.
        val second = asBeforeTheUpdate("second", body("39"))
        c.rereadWaitingAfterUpdateBestEffort()
        assertNull(c.financialTransactionRepository.findByRawSmsId(second))
    }

    @Test
    fun aLearnedBillerIsNeverStampedAsTheUsersOwnDecision() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        setUp(c, FIN, "1234", null, personalLoan = true)
        val ids = listOf("2026-03-27T07:00:00Z" to "2026-03-31T21:12:00Z", "2026-04-26T07:00:00Z" to "2026-04-30T21:12:00Z").mapIndexed { i, (paid, taken) ->
            val id = c.send("b$i", SNB_SENDER, bill("700.00", "905", "27/03/26 10:0$i"), at(paid))
            c.reviewRepository.upsertRequired(id, com.baraa.masroof.domain.model.ReviewKind.NEEDS_REVIEW, listOf("needs_review"), at(paid))
            c.send("d$i", FIN_SENDER, installment("700.00", if (i == 0) "2026-04-01" else "2026-05-01", "00:10"), at(taken))
            id
        }
        settle(c)
        for (id in ids) {
            assertEquals(FinancialTransactionType.LOAN_REPAYMENT, c.posted(id).type)
            assertTrue(c.reviewRepository.findByRawSmsId(id)?.resolutionKind != com.baraa.masroof.domain.model.ReviewResolutionKind.USER_FINANCIAL_TYPE)
        }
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
        // No account is set up for the bank, so nothing says where a purchase without a card was paid from.
        c.send("no-card", STC_SENDER, "شراء\nبـ:92 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:06", at("2026-10-12T15:06:00Z"))
        c.send("declined", STC_SENDER, "شراء مرفوض رصيد غير كافي\nبـ:16 SAR\nمن: متجر الاختبار\nفي: 12/10/26 18:07", at("2026-10-12T15:07:00Z"))
        settle(c)
        c.refreshReviewQueue()
        settle(c)
        assertEquals(c.reviewRepository.listRequired().map { it.reasons }.toString(), 0, c.autoReviewWorkflow.needsYou().total)
        assertEquals(listOf("92.00"), c.autoReviewWorkflow.standing().map { it.amount.amount.setScale(2).toPlainString() })
    }

    @Test
    fun aFinancingInsideTheWalletIsADebtItsPaymentsLowerItAndNothingCountsTwice() = fixture { c ->
        setUp(c, STC, "7123", null, personalLoan = true)
        val granted = c.send("granted", STC_SENDER, "مرحبا فلان\nتم قبول تمويلك بنجاح! راح يتم إيداع مبلغ بقيمة 1200.0 ر.س في حسابك الأساسي", at("2026-10-01T09:00:00Z"))
        // An earlier financing paid off with its profit: what was over never lowers the later one.
        c.send("granted-before", STC_SENDER, "مرحبا فلان\nتم قبول تمويلك بنجاح! راح يتم إيداع مبلغ بقيمة 500.0 ر.س في حسابك الأساسي", at("2026-08-01T09:00:00Z"))
        c.send("paid-before", STC_SENDER, "مرحبا فلان\nتم سداد دفعة التمويل [منتج الاختبار] بمبلغ 540.00 رس بنجاح!", at("2026-09-01T09:00:00Z"))
        val paid = c.send("paid", STC_SENDER, "مرحبا فلان\nتم سداد دفعة التمويل [منتج الاختبار] بمبلغ 310.25 رس بنجاح!", at("2026-10-12T09:00:00Z"))
        settle(c)
        c.refreshReviewQueue()
        assertNull("a notice of money to come is not income", c.financialTransactionRepository.findByRawSmsId(granted))
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, c.posted(paid).type)
        assertEquals("account:$STC:7123", c.posted(paid).sourceContainerId)
        assertEquals("loan:$STC:PERSONAL", c.posted(paid).destinationContainerId)
        assertTrue(c.autoReviewWorkflow.standing().isEmpty())
        val overview = c.dashboardService.loadOverview(com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(java.time.LocalDate.parse("2026-10-15")))
        val loan = overview.loansOverview!!.loans.single { it.bank.id == STC }
        assertEquals("889.75", loan.principalLeft?.amount?.setScale(2)?.toPlainString())
        // The bank never stated a balance, so none is claimed.
        assertNull(loan.remainingBalance)
        assertEquals("310.25", loan.latestInstallmentAmount?.amount?.setScale(2)?.toPlainString())
        assertTrue(overview.commitmentsOverview.rows.any { it.loanKey == "$STC:PERSONAL" })
    }

    @Test
    fun anAtmFeeIsItsOwnRowAndACashAdvanceFromTheOwnersCardIsOneMove() = fixture { c ->
        setUp(c, STC, "7123", null)
        ownCard(c, STC, "4545", CardType.PREPAID)
        setUp(c, SNB, "2345", "8765")
        val cash = c.send("cash", STC_SENDER, "سحب صراف آلي\nالبطاقة: ***4545؛ VISA\nالمبلغ: 300 SAR\nالرسوم: 7 SAR\nفي: TEST\nبتاريخ: 12/10/26 18:06", at("2026-10-12T15:06:00Z"))
        c.send("card-side", SNB_SENDER, "سحب من بطاقة ائتمانية\nمن بطاقة **8765\nالى حساب *2345\nرسوم 0 SAR\nمبلغ 640.00 SAR\nفي 12/10/26 18:10\nالصرف المتبقي 90.00 SAR", at("2026-10-12T15:10:00Z"))
        val deposit = c.send("account-side", SNB_SENDER, "ايداع من بطاقة ائتمان\nمبلغ 640SAR\nحساب2345*\nفي12/10/26 18:10", at("2026-10-12T15:10:02Z"))
        settle(c)
        c.refreshReviewQueue()
        settle(c)
        assertEquals("300.00", c.posted(cash).amount.amount.setScale(2).toPlainString())
        val fee = requireNotNull(c.financialTransactionRepository.getById(c.posted(cash).id + ":fee"))
        assertEquals("7.00", fee.amount.amount.setScale(2).toPlainString())
        assertEquals("account:$STC:7123", fee.sourceContainerId)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, c.posted(deposit).type)
        assertEquals("account:$SNB:2345", c.posted(deposit).destinationContainerId)
        assertTrue(c.autoReviewWorkflow.standing().toString(), c.autoReviewWorkflow.standing().isEmpty())
    }

    @Test
    fun noticesThatNameMoneyWithoutMovingItCountNowhere() = fixture { c ->
        c.send("wallet", "SAB", "عزيزي العميل،\nمبروك! تم إيداع 25.50 ر.س في محفظة متجر الاختبار الخاصة بك!", at("2026-10-02T07:47:00Z"))
        c.send("bill", "SAB", "القيمة المستحقة على بطاقتك VISA في تاريخ 21/10/2026 بحد ادنى 55.00 ريال والاعلى 1,100.00 ورقم سداد 5550001112 الرجاء تجاهل هذه الرسالة في حال تم الدفع", at("2026-10-03T07:47:00Z"))
        c.send("warning", "alinma", "شراء عبر نقاط بيع: 4,321 SAR\n\nلا تخاف .. هذا تذكير\nلا تشارك بياناتك المالية مع أحد عشان ما تكون عرضة للاحتيال", at("2026-10-04T07:47:00Z"))
        c.send("offer", STC_SENDER, "شراء أكثر وتوفير أكثر\nاحصل على خصم لما تشتري بـ500 ر.س", at("2026-10-05T07:47:00Z"))
        settle(c)
        assertTrue(c.autoReviewWorkflow.standing().toString(), c.autoReviewWorkflow.standing().isEmpty())
        assertEquals(0, c.autoReviewWorkflow.needsYou().total)
    }

    /** The account the bank was set up with stands in for one no message named: an awareness notice still moved nothing. */
    @Test
    fun anAwarenessNoticeCountsNowhereWhenTheBankHasItsAccountSetUp() = fixture { c ->
        setUp(c, ALINMA, "5432", null)
        c.send("warning", "alinma", "شراء عبر نقاط بيع: 4,321 SAR\n\nلا تخاف .. هذا تذكير\nلا تشارك بياناتك المالية مع أحد عشان ما تكون عرضة للاحتيال", at("2026-10-04T07:47:00Z"))
        settle(c)
        assertTrue(c.autoReviewWorkflow.standing().toString(), c.autoReviewWorkflow.standing().isEmpty())
        assertTrue(com.baraa.masroof.application.review.auto.AutoReviewPolicy.namesAccount("من: ***432\nمبلغ 5,432 SAR", "5432"))
        assertTrue(!com.baraa.masroof.application.review.auto.AutoReviewPolicy.namesAccount("مبلغ 5,432.00 SAR", "5432"))
    }

    @Test
    fun alinmaAmountsInTheTitleRead() = fixture { c ->
        setUp(c, ALINMA, "5432", null)
        ownCard(c, ALINMA, "9191", CardType.DEBIT)
        val bought = c.send("pos", "alinma", "شراء عبر نقاط البيع 73 SAR\nبطاقة مدى 9191*\nمن TEST SHOP\nفي 18:06 26-10-12", at("2026-10-12T15:06:00Z"))
        val received = c.send("in", "alinma", "\nحوالة واردة محلية 210 SAR\nمن فلان الاختب*\nلـ*5432\n26-10-12 18:07", at("2026-10-12T15:07:00Z"))
        settle(c)
        assertEquals(FinancialTransactionType.EXPENSE, c.posted(bought).type)
        assertEquals("73.00", c.posted(bought).amount.amount.setScale(2).toPlainString())
        assertEquals("account:$ALINMA:5432", c.posted(received).destinationContainerId)
    }

    @Test
    fun aRefundFromACreditCardStaysOnTheCardAndAStatedTransferFeeIsItsOwnRow() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        setUp(c, ALINMA, "5432", null)
        val back = c.send("back", SNB_SENDER, "إسترداد مبلغ\nمبلغ SAR 21.50\nمن بطاقة إئتمانية **8765\nتاريخ 10/05/26 12:04\nحد الصرف المتبقي SAR 300.00", at("2026-05-10T09:04:00Z"))
        val alone = c.send("alone", "alinma", "حوالة صادرة محلية\nمبلغ 70 SAR\nرسوم: 0.58 SAR\nلـ فلان الاختبار\nلحساب *7777\nفي 26-05-10 12:10", at("2026-05-10T09:10:00Z"))
        val sent = c.send("sent", "alinma", "حوالة صادرة محلية\nمبلغ 900 SAR\nرسوم: 0.58 SAR\nلـ فلان الاختبار\nلحساب *2345\nفي 26-05-10 12:30", at("2026-05-10T09:30:00Z"))
        settle(c)
        assertEquals("card:$SNB:8765", c.posted(back).destinationContainerId)
        assertEquals("70.00", c.posted(alone).amount.amount.setScale(2).toPlainString())
        for (id in listOf(alone, sent)) {
            val fee = c.financialTransactionRepository.getById(com.baraa.masroof.domain.assembly.TransactionAssembler.feeCompanionId(c.posted(id).id))
            assertEquals("0.58", fee?.amount?.amount?.toPlainString())
            assertEquals("account:$ALINMA:5432", fee?.sourceContainerId)
        }
    }

    @Test
    fun spendingWithoutAMessageShowsFromTheCardsBalanceAndGoesWhenItsMessageComes() = fixture { c ->
        setUp(c, SAB, "4321", "6543")
        fun buy(amount: String, at: Instant, left: String) = "شراء عبر نقاط البيع\nباستخدام بطاقة الأول Visa Noon الائتمانية (6543) لدى TEST SHOP بمبلغ SAR $amount\nتاريخ: " +
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(at) + "\nالرصيد: SAR $left"
        val start = at("2026-03-01T09:00:00Z")
        var left = java.math.BigDecimal("5000")
        for (step in 0..48) {
            left -= java.math.BigDecimal.TEN
            if (step == 18) left -= java.math.BigDecimal("130")
            val on = start.plus(Duration.ofHours(10L * step))
            // The message before the gap is a repayment's confirmation, which reads as a notice; the last one with a card is days older.
            if (step in 9..17) {
                left += java.math.BigDecimal.TEN
                if (step == 17) c.send("s$step", "SAB", "بطاقة ائتمانية: تأكيد السداد\nعزيزي العميل،\nتم سداد بطاقتك Visa Noon الائتمانية (***6543) بمبلغ SAR 0.00\nالرصيد: SAR ${left.toPlainString()}", on)
                continue
            }
            c.send("s$step", "SAB", buy("10.00", on, left.toPlainString()), on)
        }
        settle(c)
        suspend fun unseen() = c.financialTransactionRepository.listAll().filter { it.categoryId == com.baraa.masroof.domain.rules.CardBalanceGaps.CATEGORY }
        val row = unseen().single()
        assertEquals("130.00", row.amount.amount.setScale(2).toPlainString())
        assertEquals(FinancialTransactionType.EXPENSE, row.type)
        assertEquals("card:$SAB:6543", row.sourceContainerId)
        assertEquals(1, c.autoReviewWorkflow.decisions().count { it.kind == AutoDecisionKind.UNSEEN_MOVEMENT })
        assertEquals(0, java.math.BigDecimal("1234.56").compareTo(com.baraa.masroof.application.transaction.UnseenCardMovements.balanceLine(
            "بطاقة ائتمانية: تأكيد السداد\nتم سداد بطاقتك\nالرصيد: SAR 1,234.56")!!))
        assertNull(com.baraa.masroof.application.transaction.UnseenCardMovements.balanceLine("كشف الحساب\nالرصيد المستحق: SAR 12.00"))
        // Its own message arrives after all: one movement, not two.
        val real = start.plus(Duration.ofHours(10L * 17 + 4))
        c.send("real", "SAB", "شراء عبر نقاط البيع\nباستخدام بطاقة الأول Visa Noon الائتمانية (6543) لدى LATE SHOP بمبلغ SAR 130.00\nتاريخ: " +
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(real), real)
        settle(c)
        assertTrue(unseen().isEmpty())
    }

    private val chainStart = at("2026-03-01T09:00:00Z")
    private fun onStep(step: Int): Instant = chainStart.plus(Duration.ofHours(10L * step))
    private fun sabBuy(amount: String, at: Instant, left: String, card: String = "6543") =
        "شراء عبر نقاط البيع\nباستخدام بطاقة الأول Visa Noon الائتمانية ($card) لدى TEST SHOP بمبلغ SAR $amount\nتاريخ: " +
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(at) + "\nالرصيد: SAR $left"

    /** Purchases of 10; before the one of step 18 another 130 left the card, and its message is not among these. */
    private suspend fun aCardWithOneMissing(c: AppContainer, last: Int = 48) {
        setUp(c, SAB, "4321", "6543")
        for (step in 0..last) c.send("s$step", "SAB", sabBuy("10.00", onStep(step), leftAfter(step)), onStep(step))
    }
    private fun leftAfter(step: Int) = (4990 - step * 10 - (if (step >= 18) 130 else 0)).toString()
    private suspend fun unseen(c: AppContainer) =
        c.financialTransactionRepository.listAll().filter { it.categoryId == com.baraa.masroof.domain.rules.CardBalanceGaps.CATEGORY }

    @Test
    fun aPurchaseWhoseMessageCameAfterLaterOnesCountsOnce() = fixture { c ->
        // Long enough that the late message itself does not make the card look unreliable.
        aCardWithOneMissing(c, last = 90)
        settle(c)
        assertEquals(1, unseen(c).size)
        // Its message arrives after three later ones, with the balance of its own time.
        val real = c.send("late", "SAB", sabBuy("130.00", onStep(17).plus(Duration.ofHours(4)), "4690"), onStep(21).plus(Duration.ofHours(2)))
        settle(c)
        assertTrue(unseen(c).toString(), unseen(c).isEmpty())
        assertEquals("130.00", c.posted(real).amount.amount.setScale(2).toPlainString())
    }

    @Test
    fun aPurchaseTheOwnerIgnoredNeverComesBackAsAnUnseenOne() = fixture { c ->
        aCardWithOneMissing(c)
        val said = c.send("said", "SAB", sabBuy("130.00", onStep(17).plus(Duration.ofHours(4)), "4690"), onStep(17).plus(Duration.ofHours(4)))
        settle(c)
        assertTrue(unseen(c).isEmpty())
        c.transactionIgnoreService.ignore(c.posted(said).id)
        settle(c)
        assertNull(c.financialTransactionRepository.findByRawSmsId(said))
        assertTrue(unseen(c).toString(), unseen(c).isEmpty())
    }

    @Test
    fun aMessageThatNamesMoneyAndWasNotReadLeavesTheGapUnproven() = fixture { c ->
        aCardWithOneMissing(c)
        c.send("unread", "SAB", "عملية جديدة على حسابك\nمبلغ: SAR 130.00\nالتفاصيل في التطبيق", onStep(17).plus(Duration.ofHours(4)))
        settle(c)
        assertTrue(unseen(c).toString(), unseen(c).isEmpty())
    }

    @Test
    fun aMovementOnAnotherCardOfTheBankLeavesTheGapUnproven() = fixture { c ->
        aCardWithOneMissing(c)
        ownCard(c, SAB, "7171", CardType.CREDIT)
        // The second card shares the first one's limit.
        val other = c.send("other", "SAB", sabBuy("130.00", onStep(17).plus(Duration.ofHours(4)), "4690", card = "7171"), onStep(17).plus(Duration.ofHours(4)))
        settle(c)
        assertEquals("card:$SAB:7171", c.posted(other).sourceContainerId)
        assertTrue(unseen(c).toString(), unseen(c).isEmpty())
    }

    @Test
    fun aChangedLimitIsNamedByItsMessage() {
        fun says(body: String) = com.baraa.masroof.application.transaction.UnseenCardMovements.speaksOfLimit(body)
        assertTrue(says("عزيزي العميل\nتم تخفيض الحد الائتماني لبطاقتك"))
        assertTrue(says("Your credit limit has been reduced"))
        assertTrue(!says("كشف الحساب\nالمبلغ المستحق: SAR 12.00"))
    }

    /** The bank's own message is there but could not be read completely, before or after its code: the code posts nothing. */
    @Test
    fun aConfirmationThatIsOnlyDoubtfulStopsTheCodeInBothOrders() {
        for (minutes in listOf(-1L, 1L)) fixture { c ->
            setUp(c, SNB, "2345", "8765")
            val codeAt = at("2026-05-10T09:00:00Z")
            c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), at("2026-05-09T09:00:00Z"))
            val code = c.send("code", SNB_SENDER, code("300"), codeAt)
            // It names an account that is not the owner's, so it cannot post.
            c.send("said", SNB_SENDER, repayment("300", "340.00", "*9999"), codeAt.plusSeconds(minutes * 60))
            c.send("p2", SNB_SENDER, purchase("30", "10/05/26 15:00", "310.00"), at("2026-05-10T12:00:00Z"))
            settle(c)
            assertNull("order $minutes", c.financialTransactionRepository.findByRawSmsId(code))
        }
    }

    /** The code failed and the owner paid the card from another bank: that movement already counts. */
    @Test
    fun theSameSumPaidFromAnotherAccountStopsTheCode() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        setUp(c, STC, "7123", null)
        c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), at("2026-05-09T09:00:00Z"))
        val code = c.send("code", SNB_SENDER, code("300"), at("2026-05-10T09:00:00Z"))
        c.send("other", STC_SENDER, "حوالة داخلية صادرة\nبـ: 300.00ر.س\nإلى: فلان الاختبار\nحساب:5514*\nفي:10/05/26 13:00", at("2026-05-10T10:00:00Z"))
        c.send("p2", SNB_SENDER, purchase("30", "10/05/26 15:00", "310.00"), at("2026-05-10T12:00:00Z"))
        settle(c)
        assertNull(c.financialTransactionRepository.findByRawSmsId(code))
    }

    /** The code failed and the owner sent the same sum from the same account another way: that movement already counts. */
    @Test
    fun theSameSumSentFromTheSameAccountStopsTheCode() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), at("2026-05-09T09:00:00Z"))
        val code = c.send("code", SNB_SENDER, code("300"), at("2026-05-10T09:00:00Z"))
        c.send("p2", SNB_SENDER, purchase("30", "10/05/26 15:00", "310.00"), at("2026-05-10T12:00:00Z"))
        c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id = "statement:line", type = FinancialTransactionType.BILL_PAYMENT,
            amount = com.baraa.masroof.core.money.Money.of("300.00", com.baraa.masroof.core.money.Currency.SAR), occurredAt = at("2026-05-10T10:00:00Z"),
            sourceContainerId = "account:$SNB:2345", destinationContainerId = null, merchant = null, counterparty = null, categoryId = null, linkedParsedEventIds = emptyList()))
        settle(c)
        assertNull(c.financialTransactionRepository.findByRawSmsId(code))
    }

    /** After the first pass only recent messages are read: a code at the edge of them is not judged from half its evidence. */
    @Test
    fun aCodeAtTheEdgeOfWhatIsReadIsNotJudged() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        c.send("other", SNB_SENDER, code("1"), Instant.now().minus(Duration.ofDays(1)))
        settle(c)
        val edge = Instant.now().minus(Duration.ofDays(14))
        // The bank's own word of it lies just before what is read now.
        c.send("said", SNB_SENDER, repayment("300", "340.00", "*9999"), edge.minus(Duration.ofMinutes(3)))
        c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), edge.plus(Duration.ofMinutes(3)))
        val code = c.send("code", SNB_SENDER, code("300"), edge.plus(Duration.ofMinutes(5)))
        c.send("p2", SNB_SENDER, purchase("30", "10/05/26 15:00", "310.00"), edge.plus(Duration.ofHours(3)))
        settle(c)
        assertNull(c.financialTransactionRepository.findByRawSmsId(code))
    }

    /** The bank's message comes after the code was already posted: it counts and the code's movement goes, once and for all. */
    @Test
    fun theRealConfirmationTakesTheCodesMovementOffAndALaterEqualRepaymentDoesNot() = fixture { c ->
        setUp(c, SNB, "2345", "8765")
        // After the first pass only recent days are looked at, so these are recent.
        val start = Instant.now().minus(Duration.ofDays(4))
        fun after(hours: Long) = start.plus(Duration.ofHours(hours))
        c.send("p1", SNB_SENDER, purchase("60", "09/05/26 12:00", "40.00"), after(0))
        val code = c.send("code", SNB_SENDER, code("300"), after(24))
        c.send("p2", SNB_SENDER, purchase("290", "10/05/26 15:00", "50.00"), after(27))
        settle(c)
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(code))
        // Next day, another repayment of the same sum: it starts from the later limit, so both count.
        val second = c.send("second", SNB_SENDER, repayment("300", "350.00", "*2345"), after(48))
        settle(c)
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(second))
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(code))
        // Then the late message about the code itself: it starts from the limit before the code.
        val late = c.send("late", SNB_SENDER, repayment("300", "340.00", "*2345"), after(49))
        settle(c)
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(late))
        assertNull(c.financialTransactionRepository.findByRawSmsId(code))
        assertEquals(2, c.financialTransactionRepository.listAll().count { it.type == FinancialTransactionType.CREDIT_CARD_PAYMENT })
        assertEquals(0, c.autoReviewWorkflow.runPass().proven)
    }

    @Test
    fun aTransferToANamedPersonIsNeverHiddenByAFeeOfTheSameSumAndAJoinCanBeUndone() = fixture { c ->
        setUp(c, FIN, "1234", null, personalLoan = true)
        val toPerson = c.send("person", FIN_SENDER, "حوالة صادرة\nمن: XX1234\nإلى: فلان بن فلان الاختبار\nمبلغ: 40.00 SAR", at("2026-09-15T09:50:00Z"))
        val fee = c.send("fee", FIN_SENDER, lateFee("40.00", "2026-09-15", "12:54"), at("2026-09-15T09:54:00Z"))
        val plain = c.send("plain", FIN_SENDER, "حوالة صادرة\nمن: XX1234\nمبلغ: 90.00 SAR", at("2026-09-20T09:30:00Z"))
        val installment = c.send("installment", FIN_SENDER, installment("90.00", "2026-09-20", "12:39"), at("2026-09-20T09:39:00Z"))
        settle(c)
        c.refreshReviewQueue()
        c.financialTransactionRepository.findByRawSmsId(toPerson)?.let { assertTrue(it.id != c.posted(fee).id) }
        assertEquals(c.posted(installment).id, c.posted(plain).id)
        val join = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.MESSAGES_JOINED }
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(join.id))
        c.refreshReviewQueue()
        assertTrue(c.posted(plain).id != c.posted(installment).id)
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

    private fun mada(amount: String, card: String = "4545", day: String = "12") = "شراء mada (Atheer)\nعبر:*$card\nبـ:$amount SAR\nمن: متجر الاختبار\nفي: $day/10/26 18:06"
    private suspend fun card(c: AppContainer, bank: String, last4: String) = c.cardRegistryRepository.get(CardReference(Bank(bank), last4))

    @Test
    fun aDebitCardOfABankWhereTheOwnerHasTheOnlyAccountIsHisWithoutAQuestion() = fixture { c ->
        // The card spends before the owner said anything about the bank: nothing is known, so nothing is taken.
        val first = c.send("first", STC_SENDER, mada("37", day = "11"), at("2026-10-11T15:06:00Z"))
        assertEquals(OwnershipStatus.UNKNOWN, card(c, STC, "4545")?.ownership)
        setUp(c, STC, "7123", null)
        // The next message settles it, and the ones that waited for the same answer.
        val second = c.send("second", STC_SENDER, mada("12"), at("2026-10-12T15:06:00Z"))
        c.processLive(second)
        for (id in listOf(first, second)) {
            assertEquals(FinancialTransactionType.EXPENSE, c.posted(id).type)
            assertEquals("card:$STC:4545", c.posted(id).sourceContainerId)
        }
        settle(c)
        val card = card(c, STC, "4545")!!
        assertEquals(OwnershipStatus.OWNED, card.ownership)
        assertEquals(CardType.DEBIT, card.cardType)
        assertEquals("7123", card.linkedAccountMaskedNumber)
        assertEquals(0, c.autoReviewWorkflow.needsYou().total)
        assertEquals(0, c.notificationCenterMetricsWorkflow.unregisteredCardCount())
        assertEquals(2, c.financialTransactionRepository.listAll().size)
        // It is in the log. Taken back, the card is someone else's: what it spent leaves, and it is not taken again.
        val added = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.CARD_ADDED }
        assertEquals("4545", added.accountLast4)
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(added.id))
        settle(c)
        assertEquals(OwnershipStatus.EXTERNAL, card(c, STC, "4545")?.ownership)
        assertTrue(c.financialTransactionRepository.listAll().isEmpty())
        assertEquals(0, c.autoReviewWorkflow.needsYou().total)
    }

    @Test
    fun aCardTheOwnerSaidIsNotHisStaysSoAndItsBankProvesNothingAboutTheNextOne() = fixture { c ->
        setUp(c, STC, "7123", null)
        c.onboardingOwnershipWorkflow.markCardExternal(CardReference(Bank(STC), "4646"))
        val relative = c.send("relative", STC_SENDER, mada("37", "4646"), at("2026-10-11T15:06:00Z"))
        val next = c.send("next", STC_SENDER, mada("12", "4747"), at("2026-10-12T15:06:00Z"))
        settle(c)
        assertEquals(OwnershipStatus.EXTERNAL, card(c, STC, "4646")?.ownership)
        assertEquals(OwnershipStatus.UNKNOWN, card(c, STC, "4747")?.ownership)
        for (id in listOf(relative, next)) assertNull(c.financialTransactionRepository.findByRawSmsId(id))
    }

    @Test
    fun aCreditCardWithItsOwnLimitIsNeverTakenAsTheAccountsCard() = fixture { c ->
        setUp(c, SNB, "2345", null)
        val bought = c.send("credit", SNB_SENDER, purchase("60", "09/05/26 12:00", "240.00"), at("2026-05-09T09:00:00Z"))
        settle(c)
        assertEquals(OwnershipStatus.UNKNOWN, card(c, SNB, "8765")?.ownership)
        assertNull(c.financialTransactionRepository.findByRawSmsId(bought))
    }

    @Test
    fun aFormatNoMessageUsesIsNotSomethingThatWaitsForTheOwner() = fixture { c ->
        setUp(c, STC, "7123", null)
        settle(c)
        val catalog = c.messagePatternsWorkflow.catalog()
        val asking = c.autoReviewWorkflow.needsYou().askingFormats
        assertTrue(catalog.banks.flatMap { it.currentPatterns }.any { it.status == com.baraa.masroof.application.patterns.PatternApprovalStatus.PREVIEW_ONLY })
        assertEquals(0, com.baraa.masroof.presentation.patterns.PendingApprovals.count(catalog, asking))
        // One a message waits for still shows.
        assertEquals(1, com.baraa.masroof.presentation.patterns.PendingApprovals.count(catalog, setOf("$STC|stc-qattah")))
    }

    private suspend fun line(c: AppContainer, id: String, amount: String, at: String): String {
        c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id = "statement:$id", type = FinancialTransactionType.EXPENSE,
            amount = com.baraa.masroof.core.money.Money.of(amount, com.baraa.masroof.core.money.Currency.SAR), occurredAt = at(at), sourceContainerId = "account:$STC:7123",
            destinationContainerId = null, merchant = "Line $id", counterparty = null, categoryId = null, linkedParsedEventIds = emptyList(), occurredAtZone = zone.id))
        return "statement:$id"
    }

    @Test
    fun aStatementLineGivesWayOnlyToTheOneMovementThatCameAfterIt() = fixture { c ->
        setUp(c, STC, "7123", null)
        // An equal purchase he already saw beside the line: two purchases, both count.
        val seen = c.send("seen", STC_SENDER, mada("37", day = "02"), at("2026-10-02T15:06:00Z"))
        val beside = line(c, "beside", "37.00", "2026-10-02T09:00:00Z")
        val waiting = line(c, "waiting", "12.00", "2026-10-13T09:00:00Z")
        // A purchase made the day after a line is another one, whatever its amount.
        val earlier = line(c, "earlier", "12.00", "2026-10-11T09:00:00Z")
        val far = line(c, "far", "12.00", "2026-10-20T09:00:00Z")
        val twin = line(c, "twin", "50.00", "2026-10-16T09:00:00Z")
        settle(c)
        // The statement prints the account; the message names the card that debits it, a day before the bank prints it.
        val late = c.send("late", STC_SENDER, mada("12"), at("2026-10-12T15:06:00Z"))
        // Two movements fit one line: nothing is guessed.
        c.send("twin-1", STC_SENDER, mada("50", day = "15"), at("2026-10-15T15:06:00Z"))
        c.send("twin-2", STC_SENDER, mada("50", day = "16"), at("2026-10-16T15:06:00Z"))
        settle(c)
        suspend fun there(id: String) = c.financialTransactionRepository.getById(id) != null
        assertEquals(listOf(true, false, true, true, true), listOf(beside, waiting, earlier, far, twin).map { there(it) })
        c.posted(seen); c.posted(late)
        val covered = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.STATEMENT_LINE_COVERED }
        assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(covered.id))
        settle(c)
        assertEquals("Line waiting", c.financialTransactionRepository.getById(waiting)?.merchant)
        assertEquals(0, c.autoReviewWorkflow.needsYou().total)
    }

    private fun at(value: String) = Instant.parse(value)
    private fun code(amount: String) = "لا تشارك رمز التفعيل 0000\nسداد بطاقة إئتمانية\nمبلغ SAR $amount"
    private fun purchase(amount: String, time: String, left: String) =
        "شراء-POS\nبـ$amount SAR\nمن متجر الاختبار\nإئتمانية **8765 (أثير)\nفي $time\nالصرف المتبقي $left SAR"
    private fun repayment(amount: String, left: String, account: String) =
        "سداد بطاقة ائتمانية\nمن حساب $account\nالى بطاقة **8765\nمبلغ SAR $amount.00\nفي 10/05/26 12:01\nالصرف المتبقي SAR $left"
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

    private suspend fun AppContainer.processLive(id: String) {
        transactionReconciliationService.reconcileAffectedRawSmsIds(listOf(id))
    }

    private suspend fun AppContainer.posted(id: String): FinancialTransaction =
        requireNotNull(financialTransactionRepository.findByRawSmsId(id)) { "not posted: ${rawSmsRepository.getById(id)?.body} ${parsedEventRepository.findByRawSmsId(id)?.event}" }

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
        const val ALINMA = "BANK_ALINMA"
        const val STC_SENDER = "STC Bank"
        const val FIN = "BANK_EMIRATES_NBD"
        const val FIN_SENDER = "EmiratesNBD"
    }
}
