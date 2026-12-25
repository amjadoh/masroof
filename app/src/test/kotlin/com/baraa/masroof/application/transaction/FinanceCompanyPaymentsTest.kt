package com.baraa.masroof.application.transaction

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.repository.RoomAccountRegistryRepository
import com.baraa.masroof.data.repository.RoomCardRegistryRepository
import com.baraa.masroof.data.repository.RoomFinancialTransactionRepository
import com.baraa.masroof.data.repository.RoomParsedEventRepository
import com.baraa.masroof.data.repository.RoomRawSmsRepository
import com.baraa.masroof.data.repository.RoomReviewRepository
import com.baraa.masroof.data.room.MasroofDatabase
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.BankNetworkType
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.PurchaseChannel
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.ownership.OwnershipConfirmationService
import com.baraa.masroof.domain.ownership.OwnershipResolver
import com.baraa.masroof.domain.repository.NoOpLoanRegistryRepository
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.sms.hash.SmsBodyHasher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Invented companies, accounts and amounts. Money to a finance company is a commitment payment; a debit inside the
 * financing that an earlier payment fed is not counted again; a transfer to the owner's own wallet through the bank
 * that hosts its IBAN is the owner's own move.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FinanceCompanyPaymentsTest {
    private lateinit var db: MasroofDatabase
    private lateinit var rawRepo: RoomRawSmsRepository
    private lateinit var parsedRepo: RoomParsedEventRepository
    private lateinit var ftRepo: RoomFinancialTransactionRepository
    private lateinit var reconciliation: TransactionReconciliationService
    private val zone = ZoneId.of("Asia/Riyadh")
    private var correctsFunding = true

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MasroofDatabase::class.java).allowMainThreadQueries().build()
        rawRepo = RoomRawSmsRepository(db.rawSmsDao())
        parsedRepo = RoomParsedEventRepository(db.parsedEventDao())
        ftRepo = RoomFinancialTransactionRepository(db.financialTransactionDao(), db.parsedEventDao())
        val accounts = RoomAccountRegistryRepository.from(db)
        val cards = RoomCardRegistryRepository.from(db)
        val confirmation = OwnershipConfirmationService(accounts, cards, NoOpLoanRegistryRepository)
        confirmation.confirmAccountOwned(MAIN)
        confirmation.confirmAccountOwned(WALLET)
        reconciliation = TransactionReconciliationService(
            parsedEventRepository = parsedRepo,
            rawSmsRepository = rawRepo,
            financialTransactionRepository = ftRepo,
            ownershipResolver = OwnershipResolver(accounts, cards, NoOpLoanRegistryRepository),
            reviewRepository = RoomReviewRepository(db.reviewItemDao()),
            zoneId = zone,
            correctsFunding = { correctsFunding },
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun paymentsToAFinanceCompanyAreCommitmentPaymentsNotPurchasesOrTransfersToOthers() = runBlocking {
        event("purchase", SNB, MessageFamily.PURCHASE, "700.00", MAIN, null, "2026-05-01T10:00:00", merchant = LENDER)
        event("shop", SNB, MessageFamily.PURCHASE, "45.00", MAIN, null, "2026-05-01T11:00:00", merchant = "TEST MARKET")
        event("bill", SNB, MessageFamily.BILL_PAYMENT, "700.00", MAIN, null, "2026-05-02T10:00:00", biller = "شركة الاختبار للتمويل")
        event("payoff", SNB, MessageFamily.TRANSFER_OUT, "9000.00", MAIN, AccountReference(Bank("BANK_RIYAD"), null),
            "2026-05-03T10:00:00", counterparty = LENDER)
        event("friend", SNB, MessageFamily.TRANSFER_OUT, "100.00", MAIN, AccountReference(Bank("BANK_RIYAD"), null),
            "2026-05-03T12:00:00", counterparty = "OTHER PERSON NAME")
        reconciliation.reconcileStoredEvents()

        val purchase = posted("purchase")
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, purchase.type)
        assertEquals("account:BANK_SNB:4321", purchase.sourceContainerId)
        assertFalse(FinanceCompanyPolicy.isSettlement(purchase))
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, posted("bill").type)
        // A bank transfer to the lender paid the financing off.
        assertTrue(FinanceCompanyPolicy.isSettlement(posted("payoff")))
        assertEquals(FinancialTransactionType.EXPENSE, posted("shop").type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, posted("friend").type)
    }

    @Test
    fun aPurchasePostedBeforeTheRuleIsHealedByTheNextFullPass() = runBlocking {
        val old = event("old", SNB, MessageFamily.PURCHASE, "700.00", MAIN, null, "2026-04-01T10:00:00", merchant = LENDER)
        save(old, FinancialTransactionType.EXPENSE, "account:BANK_SNB:4321", null)
        assertEquals(FinancialTransactionType.EXPENSE, posted("old").type)
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, posted("old").type)
    }

    /** Regression: he went back from the correction, and the next full pass made it again. What he paid a company is still a payment. */
    @Test
    fun afterHeWentBackNoPassTurnsHisIncomeIntoAFinancing() = runBlocking {
        save(event("old", SNB, MessageFamily.TRANSFER_IN, "5000.00", null, MAIN, "2026-04-01T10:00:00", counterparty = LENDER),
            FinancialTransactionType.EXTERNAL_TRANSFER_IN, null, "account:BANK_SNB:4321")
        save(event("paid", SNB, MessageFamily.PURCHASE, "700.00", MAIN, null, "2026-04-02T10:00:00", merchant = LENDER), FinancialTransactionType.EXPENSE, "account:BANK_SNB:4321", null)
        correctsFunding = false
        reconciliation.reconcileStoredEvents()
        assertEquals(0, reconciliation.correctMoneyFromLenders())
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, posted("old").type)
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, posted("paid").type)
        correctsFunding = true
        assertEquals(1, reconciliation.correctMoneyFromLenders())
        assertEquals(FinancialTransactionType.ADJUSTMENT, posted("old").type)
    }

    /** Regression: with no statement uploaded, the financing itself was counted as income. */
    @Test
    fun aFinancingPaidOutToHimRaisesTheBalanceAndIsNotIncome() = runBlocking {
        event("paid-out", SNB, MessageFamily.TRANSFER_IN, "20000.00", null, MAIN, "2026-05-01T10:00:00", counterparty = LENDER)
        event("friend", SNB, MessageFamily.TRANSFER_IN, "100.00", null, MAIN, "2026-05-02T10:00:00", counterparty = "OTHER PERSON NAME")
        event("salary", SNB, MessageFamily.TRANSFER_IN, "9000.00", null, MAIN, "2026-05-03T10:00:00", counterparty = LENDER, salary = true)
        event("payroll", SNB, MessageFamily.TRANSFER_IN, "9000.00", null, MAIN, "2026-06-03T10:00:00", counterparty = "$LENDER PAYROLL")
        // One posted as income before the rule is put right by the next full pass.
        save(event("old", SNB, MessageFamily.TRANSFER_IN, "5000.00", null, MAIN, "2026-04-01T10:00:00", counterparty = LENDER),
            FinancialTransactionType.EXTERNAL_TRANSFER_IN, null, "account:BANK_SNB:4321")
        reconciliation.reconcileStoredEvents()

        for (id in listOf("paid-out", "old")) {
            assertEquals(id, FinancialTransactionType.ADJUSTMENT, posted(id).type)
            assertEquals(id, FinanceCompanyPolicy.FUNDED, posted(id).categoryId)
        }
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, posted("friend").type)
        for (id in listOf("salary", "payroll")) assertTrue(id, posted(id).type != FinancialTransactionType.ADJUSTMENT)
        // The account has the money all the same.
        val funded = listOf(posted("paid-out"), posted("old"))
        assertEquals(java.math.BigDecimal("25000.00"), com.baraa.masroof.application.dashboard.AccountHiddenMoves.of("account:BANK_SNB:4321", funded, emptyMap()).setScale(2))
        // A second pass changes nothing.
        reconciliation.reconcileStoredEvents()
        assertEquals(funded, listOf(posted("paid-out"), posted("old")))
    }

    /** Regression: a ledger already corrected once never has a full pass again, so its older financings stayed income. */
    @Test
    fun aFinancingAnOlderVersionPostedAsIncomeIsPutRightWithoutAFullPass() = runBlocking {
        suspend fun older(id: String, name: String, salary: Boolean? = null) = save(event(id, SNB, MessageFamily.TRANSFER_IN, "5000.00", null, MAIN,
            "2026-04-01T10:00:00", counterparty = name, salary = salary), FinancialTransactionType.EXTERNAL_TRANSFER_IN, null, "account:BANK_SNB:4321")
        older("lender", LENDER)
        older("friend", "OTHER PERSON NAME")
        older("salary", LENDER, salary = true)
        older("his-word", LENDER)
        // What the owner himself said about a message stands.
        RoomReviewRepository(db.reviewItemDao()).run {
            val asked = upsertRequired("his-word", com.baraa.masroof.domain.model.ReviewKind.NEEDS_REVIEW, listOf("needs_review"), Instant.EPOCH)
            markResolved(asked.id, com.baraa.masroof.domain.model.ReviewResolutionKind.USER_EXTERNAL_TRANSFER, Instant.EPOCH, null)
        }
        assertEquals(1, reconciliation.correctMoneyFromLenders())
        assertEquals(FinancialTransactionType.ADJUSTMENT to FinanceCompanyPolicy.FUNDED, posted("lender").let { it.type to it.categoryId })
        for (id in listOf("friend", "salary", "his-word")) assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_IN, posted(id).type)
        assertEquals(0, reconciliation.correctMoneyFromLenders())
    }

    @Test
    fun debitsInsideTheFinancingFedByAnEarlierPaymentAreNotCountedAgain() = runBlocking {
        // One payment of 1,000 into the financing, from the owner's account in another bank.
        val payment = event("payment", SNB, MessageFamily.BILL_PAYMENT, "1000.00", MAIN, null, "2026-11-27T12:00:00")
        save(payment, FinancialTransactionType.LOAN_REPAYMENT, "account:BANK_SNB:4321", "loan:BANK_TESTFIN:PERSONAL")
        // The financing account then takes its installment, a late fee and, days later, what was left.
        val installment = event("installment", FIN, MessageFamily.FINANCING_INSTALLMENT, "600.00", null, null, "2026-11-27T08:00:00")
        val lateFee = event("late-fee", FIN, MessageFamily.FEE, "50.00", null, null, "2026-11-27T08:00:00")
        val rest = event("rest", FIN, MessageFamily.FINANCING_INSTALLMENT, "350.00", null, null, "2026-12-01T08:00:00")
        // Nothing fed this one: it stays counted.
        val unfed = event("unfed", FIN, MessageFamily.FEE, "80.00", null, null, "2026-12-05T08:00:00")
        listOf(installment, lateFee, rest, unfed).forEach { save(it, FinancialTransactionType.FEE, null, null) }
        // Another bank's fee is never touched.
        save(event("other-fee", SNB, MessageFamily.FEE, "5.00", MAIN, null, "2026-11-27T09:00:00"), FinancialTransactionType.FEE,
            "account:BANK_SNB:4321", null)
        reconciliation.reconcileStoredEvents()

        for (id in listOf("installment", "late-fee", "rest")) {
            val row = posted(id)
            assertEquals(id, FinancialTransactionType.ADJUSTMENT, row.type)
            assertEquals(id, FinancialTransactionType.FEE, FinanceCompanyPolicy.insideOriginalType(row))
        }
        assertEquals(FinancialTransactionType.FEE, posted("unfed").type)
        assertEquals(FinancialTransactionType.FEE, posted("other-fee").type)
        assertEquals(FinancialTransactionType.LOAN_REPAYMENT, posted("payment").type)
        // A second pass changes nothing.
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.ADJUSTMENT, posted("rest").type)
        assertEquals(FinancialTransactionType.FEE, posted("unfed").type)
    }

    @Test
    fun aTransferToTheOwnersWalletThroughItsIbanBankIsAnOwnMoveEvenWithoutTheWalletsMessage() = runBlocking {
        event("to-wallet", SNB, MessageFamily.TRANSFER_OUT, "300.00", MAIN, AccountReference(IBAN_BANK, "8765"), "2026-05-01T10:00:00")
        event("to-stranger", SNB, MessageFamily.TRANSFER_OUT, "300.00", MAIN, AccountReference(IBAN_BANK, "5555"), "2026-05-02T10:00:00")
        reconciliation.reconcileStoredEvents()
        val own = posted("to-wallet")
        assertEquals(FinancialTransactionType.SELF_TRANSFER, own.type)
        assertEquals("account:BANK_SNB:4321", own.sourceContainerId)
        assertEquals("account:BANK_BARQ:8765", own.destinationContainerId)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, posted("to-stranger").type)

        // A transfer posted as money to someone else before the rule is healed by the next full pass.
        val old = event("old-wallet", SNB, MessageFamily.TRANSFER_OUT, "150.00", MAIN, AccountReference(IBAN_BANK, "8765"), "2026-03-01T10:00:00")
        save(old, FinancialTransactionType.EXTERNAL_TRANSFER_OUT, "account:BANK_SNB:4321", "account:BANK_ANB:8765")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.SELF_TRANSFER, posted("old-wallet").type)
        assertEquals("account:BANK_BARQ:8765", posted("old-wallet").destinationContainerId)
        assertNull(posted("old-wallet").categoryId)
    }

    private suspend fun posted(id: String): FinancialTransaction = requireNotNull(ftRepo.findByRawSmsId(id)) { "not posted: $id" }

    private suspend fun save(event: ParsedEvent, type: FinancialTransactionType, source: String?, destination: String?) {
        val at = requireNotNull(rawRepo.getById(event.rawSmsId)).receivedAt
        ftRepo.save(FinancialTransaction.fromSingleEvent(event, type, at, source, destination, zone.id), listOf(event.rawSmsId))
    }

    private suspend fun event(id: String, bank: Bank, family: MessageFamily, amount: String, source: AccountReference?,
        destination: AccountReference?, local: String, merchant: String? = null, counterparty: String? = null,
        biller: String? = null, salary: Boolean? = null): ParsedEvent {
        val at = LocalDateTime.parse(local)
        val receivedAt: Instant = at.atZone(zone).toInstant()
        val body = "fictional $id"
        rawRepo.insertIfAbsent(RawSms(id, bank.id, body, receivedAt, id, SmsBodyHasher.sha256Hex(body)))
        val event = ParsedEvent(
            id = "evt-$id", rawSmsId = id, bank = bank, messageFamily = family,
            direction = if (family == MessageFamily.TRANSFER_IN) MoneyDirection.INCOMING else MoneyDirection.OUTGOING,
            amount = Money.of(amount, Currency.SAR),
            purchaseChannel = if (family == MessageFamily.PURCHASE) PurchaseChannel.POS else null,
            sourceAccountRef = source, destinationAccountRef = destination, cardRef = null,
            merchant = merchant, counterparty = counterparty, occurredAt = null,
            bankNetworkType = if (family == MessageFamily.TRANSFER_OUT || family == MessageFamily.TRANSFER_IN) BankNetworkType.INTER_BANK else null,
            confidence = Confidence(1.0, emptyList()), parseStatus = ParseStatus.SUCCESS,
        )
        parsedRepo.save(event, ParsedEventDetails(occurredAtLocal = at, biller = biller, salaryIncomeWording = salary))
        return event
    }

    private companion object {
        const val LENDER = "TEST FINANCE COMPANY"
        val SNB = Bank("BANK_SNB")
        val FIN = Bank("BANK_TESTFIN")
        val IBAN_BANK = Bank("BANK_ANB")
        val MAIN = AccountReference(SNB, "4321")
        val WALLET = AccountReference(Bank("BANK_BARQ"), "8765")
    }
}
