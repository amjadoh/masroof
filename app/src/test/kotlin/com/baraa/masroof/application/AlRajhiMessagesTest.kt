package com.baraa.masroof.application

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.ingestion.SmsIngestionResult
import com.baraa.masroof.application.review.UnconfirmedOtpFinder
import com.baraa.masroof.bank.contract.FiveBankSmsTest
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.parsing.model.ParseResult
import com.baraa.masroof.parsing.model.SmsParseInput
import com.baraa.masroof.sms.hash.SmsBodyHasher
import com.baraa.masroof.testsupport.TestStorageContext
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Al Rajhi's message layouts from the reading to the ledger. Every name, amount and number is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlRajhiMessagesTest {
    /** One message a minute, in the order given. */
    private var arrived = 0

    private fun body(id: String) = FiveBankSmsTest.rows.single { it.getValue("id").jsonPrimitive.content == "alrajhi-$id" }.getValue("body").jsonPrimitive.content
    private val movements = FiveBankSmsTest.rows.filter { it.getValue("bankId").jsonPrimitive.content == "BANK_ALRAJHI" &&
        it.getValue("amount").jsonPrimitive.content != "null" }.map { it.getValue("id").jsonPrimitive.content.removePrefix("alrajhi-") }

    private fun read(id: String): ParseResult.Success {
        val result = FiveBankSmsTest.adapters.getValue("BANK_ALRAJHI").parse(SmsParseInput(id, "AlRajhiBank", body(id), at))
        assertTrue("$id: $result", result is ParseResult.Success)
        return result as ParseResult.Success
    }

    @Test fun eachSideOfATransferIsReadOnItsOwnSide() {
        for (id in listOf("in-local", "in-local-title-amount", "in-local-one-line", "in-internal-short", "in-internal")) {
            val event = read(id).event
            assertEquals(id, AccountReference(rajhi, "1111"), event.destinationAccountRef)
            assertEquals(id, "2222", event.sourceAccountRef?.maskedNumber)
            assertEquals(id, "اسم مخترع", event.counterparty)
        }
        assertEquals(Bank("BANK_SNB"), read("in-local").event.sourceAccountRef?.bank)
        assertEquals(rajhi, read("in-internal").event.sourceAccountRef?.bank)
        for (id in listOf("in-internal-plain", "in-local-plain")) {
            assertEquals(id, AccountReference(rajhi, "1111"), read(id).event.destinationAccountRef)
            assertFalse(id, read(id).event.counterparty.isNullOrBlank())
        }
        val out = read("out-local")
        assertEquals(AccountReference(rajhi, "1111"), out.event.sourceAccountRef)
        assertEquals(AccountReference(Bank("BANK_SNB"), "2222"), out.event.destinationAccountRef)
        assertEquals("اسم مخترع", out.event.counterparty)
        assertEquals("0.58", out.details.transferFee?.amount?.toPlainString())
        assertNull(read("out-internal").details.transferFee)
        // A mobile number is not an account.
        assertNull(read("out-wallet").event.destinationAccountRef)
        assertEquals("اسم مخترع", read("out-wallet").event.counterparty)
    }

    @Test fun financeInstallmentsSettleACommitmentAndTheRestIsIncomeOrSpending() = runBlocking {
        fixture { c ->
            c.messagePatternsWorkflow.confirmPatternAccount("BANK_ALRAJHI", "1111")
            movements.forEach { ingest(c, it) }
            c.refreshReviewQueue()
            c.autoReviewWorkflow.runPass()
            val byMessage = movements.associateWith { c.financialTransactionRepository.findByRawSmsId(it) }
            fun type(id: String) = byMessage.getValue(id)?.type
            for (id in listOf("installment", "bill-financing")) {
                assertEquals(id, FinancialTransactionType.LOAN_REPAYMENT, type(id))
                assertEquals(id, "account:BANK_ALRAJHI:1111", byMessage.getValue(id)!!.sourceContainerId)
                assertNull(id, byMessage.getValue(id)!!.destinationContainerId)
                assertFalse(id, FinanceCompanyPolicy.isSettlement(byMessage.getValue(id)!!))
            }
            assertEquals(FinancialTransactionType.BILL_PAYMENT, type("bill"))
            assertEquals(FinancialTransactionType.EXPENSE, type("purchase"))
            // Regression: money a store gave back was read as one more purchase.
            for (id in listOf("refund", "refund-reversal", "refund-plain")) assertEquals(id, FinancialTransactionType.REFUND, type(id))
            // Money from any person or company is income (D-010), whatever wording brought it.
            for (id in movements.filter { it.startsWith("in-") } + "deposit") assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_IN, type(id))
            for (id in listOf("out-local", "out-internal", "out-wallet")) assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_OUT, type(id))
            // The company's installment opens no financing and asks for no coming payment.
            assertTrue(c.loanRegistryRepository.listAll().isEmpty())
            val overview = c.dashboardService.loadCurrentOverview()
            assertTrue((overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows).isEmpty())
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            assertTrue(c.autoReviewWorkflow.standing().isEmpty())
        }
    }

    @Test fun aTransferBetweenHisAccountsIsNeitherIncomeNorSpending() = runBlocking {
        fixture { c ->
            c.messagePatternsWorkflow.confirmPatternAccount("BANK_ALRAJHI", "1111")
            c.messagePatternsWorkflow.confirmPatternAccount("BANK_SNB", "2222")
            ingest(c, "out-local")
            ingest(c, "snb-side", "حوالة واردة محلية\nمبلغ 700 SAR\nمن حساب *1111\nلحساب *2222\nبنك RAJHI BANK\nفي 09/10/25 20:11", "SNB-AlAhli")
            c.refreshReviewQueue()
            assertEquals(listOf(FinancialTransactionType.SELF_TRANSFER), moved(c).map { it.type })
        }
    }

    @Test fun theCompanysOwnNoticesCountNothing() = runBlocking {
        fixture { c ->
            c.messagePatternsWorkflow.confirmPatternAccount("BANK_ALRAJHI", "1111")
            ingest(c, "installment")
            val notices = listOf(
                "Your due installment for contract #123 has been paid successfully and will be reflected in the Repayment Schedule within 24 hrs",
                "عزيزي العميل، سوف يتم خصم مبلغ قسط تمويلك غداً 27/2 بمبلغ 500.25 ريال", "رمز المرور 0000")
            notices.forEachIndexed { index, text ->
                assertTrue(text, ingest(c, "notice-$index", text, "EmkanFinCo") is SmsIngestionResult.NotRelevant)
            }
            assertEquals(1, c.financialTransactionRepository.listAll().size)
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
        }
    }

    @Test fun codesLoginsAndAdvertisementsNeitherMoveMoneyNorWait() = runBlocking {
        fixture { c ->
            c.messagePatternsWorkflow.confirmPatternAccount("BANK_ALRAJHI", "1111")
            val quiet = FiveBankSmsTest.rows.filter { it.getValue("bankId").jsonPrimitive.content == "BANK_ALRAJHI" && it.getValue("status").jsonPrimitive.content == "NON_FINANCIAL" }
                .map { it.getValue("id").jsonPrimitive.content.removePrefix("alrajhi-") }
            assertTrue(quiet.size >= 10)
            quiet.forEach { ingest(c, it) }
            c.refreshReviewQueue()
            c.autoReviewWorkflow.runPass()
            assertTrue(c.financialTransactionRepository.listAll().isEmpty())
            assertTrue(c.reviewRepository.listRequired().isEmpty())
            assertTrue(c.autoReviewWorkflow.standing().isEmpty())
            // A code whose transfer never happened is not asked about either.
            assertNull(UnconfirmedOtpFinder.operation(body("code-transfer")))
        }
    }

    private suspend fun moved(c: AppContainer): List<FinancialTransaction> =
        c.financialTransactionRepository.listAll().filter { it.type != FinancialTransactionType.FEE }

    private suspend fun ingest(c: AppContainer, id: String, text: String = body(id), sender: String = "AlRajhiBank"): SmsIngestionResult =
        c.processRawSmsUseCase.ingest(RawSms(id, sender, text, at.plusSeconds(60L * arrived++), id, SmsBodyHasher.sha256Hex(text)))

    private suspend fun fixture(block: suspend (AppContainer) -> Unit) {
        val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "rajhi-${java.util.UUID.randomUUID()}")
        val container = AppContainer(context)
        container.autoReviewEnabled = false
        try { withTimeout(60_000) { block(container) } } finally { container.close(); context.getDatabasePath("masroof.db").parentFile?.deleteRecursively() }
    }

    private companion object {
        val rajhi = Bank("BANK_ALRAJHI")
        val at: Instant = Instant.now().minusSeconds(86_400)
    }
}
