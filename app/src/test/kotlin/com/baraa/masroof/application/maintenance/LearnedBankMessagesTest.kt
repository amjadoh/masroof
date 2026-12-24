package com.baraa.masroof.application.maintenance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.BANKS_LEARNED_LATER
import com.baraa.masroof.application.statement.PickedStatement
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.sms.datasource.SmsPermissionException
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.RoundingMode
import java.time.Instant

/**
 * A bank this version is the first to read, over a ledger that never stored its messages: the older ones come by themselves,
 * once, and what a statement or his other bank already told is not counted again. Every name, account and amount is invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LearnedBankMessagesTest {
    @Test
    fun itsOlderMessagesComeOnceAndItsStatementLinesGiveWay() {
        val inbox = listOf(
            // Before the ledger starts: it stays out, like everything else of that time.
            rajhi("حوالة داخلية واردة\nمبلغ:SAR 333\nالى:1111\nمن:$SOMEONE\nمن:2222\nفي:26-1-9 12:00", "2026-01-09T09:00:00Z"),
            rajhi("حوالة داخلية واردة\nمبلغ:SAR 300\nالى:1111\nمن:$SOMEONE\nمن:2222\nفي:26-8-9 12:00", "2026-08-09T09:00:00Z"),
            rajhi("رمز مؤقت:0000\nلـ :تحويل محلي - التطبيق\nالمبلغ:SAR 700.00", "2026-08-10T08:59:00Z"),
            rajhi("حوالة محلية صادرة\nمصرف:SNB\nمن:1111\nمبلغ:SAR 700\nالى:$SOMEONE\nالى:2222\nالرسوم:SAR 0.58\nفي:26-8-10 12:00", "2026-08-10T09:00:00Z"),
            rajhi("قسط شركة تمويلية\nمبلغ: SAR 500.25\nمن: 1111\n26/8/20 10:15", "2026-08-20T07:15:00Z"),
            rajhi("قسط شركة تمويلية\nمبلغ: SAR 500.25\nمن: 1111\n26/9/27 10:15", "2026-09-27T07:15:00Z"),
            // The owner closed this order since: its old reminder must not open it again.
            ProviderSmsRecord(null, "Tamara", "دفعة قادمة بقيمة 75.00 SAR لطلبك من متجر تجريبي مستحقة خلال يومين", Instant.parse("2026-09-28T09:00:00Z")),
        )
        var closed = true
        var asked = 0
        UpgradeLedger.open(prepare = UpgradeLedger::stored, inbox = inbox, configure = { it.autoReviewEnabled = false },
            beforeInbox = { asked++; if (closed) throw SmsPermissionException() }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            settle(c)
            // Until now the app knew this account from its statement only.
            upload(c, "2026-08-01", "2026-08-31", "2026-08-09,CREDIT,300.00,SAR,حوالة واردة", "2026-08-10,DEBIT,700.00,SAR,حوالة صادرة",
                "2026-08-10,DEBIT,0.58,SAR,رسوم حوالة", "2026-08-20,DEBIT,500.25,SAR,قسط تمويل")
            assertEquals(4, ofRajhi(c).size)
            val others = all(c) - ofRajhi(c).map(::line).toSet()
            val waiting = c.autoReviewWorkflow.needsYou().total
            val orders = c.paymentScheduleStore.all()

            c.readLearnedBanksBestEffort()
            assertEquals("the inbox was closed", 4, ofRajhi(c).size)
            closed = false
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("EXTERNAL_TRANSFER_IN 300.00", "EXTERNAL_TRANSFER_OUT 700.00", "FEE 0.58", "LOAN_REPAYMENT 500.25", "LOAN_REPAYMENT 500.25"), kinds(c))
            for (tx in ofRajhi(c).filter { it.type != FinancialTransactionType.FEE }) assertEquals("${tx.type} stands on its message", 1, told(c, tx))
            assertEquals(others, all(c) - ofRajhi(c).map(::line).toSet())
            assertEquals("Tamara and Tabby are not read again", orders, c.paymentScheduleStore.all())
            assertEquals("nothing new waits for the owner", waiting, c.autoReviewWorkflow.needsYou().total)
            assertTrue("the way back is the ledger this version found", c.ledgerBeforeCorrection()!!.name.startsWith("u3-"))

            val times = asked
            c.readLearnedBanksBestEffort()
            assertEquals("read once", times, asked)
        }
    }

    /** SNB writes the sum with its fee inside for a small transfer and its clock runs ahead; Al Rajhi names the sender three ways. */
    @Test
    fun moneyHeSentHimselfFromAnotherBankIsNeverIncomeInAnyShape() {
        val inbox = listOf(
            rajhi("حوالة محلية واردة\nعبر:SNB\nمبلغ:SAR 400\nالى:1111\nمن:$OWNER\nمن:2345\n26/6/15 12:00", "2026-06-15T09:00:31Z"),
            rajhi("حوالة محلية واردة بـSR 310.50\nلـ1111 من2345;$OWNER\n26/7/16 12:00", "2026-07-16T09:00:58Z"),
            rajhi("حوالة محلية واردة بـSR 1200\nلـ1111\nمن2345;$OWNER\n26/8/17 12:00", "2026-08-17T09:00:24Z"),
            rajhi("قسط شركة تمويلية\nمبلغ: SAR 500.25\nمن: 1111\n26/8/17 12:10", "2026-08-17T09:10:00Z"),
            // It may name no sender at all, and a statement may print the sum without SNB's fee.
            rajhi("تحويل\nالى:1111\nمبلغ:SAR 250\nفي:26-8-19 12:00", "2026-08-19T09:00:40Z"),
        )
        UpgradeLedger.open(prepare = UpgradeLedger::stored, inbox = inbox, configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            for ((sum, said, at) in listOf(Triple("400.25", "15/06/26 12:02", "2026-06-15T09:02:01Z"), Triple("310.75", "16/07/26 12:00", "2026-07-16T09:00:11Z"),
                Triple("1200", "17/08/26 12:03", "2026-08-17T09:03:16Z"), Triple("250.25", "19/08/26 12:01", "2026-08-19T09:01:05Z"))) {
                c.processRawSmsUseCase.ingest(AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, "SNB-AlAhli",
                    "حوالة صادرة محلية\nمن:2345*\nإلى:$OWNER\nعبر:AL RAJHI BANK\nآيبان:*1111\nمبلغ:$sum SAR\nفي:$said", Instant.parse(at))), logOutcome = false)
            }
            settle(c)
            upload(c, "2026-08-15", "2026-08-31", "2026-08-17,CREDIT,1200.00,SAR,حوالة واردة", "2026-08-17,DEBIT,500.25,SAR,قسط تمويل",
                "2026-08-19,CREDIT,250.00,SAR,تحويل")
            val before = all(c)

            c.readLearnedBanksBestEffort()
            settle(c)
            val told = "before:\n${before.joinToString("\n")}\nafter:\n${all(c).joinToString("\n")}"
            assertEquals(told, emptyList<String>(), ofRajhi(c).filter { it.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN }.map(::line))
            assertEquals(told, listOf("LOAN_REPAYMENT", "SELF_TRANSFER", "SELF_TRANSFER", "SELF_TRANSFER", "SELF_TRANSFER"),
                ofRajhi(c).map { it.type.name }.filter { it != "FEE" }.sorted())
            for (move in ofRajhi(c).filter { it.type == FinancialTransactionType.SELF_TRANSFER }) {
                assertEquals("both banks told of ${line(move)}", 2, told(c, move))
                assertEquals("account:BANK_SNB:2345", move.sourceContainerId)
            }
            assertEquals(told, all(c).size, before.size + all(c).count { it.startsWith("FEE") } - before.count { it.startsWith("FEE") })
        }
    }

    @Test
    fun theOtherSideOfHisOwnTransferJoinsIt() {
        val out = rajhi("حوالة محلية صادرة\nمصرف:SNB\nمن:1111\nمبلغ:SAR 800\nالى:$OWNER\nالى:2345\nالرسوم:SAR 0.58\nفي:26-9-12 12:00", "2026-09-12T09:00:00Z")
        UpgradeLedger.open(prepare = UpgradeLedger::stored, inbox = listOf(out), configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            c.processRawSmsUseCase.ingest(AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, "SNB-AlAhli",
                "حوالة واردة محلية\nمبلغ 800 SAR\nمن حساب *1111\nلحساب *2345\nبنك RAJHI BANK\nفي 12/09/26 12:01", Instant.parse("2026-09-12T09:01:00Z"))), logOutcome = false)
            settle(c)
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("FEE 0.58", "SELF_TRANSFER 800.00"), kinds(c))
            assertEquals(2, told(c, ofRajhi(c).single { it.type == FinancialTransactionType.SELF_TRANSFER }))
        }
    }

    /** Regression: a line added by hand that no pass had seen yet stood beside its own message, and the money counted twice. */
    @Test
    fun aLineHeAddedByHandGivesWayAndTheFormatsAreReadFromTheFileOnce() {
        val message = rajhi("قسط شركة تمويلية\nمبلغ: SAR 500.25\nمن: 1111\n26/8/20 10:15", "2026-08-20T07:15:00Z")
        lateinit var app: AppContainer
        var once = false
        UpgradeLedger.open(prepare = UpgradeLedger::stored, inbox = listOf(message), configure = { it.autoReviewEnabled = false; app = it },
            beforeInbox = { once = app.messagePatternStore.isReadingOnce }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            c.financialTransactionRepository.saveWithoutSms(FinancialTransaction(id = "statement:by-hand", type = FinancialTransactionType.EXPENSE,
                amount = Money.of("500.25", Currency.SAR), occurredAt = Instant.parse("2026-08-20T09:00:00Z"), sourceContainerId = "account:BANK_ALRAJHI:1111",
                destinationContainerId = null, merchant = "Added by hand", counterparty = null, categoryId = null, linkedParsedEventIds = emptyList(),
                occurredAtZone = UpgradeLedger.zone.id))
            c.readLearnedBanksBestEffort()
            assertTrue("the formats are not read from the file again for each message", once)
            settle(c)
            assertEquals(listOf("LOAN_REPAYMENT 500.25"), kinds(c))
        }
    }

    @Test
    fun aReadingThatWasStoppedInTheMiddleIsFinishedAtTheNextStart() {
        val message = rajhi("حوالة داخلية واردة\nمبلغ:SAR 300\nالى:1111\nمن:$SOMEONE\nمن:2222\nفي:26-8-9 12:00", "2026-08-09T09:00:00Z")
        UpgradeLedger.open(prepare = UpgradeLedger::stored, inbox = listOf(message), configure = { it.autoReviewEnabled = false }) { c ->
            assertTrue(c.correctHistoryAfterUpdateBestEffort())
            c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
            // Stored, and the app was gone before anything was worked out from it.
            c.historicalSmsBatchProcessor.startBatch(bankScopes = setOf(Bank("BANK_ALRAJHI"))).ingest(AndroidSmsMapper.toRawSms(message))
            assertTrue(ofRajhi(c).isEmpty())
            c.readLearnedBanksBestEffort()
            settle(c)
            assertEquals(listOf("EXTERNAL_TRANSFER_IN 300.00"), kinds(c))
        }
    }

    /** A bank with new formats that is missing from [BANKS_LEARNED_LATER] would show an updated ledger nothing until its next message. */
    @Test
    fun everyBankThatGotItsFormatsLaterIsReadBack() {
        val readBefore = setOf("BANK_ALINMA", "BANK_ALJAZIRA", "BANK_BARQ", "BANK_EMIRATES_NBD", "BANK_SAB", "BANK_SNB", "BANK_STC")
        val bundled = ApplicationProvider.getApplicationContext<Context>().assets.list("bank-patterns").orEmpty()
            .filter { it.endsWith(".patterns.json") }.mapTo(hashSetOf()) { it.removeSuffix(".patterns.json") }
        assertEquals(bundled - readBefore, BANKS_LEARNED_LATER)
    }

    private suspend fun upload(c: AppContainer, from: String, to: String, vararg lines: String) {
        c.settingsRegistryWorkflow.addAccount("BANK_ALRAJHI", "1111", null)
        val statement = "# masroof-statement-v1\n# periodStart=$from\n# periodEnd=$to\nbankId,accountMasked,bookedAt,direction,amount,currency,description\n" +
            lines.joinToString("") { "BANK_ALRAJHI,1111,$it\n" }
        val plan = c.statementUploads.preview(listOf(PickedStatement("statement.csv") { statement.toByteArray().inputStream() }))
        assertTrue("${plan.refused}", plan.refused.isEmpty())
        c.statementUploads.apply(plan)
        settle(c)
    }

    private suspend fun settle(c: AppContainer) {
        c.refreshReviewQueue()
        repeat(6) { if (!c.autoReviewWorkflow.runPass().changed) return }
    }

    private fun rajhi(body: String, at: String) = ProviderSmsRecord(null, "AlRajhiBank", body, Instant.parse(at))

    private suspend fun all(c: AppContainer) = c.financialTransactionRepository.listAll().map(::line).sorted()

    private suspend fun ofRajhi(c: AppContainer) = c.financialTransactionRepository.listAll()
        .filter { "account:BANK_ALRAJHI:1111" in listOf(it.sourceContainerId, it.destinationContainerId) }

    private suspend fun kinds(c: AppContainer) = ofRajhi(c).map { "${it.type} ${it.amount.amount.setScale(2, RoundingMode.HALF_EVEN)}" }.sorted()

    /** How many messages tell of [tx]. */
    private suspend fun told(c: AppContainer, tx: FinancialTransaction) = c.financialTransactionRepository.listRawSmsIds(tx.id).size

    private fun line(tx: FinancialTransaction) = "${tx.type} ${tx.amount.amount.setScale(2, RoundingMode.HALF_EVEN)} ${tx.amount.currency} " +
        "${tx.sourceContainerId} -> ${tx.destinationContainerId} ${tx.occurredAt} ${tx.categoryId}"

    private companion object {
        const val OWNER = "سالم مخترع للتجربة"
        const val SOMEONE = "شخص غيره للتجربة"
    }
}
