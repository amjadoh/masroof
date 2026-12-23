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
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.ownership.OwnershipConfirmationService
import com.baraa.masroof.domain.ownership.OwnershipResolver
import com.baraa.masroof.domain.repository.NoOpLoanRegistryRepository
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.sms.hash.SmsBodyHasher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
 * Invented people, accounts and amounts. Money from the owner's own account in a bank that sends no messages is a
 * move between the owner's accounts: the account is added by itself, and its older transfers stop being income.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OwnAccountFromHolderTest {
    private lateinit var db: MasroofDatabase
    private lateinit var rawRepo: RoomRawSmsRepository
    private lateinit var parsedRepo: RoomParsedEventRepository
    private lateinit var ftRepo: RoomFinancialTransactionRepository
    private lateinit var accounts: com.baraa.masroof.domain.repository.AccountRegistryRepository
    private lateinit var finder: OwnAccountFromHolder
    private lateinit var reconciliation: TransactionReconciliationService
    private val added = mutableListOf<AccountReference>()

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MasroofDatabase::class.java).allowMainThreadQueries().build()
        rawRepo = RoomRawSmsRepository(db.rawSmsDao())
        parsedRepo = RoomParsedEventRepository(db.parsedEventDao())
        ftRepo = RoomFinancialTransactionRepository(db.financialTransactionDao(), db.parsedEventDao())
        accounts = RoomAccountRegistryRepository.from(db)
        val cards = RoomCardRegistryRepository.from(db)
        val confirmation = OwnershipConfirmationService(accounts, cards, NoOpLoanRegistryRepository)
        confirmation.confirmAccountOwned(MAIN)
        confirmation.confirmAccountOwned(WALLET)
        finder = OwnAccountFromHolder(ftRepo, accounts, onAdded = { account, _ -> added += account })
        reconciliation = TransactionReconciliationService(
            parsedEventRepository = parsedRepo,
            rawSmsRepository = rawRepo,
            financialTransactionRepository = ftRepo,
            ownershipResolver = OwnershipResolver(accounts, cards, NoOpLoanRegistryRepository),
            reviewRepository = RoomReviewRepository(db.reviewItemDao()),
            zoneId = ZoneId.of("Asia/Riyadh"),
            ownAccountFromHolder = finder,
            joins = joined,
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun theOwnersNameOnAnUnknownAccountAddsItAndItsOlderTransfersStopBeingIncome() = runBlocking {
        // Before the app knows the owner's name, the transfer is money from someone else.
        incoming("old", "700.00", "1111", OWNER, "2026-05-01T10:00:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN), ftRepo.listAll().map { it.type })
        assertTrue(added.isEmpty())

        // One transfer between two of the owner's banks, paired by both messages, teaches the name.
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        reconciliation.reconcileAffectedRawSmsIds(listOf("pair-out", "pair-in"))
        assertEquals(setOf(OWNER), finder.ownerNames())

        // The next transfer from the unknown account carries that name: the account is the owner's.
        incoming("new", "1250.00", "1111", OWNER, "2026-05-20T10:00:00")
        reconciliation.reconcileAffectedRawSmsIds(listOf("new"))
        val own = AccountReference(OwnAccountFromHolder.OTHER_BANK, "1111")
        assertEquals(listOf(own), added)
        assertEquals(OwnershipStatus.OWNED, accounts.resolve(own))
        assertEquals("*1111", accounts.get(own)?.displayName)
        for (id in listOf("new", "old")) {
            val transfer = requireNotNull(ftRepo.findByRawSmsId(id))
            assertEquals(id, FinancialTransactionType.SELF_TRANSFER, transfer.type)
            assertEquals(id, "account:BANK_OTHER:1111", transfer.sourceContainerId)
            assertEquals(id, "account:BANK_SNB:4321", transfer.destinationContainerId)
        }

        // Known now: a later message needs no name, and the account is not added twice.
        incoming("later", "90.00", "1111", null, "2026-06-01T10:00:00")
        reconciliation.reconcileAffectedRawSmsIds(listOf("later"))
        assertEquals(FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId("later")?.type)
        assertEquals(1, added.size)

        // Taking the decision back makes all of it someone else's money again, and it is never re-added.
        assertTrue(finder.takeBack(own))
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("new")?.type)
        assertNull(ftRepo.findByRawSmsId("new")?.sourceContainerId)
        incoming("after", "60.00", "1111", OWNER, "2026-06-05T10:00:00")
        reconciliation.reconcileAffectedRawSmsIds(listOf("after"))
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("after")?.type)
        assertEquals(1, added.size)
    }

    @Test
    fun anotherPersonsNameOrAMaskedNameAddsNothing() = runBlocking {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        reconciliation.reconcileStoredEvents()
        incoming("stranger", "500.00", "2222", "OTHER PERSON NAME", "2026-05-20T10:00:00")
        incoming("masked", "500.00", "3333", "TEST PERS**", "2026-05-21T10:00:00")
        incoming("single", "500.00", "4444", "TEST", "2026-05-22T10:00:00")
        reconciliation.reconcileStoredEvents()
        for (id in listOf("stranger", "masked", "single")) {
            assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId(id)?.type)
        }
        assertTrue(added.isEmpty())
    }

    /** A stranger's account can end with the same digits as the owner's wallet: digits alone never make it the owner's. */
    @Test
    fun theSameLastDigitsAsAnOwnAccountInAnotherBankProveNothingWithoutTheName() = runBlocking {
        incoming("same-digits", "500.00", "8765", "OTHER PERSON NAME", "2026-05-20T10:00:00")
        incoming("no-name", "500.00", "8765", null, "2026-05-21T10:00:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("same-digits")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("no-name")?.type)
        assertTrue(added.isEmpty())
    }

    @Test
    fun withoutAPairedOwnTransferNoNameIsKnownSoNothingIsAdded() = runBlocking {
        incoming("first", "500.00", "1111", OWNER, "2026-05-20T10:00:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("first")?.type)
        assertTrue(finder.ownerNames().isEmpty())
        assertTrue(added.isEmpty())
    }

    @Test
    fun cashTheOwnerDepositsRaisesTheBalanceAndIsNeverIncome() = runBlocking {
        leg("deposit", SNB, MessageFamily.TRANSFER_IN, "700.00", null, MAIN, null, "2026-05-03T18:00:00", body = "ايداع صراف آلي\nمبلغ 700 SAR\nحساب 4321*")
        leg("salary", SNB, MessageFamily.TRANSFER_IN, "900.00", null, MAIN, null, "2026-05-04T18:00:00", body = "ايداع رواتب\nمبلغ SAR 900\nحساب4321*")
        reconciliation.reconcileStoredEvents()
        val deposit = requireNotNull(ftRepo.findByRawSmsId("deposit"))
        assertEquals(FinancialTransactionType.SELF_TRANSFER, deposit.type)
        assertNull(deposit.sourceContainerId)
        assertEquals("account:BANK_SNB:4321", deposit.destinationContainerId)
        // A salary deposit is still money from someone else.
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("salary")?.type)
        assertTrue(com.baraa.masroof.domain.rules.CashDepositPolicy.isCashDeposit("إيداع نقدي\nمبلغ 10"))
        assertTrue(!com.baraa.masroof.domain.rules.CashDepositPolicy.isCashDeposit("حوالة واردة\nايداع صراف"))
    }

    /**
     * A bank that prints the owner's name without the grandfather's still names the owner. A set-up account in a bank
     * the message does not name takes the transfer; a brother's name (other first word) or two words add nothing.
     */
    @Test
    fun theOwnersShorterNameStillProvesTheAccountAndASetUpAccountTakesItsTransfer() = runBlocking {
        ownPair("pair", "300.00", "2026-05-10T09:00:00", name = FULL_NAME)
        reconciliation.reconcileStoredEvents()
        assertEquals(setOf(FULL_NAME), finder.ownerNames())
        val lender = AccountReference(Bank("BANK_LENDER"), "5555")
        OwnershipConfirmationService(accounts, RoomCardRegistryRepository.from(db), NoOpLoanRegistryRepository).confirmAccountOwned(lender)

        incoming("short", "1300.00", "1111", "TEST FATHER FAMILY", "2026-05-20T10:00:00")
        incoming("set-up", "900.00", "5555", "TEST FATHER FAMILY", "2026-05-21T10:00:00")
        incoming("brother", "500.00", "2222", "OTHER FATHER FAMILY", "2026-05-22T10:00:00")
        incoming("two-words", "500.00", "3333", "TEST FAMILY", "2026-05-23T10:00:00")
        // The father's name is another: a cousin who shares the first, the grandfather's and the family name.
        incoming("cousin", "500.00", "6666", "TEST GRAND FAMILY", "2026-05-25T10:00:00")
        incoming("out-of-order", "500.00", "4444", "TEST GRAND FATHER FAMILY", "2026-05-24T10:00:00")
        reconciliation.reconcileStoredEvents()

        assertEquals(FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId("short")?.type)
        assertEquals("account:BANK_OTHER:1111", ftRepo.findByRawSmsId("short")?.sourceContainerId)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId("set-up")?.type)
        assertEquals("account:BANK_LENDER:5555", ftRepo.findByRawSmsId("set-up")?.sourceContainerId)
        for (id in listOf("brother", "two-words", "out-of-order", "cousin")) {
            assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId(id)?.type)
        }
        assertEquals(listOf(AccountReference(OwnAccountFromHolder.OTHER_BANK, "1111")), added)
    }

    /** The shorter name is a relative's whole name: the user said the account it was seen on is not his. */
    @Test
    fun aShorterNameSeenOnSomeoneElsesAccountProvesNothing() = runBlocking {
        ownPair("pair", "300.00", "2026-05-10T09:00:00", name = FULL_NAME)
        val relative = AccountReference(OwnAccountFromHolder.OTHER_BANK, "7777")
        accounts.observe(relative, "pair-in")
        accounts.setOwnership(relative, OwnershipStatus.EXTERNAL)
        leg("his", SNB, MessageFamily.TRANSFER_OUT, "80.00", MAIN, relative, "TEST FATHER FAMILY", "2026-05-12T10:00:00")
        reconciliation.reconcileStoredEvents()
        incoming("short", "1300.00", "1111", "TEST FATHER FAMILY", "2026-05-20T10:00:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("short")?.type)
        assertTrue(added.isEmpty())
    }

    /** «حوالة واردة محلية … من *1111 NAME»: the sender's bank is not named, only the account's last digits. */
    private suspend fun incoming(id: String, amount: String, fromLast4: String, sender: String?, local: String) =
        leg(id, SNB, MessageFamily.TRANSFER_IN, amount, AccountReference(Bank.UNKNOWN, fromLast4), MAIN, sender, local)

    private val decisions by lazy { com.baraa.masroof.data.autoreview.AutoDecisionStore(java.io.File.createTempFile("decisions", ".json").apply { delete(); deleteOnExit() }) }

    private fun byName() = OwnerNamedTransfers(ftRepo, accounts, RoomReviewRepository(db.reviewItemDao()),
        com.baraa.masroof.data.repository.RoomUserCorrectionRepository(db.userCorrectionDao()), decisions, { finder.ownerNames() }, parsed = parsedRepo, joins = joined)

    private val joined = object : MessageJoinLog {
        val kept = hashSetOf<String>()
        override fun allowed(rawSmsId: String) = true
        override fun stands(rawSmsId: String) = rawSmsId in kept || decisions.load().records.any { it.undoneAtEpochMillis == null && it.patternId != null && (it.rawSmsId == rawSmsId || it.patternId == rawSmsId) }
        override fun beforeJoin(kept: com.baraa.masroof.domain.model.FinancialTransaction, joining: ParsedEvent) { this.kept += joining.rawSmsId }
    }

    /** Regression: he sent himself 4000 from his wallet; one message named him and the other named nobody: spending and income. */
    @Test
    fun aTransferInTheOwnersNameAndTheMoneyThatArrivedAreOneMoveOfHisAndUndoPartsThem() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        leg("sent", BARQ, MessageFamily.TRANSFER_OUT, "4000.00", WALLET, null, OWNER, "2026-06-20T21:43:00")
        leg("came", SNB, MessageFamily.TRANSFER_IN, "4000.00", null, MAIN, null, "2026-06-20T21:46:00")
        // The same sum to someone else, and one that arrived from someone else by name, are not his.
        leg("other", BARQ, MessageFamily.TRANSFER_OUT, "4000.00", WALLET, null, "OTHER PERSON NAME", "2026-06-22T21:43:00")
        leg("gift", SNB, MessageFamily.TRANSFER_IN, "4000.00", null, MAIN, "OTHER PERSON NAME", "2026-06-20T22:00:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, ftRepo.findByRawSmsId("sent")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("came")?.type)

        assertEquals(1, byName().run())
        val move = requireNotNull(ftRepo.findByRawSmsId("sent"))
        assertEquals(move.id, ftRepo.findByRawSmsId("came")?.id)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, move.type)
        assertEquals("account:BANK_BARQ:8765" to "account:BANK_SNB:4321", move.sourceContainerId to move.destinationContainerId)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, ftRepo.findByRawSmsId("other")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("gift")?.type)
        reconciliation.reconcileStoredEvents()
        assertEquals("a later pass keeps it", move.id, ftRepo.findByRawSmsId("came")?.id)
        assertEquals(0, byName().run())

        assertTrue(byName().undo(decisions.load().records.single()))
        reconciliation.reconcileStoredEvents()
        assertEquals(0, byName().run())
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, ftRepo.findByRawSmsId("sent")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("came")?.type)
    }

    /** Regression: the sending bank told of a move to his wallet, and the wallet's own message stood as income beside it. */
    @Test
    fun moneyThatArrivesWhereHisOwnMoveWentIsThatMoveAndNotIncome() = runBlocking {
        // Read when the wallet's message was not there yet; the sum holds the bank's fee.
        leg("move", SNB, MessageFamily.TRANSFER_OUT, "5000.50", MAIN, WALLET, null, "2026-04-27T21:09:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId("move")?.type)
        leg("arrived", BARQ, MessageFamily.TRANSFER_IN, "5000.00", null, WALLET, null, "2026-04-27T21:50:00")
        leg("later", BARQ, MessageFamily.TRANSFER_IN, "5000.00", null, WALLET, null, "2026-04-27T23:10:00")
        reconciliation.reconcileStoredEvents()
        val apart = ftRepo.findByRawSmsId("arrived")?.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN
        assertEquals(if (apart) 1 else 0, byName().run())
        assertEquals(ftRepo.findByRawSmsId("move")?.id, ftRepo.findByRawSmsId("arrived")?.id)
        assertEquals("5000.50", ftRepo.findByRawSmsId("arrived")?.amount?.amount?.toPlainString())
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("later")?.type)
        // The next pass reads both again, 41 minutes apart, and leaves them one.
        reconciliation.reconcileStoredEvents()
        assertEquals(ftRepo.findByRawSmsId("move")?.id, ftRepo.findByRawSmsId("arrived")?.id)
        assertEquals(0, byName().run())
        assertTrue("this proves nothing when the messages pair by themselves", apart)
    }

    /** Regression: the first message made the move his at once, and the other bank's, minutes later, stood as income for good. */
    @Test
    fun theOtherBanksMessageJoinsTheMoveWhicheverOfTheTwoCameFirst() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        suspend fun check(first: String, second: String, late: Boolean) {
            val move = requireNotNull(ftRepo.findByRawSmsId(first))
            assertEquals(move.id, ftRepo.findByRawSmsId(second)?.id)
            assertEquals(FinancialTransactionType.SELF_TRANSFER, move.type)
            assertEquals("account:BANK_BARQ:8765" to "account:BANK_SNB:4321", move.sourceContainerId to move.destinationContainerId)
            reconciliation.reconcileStoredEvents()
            assertEquals("a later pass keeps it, late=$late", move.id, ftRepo.findByRawSmsId(second)?.id)
            assertEquals(0, byName().run())
            val record = decisions.load().records.single { it.rawSmsId == first }
            assertEquals(second, record.patternId)
            assertTrue(byName().undo(record))
            reconciliation.reconcileStoredEvents()
            assertEquals(0, byName().run())
            assertTrue(ftRepo.findByRawSmsId(first)?.id != ftRepo.findByRawSmsId(second)?.id)
            assertTrue(listOf(first, second).none { ftRepo.findByRawSmsId(it)?.type == FinancialTransactionType.SELF_TRANSFER })
            decisions.update { log -> log.copy(records = log.records.map { if (it.id == record.id) it.copy(undoneAtEpochMillis = 1) else it }) }
        }
        leg("sent", BARQ, MessageFamily.TRANSFER_OUT, "4000.00", WALLET, null, OWNER, "2026-06-20T21:43:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        assertEquals("nothing new, nothing changes", 0, byName().run())
        leg("came", SNB, MessageFamily.TRANSFER_IN, "4000.00", null, MAIN, null, "2026-06-20T21:46:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        check("sent", "came", late = false)

        // The money's message first, the sender's after it, and further apart than two messages pair by themselves.
        leg("came-first", SNB, MessageFamily.TRANSFER_IN, "4100.00", null, MAIN, OWNER, "2026-06-25T21:46:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        leg("sent-after", BARQ, MessageFamily.TRANSFER_OUT, "4100.00", WALLET, null, null, "2026-06-25T21:05:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        check("came-first", "sent-after", late = true)
    }

    /** Money that is his by the name, and then the sender's message that names both of his accounts. */
    @Test
    fun aHalfThatIsHisByNameJoinsTheMoveThatNamesBothAccountsLater() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        leg("came", BARQ, MessageFamily.TRANSFER_IN, "700.00", null, WALLET, OWNER, "2026-07-28T20:46:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        leg("move", SNB, MessageFamily.TRANSFER_OUT, "700.50", MAIN, WALLET, null, "2026-07-28T20:06:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(1, byName().run())
        val move = requireNotNull(ftRepo.findByRawSmsId("move"))
        assertEquals(move.id, ftRepo.findByRawSmsId("came")?.id)
        assertEquals("700.50", move.amount.amount.toPlainString())
        assertTrue("the join's own record undoes it", decisions.load().records.none { it.rawSmsId == "came" })
        reconciliation.reconcileStoredEvents()
        assertEquals(move.id, ftRepo.findByRawSmsId("came")?.id)
        assertEquals(0, byName().run())
    }

    @Test
    fun hisNameInBothMessagesGivesTheMoneyADayAndInOneAnHour() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        leg("sent-a", BARQ, MessageFamily.TRANSFER_OUT, "410.00", WALLET, null, OWNER, "2026-06-20T10:00:00")
        leg("came-a", SNB, MessageFamily.TRANSFER_IN, "410.00", null, MAIN, OWNER, "2026-06-20T18:00:00")
        leg("sent-b", BARQ, MessageFamily.TRANSFER_OUT, "420.00", WALLET, null, OWNER, "2026-06-21T10:00:00")
        leg("came-b", SNB, MessageFamily.TRANSFER_IN, "420.00", null, MAIN, null, "2026-06-21T18:00:00")
        // Money cannot arrive an hour before it left.
        leg("move", SNB, MessageFamily.TRANSFER_OUT, "430.00", MAIN, WALLET, null, "2026-06-22T10:50:00")
        leg("before", BARQ, MessageFamily.TRANSFER_IN, "430.00", null, WALLET, null, "2026-06-22T10:10:00")
        // A message that prints no time only says when it came: this one came late, after the money's own.
        leg("move-late", SNB, MessageFamily.TRANSFER_OUT, "440.00", MAIN, WALLET, null, "2026-06-23T10:26:00", printsTime = false)
        leg("came-d", BARQ, MessageFamily.TRANSFER_IN, "440.00", null, WALLET, null, "2026-06-23T10:10:00")
        reconciliation.reconcileStoredEvents()
        byName().run()
        assertEquals(ftRepo.findByRawSmsId("move-late")?.id, ftRepo.findByRawSmsId("came-d")?.id)
        assertEquals(ftRepo.findByRawSmsId("sent-a")?.id, ftRepo.findByRawSmsId("came-a")?.id)
        assertEquals(FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId("sent-b")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("came-b")?.type)
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("before")?.type)
    }

    @Test
    fun aMoveTheOwnerDecidedHimselfTakesNoOtherMessage() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        leg("move", SNB, MessageFamily.TRANSFER_OUT, "500.00", MAIN, WALLET, null, "2026-06-22T10:00:00")
        reconciliation.reconcileStoredEvents()
        leg("arrived", BARQ, MessageFamily.TRANSFER_IN, "500.00", null, WALLET, null, "2026-06-22T10:40:00")
        reconciliation.reconcileStoredEvents()
        val move = requireNotNull(ftRepo.findByRawSmsId("move"))
        com.baraa.masroof.data.repository.RoomUserCorrectionRepository(db.userCorrectionDao()).save(com.baraa.masroof.domain.model.UserCorrection(
            id = "his", targetRawSmsId = "move", correctedType = null, correctedAmount = null, correctedMerchant = null, correctedCounterparty = "HIS OWN NOTE", createdAt = Instant.EPOCH))
        assertEquals(0, byName().run())
        assertEquals(move, ftRepo.findByRawSmsId("move"))
    }

    @Test
    fun aTransferInHisNameAloneIsHisButNotWhenSomeoneElseCarriesTheNameOrTwoFit() = runBlocking<Unit> {
        ownPair("pair", "300.00", "2026-05-10T09:00:00")
        leg("alone", SNB, MessageFamily.TRANSFER_IN, "900.00", null, MAIN, OWNER, "2026-05-24T10:03:00")
        // Two sums arrived that could be this one: it is his, and neither of them is taken for it.
        leg("sent", BARQ, MessageFamily.TRANSFER_OUT, "100.00", WALLET, null, OWNER, "2026-04-19T14:55:00")
        leg("a", SNB, MessageFamily.TRANSFER_IN, "100.00", null, MAIN, null, "2026-04-19T14:56:00")
        leg("b", SNB, MessageFamily.TRANSFER_IN, "100.00", null, MAIN, null, "2026-04-19T15:40:00")
        reconciliation.reconcileStoredEvents()
        assertEquals(2, byName().run())
        for (id in listOf("alone", "sent")) assertEquals(id, FinancialTransactionType.SELF_TRANSFER, ftRepo.findByRawSmsId(id)?.type)
        for (id in listOf("a", "b")) assertEquals(id, FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId(id)?.type)
        val record = decisions.load().records.single { it.rawSmsId == "alone" }
        assertTrue(byName().undo(record))
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("alone")?.type)

        // The same name on an account he said is not his: the name proves nothing any more.
        val stranger = AccountReference(BARQ, "5555")
        accounts.observe(stranger, "pair-in")
        accounts.setOwnership(stranger, OwnershipStatus.EXTERNAL)
        leg("namesake", SNB, MessageFamily.TRANSFER_IN, "70.00", stranger, MAIN, OWNER, "2026-07-01T10:00:00")
        leg("unsure", SNB, MessageFamily.TRANSFER_IN, "80.00", null, MAIN, OWNER, "2026-07-02T10:00:00")
        reconciliation.reconcileStoredEvents()
        byName().run()
        assertEquals(FinancialTransactionType.EXTERNAL_TRANSFER_IN, ftRepo.findByRawSmsId("unsure")?.type)
    }

    /** The wallet's outgoing message and the bank's incoming one, a minute apart, both naming the owner. */
    private suspend fun ownPair(id: String, amount: String, local: String, name: String = OWNER) {
        leg("$id-out", BARQ, MessageFamily.TRANSFER_OUT, amount, WALLET, AccountReference(SNB, null), name, local)
        leg("$id-in", SNB, MessageFamily.TRANSFER_IN, amount, AccountReference(BARQ, null), MAIN, name,
            LocalDateTime.parse(local).plusMinutes(1).toString())
    }

    private suspend fun leg(id: String, bank: Bank, family: MessageFamily, amount: String, source: AccountReference?,
        destination: AccountReference?, counterparty: String?, local: String, body: String = "fictional $id", printsTime: Boolean = true) {
        val at = LocalDateTime.parse(local)
        val receivedAt: Instant = at.atZone(ZoneId.of("Asia/Riyadh")).toInstant()
        rawRepo.insertIfAbsent(RawSms(id, bank.id, body, receivedAt, id, SmsBodyHasher.sha256Hex(body)))
        parsedRepo.save(
            ParsedEvent(
                id = "evt-$id", rawSmsId = id, bank = bank, messageFamily = family,
                direction = if (family == MessageFamily.TRANSFER_IN) MoneyDirection.INCOMING else MoneyDirection.OUTGOING,
                amount = Money.of(amount, Currency.SAR), purchaseChannel = null,
                sourceAccountRef = source, destinationAccountRef = destination, cardRef = null,
                merchant = null, counterparty = counterparty, occurredAt = receivedAt.takeUnless { printsTime }, bankNetworkType = BankNetworkType.INTER_BANK,
                confidence = Confidence(1.0, emptyList()), parseStatus = ParseStatus.SUCCESS,
            ),
            ParsedEventDetails(occurredAtLocal = at.takeIf { printsTime }),
        )
    }

    private companion object {
        const val OWNER = "TEST PERSON NAME"
        const val FULL_NAME = "TEST FATHER GRAND FAMILY"
        val SNB = Bank("BANK_SNB")
        val BARQ = Bank("BANK_BARQ")
        val MAIN = AccountReference(SNB, "4321")
        val WALLET = AccountReference(BARQ, "8765")
    }
}
