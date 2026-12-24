package com.baraa.masroof.application.statement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.ExchangeRateSource
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.FinancialTransactionType.EXPENSE
import com.baraa.masroof.domain.model.FinancialTransactionType.EXTERNAL_TRANSFER_IN
import com.baraa.masroof.domain.model.FinancialTransactionType.EXTERNAL_TRANSFER_OUT
import com.baraa.masroof.domain.model.FinancialTransactionType.SELF_TRANSFER
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.model.UserCorrection
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.hash.SmsBodyHasher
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
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/**
 * A message that comes after the statement told of its movement. In every case the ledger must hold what it would have
 * held had the message come first, and taking the statement back must leave the messages alone. Invented data only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StatementLateMessagesTest {
    private val zone = ZoneId.of("Asia/Riyadh")

    @Test fun aForeignPurchaseTakesItsLineInRiyals() = fixture { c ->
        c.upload(csv(A, "2026-10-05,DEBIT,76.10,SHOP شراء"))
        c.message("usd", EXPENSE, "20.00", 5, source = A.id, currency = Currency.USD, rate = "3.75")
        assertEquals(1, c.statementUploads.meetLateMessages())
        assertEquals(listOf("76.10 SAR"), c.amounts())
        assertTrue(c.statementUploads.undoLast() != null)
        assertEquals(listOf("20.00 USD"), c.amounts())
    }

    @Test fun aMessageThatNamedNoAccountTakesItsLine() = fixture { c ->
        c.upload(csv(A, "2026-10-05,DEBIT,40.00,سحب نقدي صراف"))
        c.message("atm", FinancialTransactionType.CASH_WITHDRAWAL, "40.00", 5)
        c.statementUploads.meetLateMessages()
        assertEquals(A.id, c.rows().single().sourceContainerId)
    }

    @Test fun aDebitCardLinkedToNoneOfTwoAccountsTakesItsLine() = fixture { c ->
        val card = CardReference(Bank(BANK), "4545")
        c.cardRegistryRepository.setOwnership(card, OwnershipStatus.OWNED)
        c.cardRegistryRepository.updateCardType(card, CardType.DEBIT)
        c.upload(csv(A, "2026-10-05,DEBIT,33.00,SHOP شراء"))
        c.message("mada", EXPENSE, "33.00", 5, source = "card:$BANK:4545")
        c.statementUploads.meetLateMessages()
        assertEquals(1, c.rows().size)
    }

    @Test fun theOtherSideOfAMoveAStatementCompletedJoinsItAndIsNoIncome() = fixture { c ->
        c.message("out", EXTERNAL_TRANSFER_OUT, "500.00", 5, source = OTHER.id)
        // The statement of the account it reached names the account it left.
        c.upload(csv(A, "2026-10-05,CREDIT,500.00,حوالة واردة من ${OTHER.iban}"))
        assertEquals(SELF_TRANSFER, c.rows().single().type)
        c.message("in", EXTERNAL_TRANSFER_IN, "500.00", 5, destination = A.id)
        c.statementUploads.meetLateMessages()
        val move = c.rows().single()
        assertEquals(listOf(SELF_TRANSFER, OTHER.id, A.id), listOf(move.type, move.sourceContainerId, move.destinationContainerId))
        assertEquals(2, c.financialTransactionRepository.listRawSmsIds(move.id).size)
        c.statementUploads.undoLast()
        assertEquals(setOf("tx-out" to EXTERNAL_TRANSFER_OUT, "tx-in" to EXTERNAL_TRANSFER_IN), c.rows().map { it.id to it.type }.toSet())
    }

    @Test fun bothMessagesOfAMoveOnlyTheStatementToldOfBecomeIt() = fixture { c ->
        c.upload(csv(A, "2026-10-05,CREDIT,500.00,حوالة واردة من ${OTHER.iban}"))
        assertEquals(OTHER.id to A.id, c.rows().single().let { it.sourceContainerId to it.destinationContainerId })
        c.message("in", EXTERNAL_TRANSFER_IN, "500.00", 5, destination = A.id)
        c.statementUploads.meetLateMessages()
        c.message("out", EXTERNAL_TRANSFER_OUT, "500.00", 5, source = OTHER.id)
        c.statementUploads.meetLateMessages()
        val move = c.rows().single()
        assertEquals(listOf(SELF_TRANSFER, OTHER.id, A.id), listOf(move.type, move.sourceContainerId, move.destinationContainerId))
    }

    /** Several messages can wait and meet at once; they end where they do one by one. */
    @Test fun bothMessagesOfAMoveThatMeetTogetherBecomeItToo() = fixture { c ->
        c.upload(csv(A, "2026-10-05,CREDIT,500.00,حوالة واردة من ${OTHER.iban}"))
        c.message("in", EXTERNAL_TRANSFER_IN, "500.00", 5, destination = A.id)
        c.message("out", EXTERNAL_TRANSFER_OUT, "500.00", 5, source = OTHER.id)
        c.statementUploads.meetLateMessages()
        val move = c.rows().single()
        assertEquals(listOf(SELF_TRANSFER, OTHER.id, A.id), listOf(move.type, move.sourceContainerId, move.destinationContainerId))
        assertEquals(listOf("raw-in", "raw-out"), c.financialTransactionRepository.listRawSmsIds(move.id).sorted())
    }

    @Test fun twoMessagesOfOneMoveThatStoodAsSpendingAndIncomeAreJoinedByTheirStatements() = fixture { c ->
        c.accountRegistryRepository.setOwnership(AccountReference(Bank(OTHER.bank), OTHER.number), OwnershipStatus.OWNED)
        c.message("out", EXTERNAL_TRANSFER_OUT, "500.00", 5, source = OTHER.id)
        c.financialTransactionRepository.saveWithoutSms(requireNotNull(c.financialTransactionRepository.getById("tx-out")).copy(
            id = com.baraa.masroof.domain.assembly.TransactionAssembler.feeCompanionId("tx-out"), type = FinancialTransactionType.FEE, amount = Money.of("1.15", Currency.SAR), linkedParsedEventIds = emptyList()))
        c.message("in", EXTERNAL_TRANSFER_IN, "500.00", 5, destination = A.id)
        val before = c.rows()
        val files = listOf(csv(A, "2026-10-05,CREDIT,500.00,حوالة واردة من ${OTHER.iban}"), csv(OTHER, "2026-10-05,DEBIT,500.00,حوالة صادرة", "2026-10-05,DEBIT,1.15,رسوم حوالة"))
        c.statementUploads.apply(c.statementUploads.preview(files))
        assertEquals("its fee stays beside it", 2, c.rows().size)
        val move = c.rows().single { it.type == SELF_TRANSFER }
        assertEquals(listOf(SELF_TRANSFER, OTHER.id, A.id), listOf(move.type, move.sourceContainerId, move.destinationContainerId))
        assertEquals(listOf("raw-in", "raw-out"), c.financialTransactionRepository.listRawSmsIds(move.id).sorted())
        assertTrue(c.statementUploads.preview(files).plan.changesNothing)
        assertEquals(0, c.statementUploads.undoLast()?.kept)
        assertEquals(before, c.rows())
        assertEquals(listOf("raw-in"), c.financialTransactionRepository.listRawSmsIds("tx-in"))
    }

    @Test fun aLatePurchaseTheStatementCallsAFeeIsAFee() = fixture { c ->
        c.upload(csv(A, "2026-10-05,DEBIT,11.50,رسوم خدمة"))
        c.message("fee", EXPENSE, "11.50", 5, source = A.id)
        c.statementUploads.meetLateMessages()
        assertEquals(FinancialTransactionType.FEE, c.rows().single().type)
    }

    @Test fun aMovementThatIsReadRightLaterTakesTheLineItMissed() = fixture { c ->
        c.message("misread", EXPENSE, "500.00", 5, source = A.id)
        c.upload(csv(A, "2026-10-05,DEBIT,50.00,SHOP شراء"))
        assertEquals(2, c.rows().size)
        c.statementUploads.meetLateMessages()
        assertEquals("it stood there and still says the same", 2, c.rows().size)
        val row = c.rows().single { it.id == "tx-misread" }
        c.financialTransactionRepository.update(row.copy(amount = Money.of("50.00", Currency.SAR)))
        c.statementUploads.meetLateMessages()
        assertEquals(listOf("50.00 SAR"), c.amounts())
    }

    @Test fun whatTheOwnerDecidedAboutALateMessageStands() = fixture { c ->
        c.upload(csv(A, "2026-10-05,CREDIT,500.00,حوالة واردة من ${OTHER.iban}"))
        c.message("said", EXTERNAL_TRANSFER_OUT, "500.40", 5, source = OTHER.id, decided = true)
        c.statementUploads.meetLateMessages()
        val said = c.rows().single { it.id == "tx-said" }
        assertEquals(listOf(EXTERNAL_TRANSFER_OUT, "500.40", null), listOf(said.type, said.amount.amount.toPlainString(), said.destinationContainerId))
        // The statement's own side stays, on its account alone and as no income.
        val other = c.rows().single { it.id != "tx-said" }
        assertEquals(listOf(SELF_TRANSFER, null, A.id), listOf(other.type, other.sourceContainerId, other.destinationContainerId))
        c.statementUploads.undoLast()
        assertEquals(listOf("tx-said"), c.rows().map { it.id })
    }

    @Test fun aTopUpThatStoodBesideTheStatementIsNoLateMessage() = fixture { c ->
        val card = CardReference(Bank(BANK), "4646")
        c.cardRegistryRepository.setOwnership(card, OwnershipStatus.OWNED)
        c.cardRegistryRepository.linkDebitToAccount(card, AccountReference(Bank(BANK), A.number))
        c.message("top", SELF_TRANSFER, "70.00", 4, source = A.id, destination = "card:$BANK:4646")
        c.message("spent", EXPENSE, "70.00", 6, source = A.id)
        c.upload(csv(A, "2026-10-04,DEBIT,70.00,تحويل", "2026-10-06,DEBIT,70.00,شراء", "2026-10-07,DEBIT,70.00,شراء"))
        val before = c.rows()
        assertEquals(4, before.size)
        assertEquals(0, c.statementUploads.meetLateMessages())
        assertEquals(before, c.rows())
    }

    @Test fun undoingTakesTheExpectedFeesWithItAndLeavesWhatTheOwnerSaidSince() = fixture { c ->
        val fee = "DEBIT,11.50,رسوم خدمة شهرية"
        c.upload(csv(A, "2026-04-10,$fee", "2026-05-10,$fee", "2026-06-10,$fee", from = "2026-04-01", to = "2026-06-30"))
        assertTrue(c.rows().any { it.categoryId == ExpectedMovements.CATEGORY })
        val added = c.rows().first { it.id.startsWith(StatementLines.ID_PREFIX) }
        c.financialTransactionRepository.update(added.copy(merchant = "He named it"))
        assertEquals(1, c.statementUploads.undoLast()?.kept)
        assertEquals(listOf("He named it"), c.rows().map { it.merchant })
        // The same statement again meets that row instead of failing on it.
        c.upload(csv(A, "2026-04-10,$fee", "2026-05-10,$fee", "2026-06-10,$fee", from = "2026-04-01", to = "2026-06-30"))
        assertEquals(3, c.rows().count { it.categoryId != ExpectedMovements.CATEGORY })
    }

    @Test fun aChargeForSomethingHeDidIsNotExpectedAndTheRealMessageReplacesAnExpectedOne() = fixture { c ->
        val now = { Instant.parse("2026-10-20T09:00:00Z") }
        val expected = ExpectedMovements(c.statementJournal, c.financialTransactionRepository, { id, at -> c.statementUploads.covers(id, at) }, now = now, zone = zone)
        c.upload(csv(A, *listOf("2026-07-10", "2026-08-10", "2026-09-10").flatMap { listOf("$it,DEBIT,0.58,رسوم تحويل محلي", "$it,DEBIT,11.50,رسوم خدمة شهرية") }.toTypedArray(), from = "2026-07-01", to = "2026-09-30"))
        expected.run()
        assertEquals(listOf("11.50"), c.rows().filter { it.categoryId == ExpectedMovements.CATEGORY }.map { it.amount.amount.toPlainString() })
        c.message("fee", FinancialTransactionType.FEE, "11.50", 11, source = A.id)
        expected.run()
        assertTrue(c.rows().none { it.categoryId == ExpectedMovements.CATEGORY })
        assertNotNull(c.financialTransactionRepository.getById("tx-fee"))
    }

    /** The example of `docs/STATEMENT_FILE.md`, with the statement of the account its transfer reached. */
    @Test fun aBankThatSendsNothingComesWithItsAccountItsTransferItsFeesAndItsInstallments() = fixture { c ->
        // Until now the app knew it from the other bank's message, which named no bank.
        val unnamed = AccountReference(Bank("BANK_OTHER"), "1234")
        c.accountRegistryRepository.setOwnership(unnamed, OwnershipStatus.OWNED)
        c.accountRegistryRepository.updateDisplayName(unnamed, "*1234")
        c.message("in", SELF_TRANSFER, "900.00", 4, source = "account:BANK_OTHER:1234", destination = A.id)
        val before = c.rows()
        val example = File("../docs/STATEMENT_FILE.md").readText().substringAfter("```\n").substringBefore("```").replace("2026-05-0", "2026-10-0").replace("2026-05-10", "2026-10-10")
        val files = listOf(PickedStatement("d360.csv") { example.toByteArray().inputStream() }, csv(A, "2026-10-04,CREDIT,900.00,حوالة واردة"))
        val preview = c.statementUploads.preview(files)
        assertTrue("${preview.refused}", preview.refused.isEmpty())
        assertEquals(4, preview.plan.installments.single().amounts.size)
        assertEquals("nothing is written by looking", before to emptyList<String>(), c.rows() to c.paymentScheduleBook.schedules().map { it.id })
        c.statementUploads.apply(preview)

        val account = AccountReference(Bank("BANK_D360"), "1234")
        assertEquals(OwnershipStatus.OWNED, c.accountRegistryRepository.resolve(account))
        assertNull("one account, not two", c.accountRegistryRepository.get(unnamed))
        assertEquals("77.00", c.accountBalanceSettingsWorkflow.opening(account)?.amount)
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT to "1000.00", FinancialTransactionType.FEE to "20.00", FinancialTransactionType.FEE to "3.00", SELF_TRANSFER to "900.00"),
            c.rows().map { it.type to it.amount.amount.setScale(2).toPlainString() }.sortedBy { it.first.name + it.second })
        val move = c.rows().single { it.type == SELF_TRANSFER }
        assertEquals("account:BANK_D360:1234" to A.id, move.sourceContainerId to move.destinationContainerId)
        // The first payment shows, with its reminder, three days before it is due.
        val due = c.paymentScheduleBook.states(java.time.LocalDate.of(2026, 6, 12)).first()
        assertEquals(listOf("2026-06-15", "350.00", "تمويل تجريبي", false), listOf(due.payment.dueDate.toString(), due.amount.amount.setScale(2).toPlainString(), due.schedule.name, due.paid))
        assertTrue(c.statementUploads.preview(files).plan.changesNothing)

        assertEquals(0, c.statementUploads.undoLast()?.kept)
        assertEquals(before, c.rows())
        assertEquals(OwnershipStatus.OWNED to "*1234", c.accountRegistryRepository.get(unnamed)?.let { it.ownership to it.displayName })
        assertNull(c.accountRegistryRepository.get(account))
        assertTrue(c.paymentScheduleBook.schedules().isEmpty())
        // Taken back, it can still be uploaded again.
        c.statementUploads.apply(c.statementUploads.preview(files))
        assertEquals(1, c.paymentScheduleBook.schedules().size)
    }

    @Test fun whatHisBanksShowNowStartsEveryFigureAndAServicesListIsWholeAndAllOfItComesBack() = fixture { c ->
        val at = Instant.parse("2026-10-20T09:00:00Z")
        fun money(value: String) = Money.of(value, Currency.SAR)
        fun order(id: String, store: String, amount: String, first: String, count: Int) = com.baraa.masroof.application.commitment.PaymentSchedule(id,
            com.baraa.masroof.application.commitment.PaymentScheduleOrigin.TAMARA, store, com.baraa.masroof.application.commitment.PaymentSchedules.monthly(java.time.LocalDate.parse(first), List(count) { money(amount) }))
        // Four payments were guessed for one that has three, and one order was cancelled in the service's own app.
        listOf(order("guess", "Guess Store.com", "75.00", "2026-10-05", 4), order("cancelled", "Gone Store", "40.00", "2026-10-10", 4), order("latin", "Latin Name", "60.01", "2026-10-12", 3)).forEach { c.paymentScheduleStore.put(it) }
        c.message("before", EXPENSE, "10.00", 5, source = A.id)
        c.message("after", EXPENSE, "7.00", 25, source = A.id)
        val orders = c.paymentScheduleBook.schedules()
        val file = PickedStatement("now.csv") { ("""
            # masroof-statement-v1
            # actualAt=2026-10-20T12:00:00
            # actualBalance=$BANK;2345;500.00
            # actualLoan=$BANK;PERSONAL;9000.10
            # loanClosed=BANK_ALINMA;PERSONAL
            # payLater=TAMARA;3
            # order=Guess Store;2;3;75.00;2026-11-05;149.99
            # order=اسمه بالعربي;2;3;60.00;2026-11-12;120.00
            # order=Told By No Message;3;10;610.00;2026-11-07;4880.00
            # actualPrepaid=BANK_ALINMA;4646;USD;22.30
            """.trimIndent() + "\n").toByteArray().inputStream() }
        val preview = c.statementUploads.preview(listOf(file))
        assertTrue("${preview.refused}", preview.refused.isEmpty() && !preview.plan.changesNothing)
        c.statementUploads.apply(preview)

        val opening = requireNotNull(c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "2345")))
        assertEquals("500.00" to at.toString(), opening.amount to opening.setAt)
        assertEquals("only what comes after that moment moves it", "493.00",
            c.dashboardService.loadCurrentOverview().accountBalances.single { it.maskedNumber == "2345" }.balance.amount.toPlainString())
        assertEquals(setOf("BANK_SAB BALANCE 9000.10", "BANK_ALINMA PAID_OFF null"), c.loanMarkStore.load().map { "${it.bankId} ${it.kind} ${it.amount}" }.toSet())
        val now = c.paymentScheduleBook.schedules().associateBy { it.name }
        assertEquals("one known by another name stays the one its messages find", setOf("Guess Store.com", "Latin Name", "Told By No Message"), now.keys)
        assertEquals("the last payment takes the halala that is left", listOf("75.00", "75.00", "74.99"), now.getValue("Guess Store.com").payments.map { it.amount.amount.toPlainString() })
        assertEquals(listOf("3" to "2026-11-07", "10" to "2027-06-07"), now.getValue("Told By No Message").payments.filter { it.markedPaidOn == null }.let { listOf(it.first(), it.last()) }.map { "${it.number}" to it.dueDate.toString() })
        assertEquals("22.30", c.statementUploads.prepaid().single().amount.amount.toPlainString())
        assertTrue(c.statementUploads.preview(listOf(file)).plan.changesNothing)

        assertEquals(0, c.statementUploads.undoLast()?.kept)
        assertEquals(orders.toSet(), c.paymentScheduleBook.schedules().toSet())
        assertNull(c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "2345")))
        assertTrue(c.loanMarkStore.load().isEmpty() && c.statementUploads.prepaid().isEmpty())
    }

    @Test fun oneZipIsReadLikeItsFilesPickedTogetherAndABrokenOneInItStopsNothing() = fixture { c ->
        val table = csv(A, "2026-10-05,DEBIT,40.00,شراء SHOP").open()!!.readBytes()
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            for ((name, bytes) in listOf("broken.pdf" to "%PDF-1.4 not really".toByteArray(), "october.csv" to table)) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(bytes); z.closeEntry() }
        }
        val zip = PickedStatement("all.zip") { out.toByteArray().inputStream() }
        val preview = c.statementUploads.preview(listOf(zip))
        assertEquals(listOf("broken.pdf"), preview.refused.map { it.name })
        c.statementUploads.apply(preview)
        assertEquals(listOf("40.00 SAR"), c.amounts())
        assertTrue(c.statementUploads.preview(listOf(zip)).plan.changesNothing)
        assertEquals(0, c.statementUploads.undoLast()?.kept)
        assertTrue(c.rows().isEmpty())
    }

    @Test fun aPurchaseMadeAfterTheStatementEndsIsNoLineOfIt() {
        val lines = csv(A, "2026-10-20,DEBIT,80.00,شراء SHOP", "2026-10-21,DEBIT,64.00,شراء SHOP", "2026-10-21,DEBIT,200.00,سحب نقدي", to = "2026-10-21")
        suspend fun next(c: AppContainer) {
            c.message("dollars", EXPENSE, "20.00", 22, source = A.id, currency = Currency.USD)
            c.message("near", EXPENSE, "64.50", 22, source = A.id)
            c.message("nowhere", FinancialTransactionType.CASH_WITHDRAWAL, "200.00", 22)
        }
        val all = listOf("20.00 USD", "200.00 SAR", "200.00 SAR", "64.00 SAR", "64.50 SAR", "80.00 SAR")
        fixture { c ->
            c.upload(lines)
            next(c)
            repeat(2) { c.statementUploads.meetLateMessages() }
            assertEquals("after the statement was applied", all, c.amounts().sorted())
        }
        fixture { c ->
            c.accountRegistryRepository.setOwnership(AccountReference(Bank(BANK), A.number), OwnershipStatus.OWNED)
            next(c)
            c.upload(lines)
            assertEquals("already here when it is applied", all, c.amounts().sorted())
        }
    }

    /** Regression: cash from his card and a financing paid out to him became income as soon as their old message was read. */
    @Test fun moneyOnlyTheStatementKnowsIsNoIncomeStaysSoWhicheverCameFirst() {
        val lines = csv(A, "2026-10-05,CREDIT,1000.00,ايداع من بطاقة ائتمان", "2026-10-07,CREDIT,5000.00,ايداع مبلغ تمويل شخصي", "2026-10-09,CREDIT,700.00,تمويل",
            "2026-10-11,CREDIT,300.00,حوالة واردة", "2026-10-13,CREDIT,450.00,حوالة واردة قسط ايجار")
        suspend fun messages(c: AppContainer) {
            c.message("cash", EXTERNAL_TRANSFER_IN, "1000.00", 5, destination = A.id)
            c.message("paid-out", EXTERNAL_TRANSFER_IN, "5000.00", 7, destination = A.id, from = "شركة إمكان للتمويل")
            // Someone who sends him money for his financing: his message names the sender, and it is income (D-010).
            c.message("person", EXTERNAL_TRANSFER_IN, "700.00", 9, destination = A.id, from = "شخص غيره للتجربة")
            c.message("plain", EXTERNAL_TRANSFER_IN, "300.00", 11, destination = A.id)
            // However short the name, and whatever word stands in his line.
            c.message("rent", EXTERNAL_TRANSFER_IN, "450.00", 13, destination = A.id, from = "سعد علي")
        }
        val told = listOf("tx-cash" to SELF_TRANSFER, "tx-paid-out" to FinancialTransactionType.ADJUSTMENT, "tx-person" to EXTERNAL_TRANSFER_IN, "tx-plain" to EXTERNAL_TRANSFER_IN, "tx-rent" to EXTERNAL_TRANSFER_IN)
        suspend fun check(c: AppContainer, order: String) {
            assertEquals(order, told, c.rows().map { it.id to it.type })
            assertEquals(order, StatementPlanner.FUNDED_CATEGORY, c.rows().single { it.id == "tx-paid-out" }.categoryId)
            c.statementUploads.undoLast()
            assertEquals("$order, taken back", told.map { it.first to EXTERNAL_TRANSFER_IN }, c.rows().map { it.id to it.type })
        }
        fixture { c -> c.upload(lines); messages(c); repeat(2) { c.statementUploads.meetLateMessages() }; check(c, "the statement first") }
        fixture { c -> messages(c); c.upload(lines); check(c, "the messages first") }
    }

    /** Regression: a purchase of the night before a statement's first day stood beside the line that printed it. */
    @Test fun aPurchaseOfTheNightBeforeTheStatementStartsIsItsFirstLine() {
        val lines = csv(A, "2026-10-06,DEBIT,45.50,شراء SHOP", "2026-10-08,DEBIT,64.00,شراء SHOP", from = "2026-10-06")
        suspend fun messages(c: AppContainer) {
            c.message("night", EXPENSE, "45.50", 5, source = A.id)
            // Long before it: a movement of an earlier statement.
            c.message("earlier", EXPENSE, "64.00", 1, source = A.id)
        }
        val all = listOf("45.50 SAR", "64.00 SAR", "64.00 SAR")
        fixture { c -> c.upload(lines); messages(c); repeat(2) { c.statementUploads.meetLateMessages() }; assertEquals("the statement first", all, c.amounts().sorted()) }
        fixture { c -> messages(c); c.upload(lines); assertEquals("the messages first", all, c.amounts().sorted()) }
    }

    @Test fun anOrderAndAPaymentAfterTheListWasReadStayAsTheyAre() = fixture { c ->
        fun order(id: String, store: String, first: String) = com.baraa.masroof.application.commitment.PaymentSchedule(id, com.baraa.masroof.application.commitment.PaymentScheduleOrigin.TAMARA, store,
            com.baraa.masroof.application.commitment.PaymentSchedules.monthly(java.time.LocalDate.parse(first), List(3) { Money.of("75.00", Currency.SAR) }))
        listOf(order("listed", "Listed Store", "2026-09-25"), order("over", "Over Store", "2026-09-10"), order("after", "Bought After", "2026-10-22")).forEach { c.paymentScheduleStore.put(it) }
        c.paymentScheduleBook.markPaid("listed", 2, java.time.LocalDate.parse("2026-10-24"))
        val before = c.paymentScheduleBook.schedules().toSet()
        c.upload(figures("2026-10-20T12:00:00", "payLater=TAMARA;1", "order=Listed Store;2;3;75.00;2026-10-25;150.00"))
        assertEquals(setOf("listed", "after"), c.paymentScheduleBook.schedules().map { it.id }.toSet())
        assertEquals(java.time.LocalDate.parse("2026-10-24"), c.paymentScheduleBook.schedules().single { it.id == "listed" }.payments[1].markedPaidOn)
        assertEquals(before.single { it.id == "after" }, c.paymentScheduleBook.schedules().single { it.id == "after" })
        c.statementUploads.undoLast()
        assertEquals(before, c.paymentScheduleBook.schedules().toSet())
    }

    @Test fun figuresThatCannotBeTrustedAreRefusedWhole() = fixture { c ->
        val ahead = java.time.LocalDateTime.now(zone).plusHours(2).withNano(0).withSecond(1).toString()
        val refused = listOf(figures(ahead, "actualBalance=$BANK;2345;500.00"), figures("2026-10-20T12:00:00", "payLater=TAMARA;2", "order=Listed Store;2;3;75.00;2026-10-25;150.00"),
            figures("2026-10-20T12:00:00", "actualLoan=$BANK;PERSONEL;9000.00"), figures("2026-10-20T12:00:00", "loanClosed=$BANK;PERSONEL"))
        for (file in refused) c.statementUploads.preview(listOf(file)).let { assertTrue(it.refused.size == 1 && it.plan.changesNothing) }
    }

    @Test fun oldFiguresTakeThePlaceOfNoneThatAreNewer() = fixture { c ->
        c.upload(figures("2026-10-25T12:00:00", "actualBalance=$BANK;2345;500.00", "actualLoan=$BANK;PERSONAL;9000.00"))
        val opening = c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "2345"))
        val marks = c.loanMarkStore.load()
        c.upload(figures("2026-10-20T12:00:00", "actualBalance=$BANK;2345;700.00", "actualBalance=$BANK;6789;30.00", "actualLoan=$BANK;PERSONAL;9900.00"))
        assertEquals(opening, c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "2345")))
        assertEquals("30.00", c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "6789"))?.amount)
        assertEquals(marks, c.loanMarkStore.load())
        // Two at once: the newer one holds, and the other is named instead of being half taken.
        val both = c.statementUploads.preview(listOf(figures("2026-10-27T12:00:00", "actualBalance=$BANK;2345;450.00"), figures("2026-10-26T12:00:00", "actualBalance=$BANK;2345;460.00")))
        assertEquals(1, both.refused.size)
        assertEquals("450.00", both.plan.actuals?.balances?.values?.single()?.toPlainString())
    }

    @Test fun aSecondUploadTakenBackLeavesWhatTheFirstSaidOfALoan() = fixture { c ->
        c.upload(figures("2026-10-20T12:00:00", "actualLoan=$BANK;PERSONAL;9000.00"))
        val marks = c.loanMarkStore.load()
        c.upload(figures("2026-10-20T12:00:00", "actualLoan=$BANK;PERSONAL;9000.00", "actualBalance=$BANK;2345;500.00"))
        c.statementUploads.undoLast()
        assertEquals(marks, c.loanMarkStore.load())
    }

    @Test fun whatHeSpendsAfterTheReadingComesOffOnceAndALineOfTheSameDayIsAlreadyInIt() = fixture { c ->
        suspend fun balance() = c.dashboardService.loadCurrentOverview().accountBalances.single { it.maskedNumber == "2345" }.balance.amount.toPlainString()
        c.accountRegistryRepository.setOwnership(AccountReference(Bank(BANK), A.number), OwnershipStatus.OWNED)
        c.message("before-apply", EXPENSE, "25.00", 21, source = A.id)
        val files = listOf(csv(A, "2026-10-20,DEBIT,40.00,شراء SHOP", to = "2026-10-20"), figures("2026-10-20T10:00:00", "actualBalance=$BANK;2345;500.00"))
        c.statementUploads.apply(c.statementUploads.preview(files))
        assertEquals("475.00", balance())
        c.message("after-apply", EXPENSE, "5.00", 22, source = A.id)
        c.statementUploads.meetLateMessages()
        assertEquals("470.00", balance())
        // The next statement prints both of them: nothing comes off again.
        c.upload(csv(A, "2026-10-20,DEBIT,40.00,شراء SHOP", "2026-10-21,DEBIT,25.00,شراء SHOP", "2026-10-22,DEBIT,5.00,شراء SHOP"))
        assertEquals("470.00", balance())
        assertEquals(listOf("25.00 SAR", "40.00 SAR", "5.00 SAR"), c.amounts().sorted())
    }

    private fun figures(at: String, vararg lines: String) =
        PickedStatement("figures.csv") { (listOf("masroof-statement-v1", "actualAt=$at") + lines).joinToString("\n", postfix = "\n") { "# $it" }.toByteArray().inputStream() }

    @Test fun anAccountAddedByHandTakesOverTheOneKnownByItsDigitsOnly() = fixture { c ->
        val unnamed = AccountReference(Bank("BANK_OTHER"), "1234")
        c.accountRegistryRepository.setOwnership(unnamed, OwnershipStatus.OWNED)
        c.message("in", SELF_TRANSFER, "900.00", 9, source = "account:BANK_OTHER:1234", destination = A.id)
        c.settingsRegistryWorkflow.addAccount("BANK_D360", "1234", null)
        assertNull(c.accountRegistryRepository.get(unnamed))
        assertEquals("account:BANK_D360:1234", c.rows().single().sourceContainerId)
    }

    private class Own(val number: String, val bank: String) { val id = "account:$bank:$number"; val iban = "SA0005" + "0".repeat(14) + number }

    private suspend fun AppContainer.upload(file: PickedStatement) = statementUploads.apply(statementUploads.preview(listOf(file)).also { assertTrue("${it.refused}", it.refused.isEmpty()) })

    private suspend fun AppContainer.rows(): List<FinancialTransaction> = financialTransactionRepository.listAll().sortedBy { it.id }

    private suspend fun AppContainer.amounts() = rows().map { it.amount.amount.setScale(2).toPlainString() + " " + it.amount.currency }

    private suspend fun AppContainer.message(id: String, type: FinancialTransactionType, amount: String, day: Int, source: String? = null, destination: String? = null,
        currency: Currency = Currency.SAR, rate: String? = null, decided: Boolean = false, from: String? = null) {
        val at = Instant.parse("2026-10-%02dT09:00:00Z".format(day))
        rawSmsRepository.insertIfAbsent(RawSms("raw-$id", "SAB", "invented $id", at, "raw-$id", SmsBodyHasher.sha256Hex("invented $id")))
        parsedEventRepository.save(ParsedEvent("event-$id", "raw-$id", Bank((source ?: destination)?.split(':')?.get(1) ?: BANK), MessageFamily.PURCHASE,
            if (type == EXTERNAL_TRANSFER_IN) MoneyDirection.INCOMING else MoneyDirection.OUTGOING, Money.of(amount, currency), null, null, null, null, "Shop", null, at, null,
            Confidence(1.0), ParseStatus.SUCCESS), ParsedEventDetails())
        financialTransactionRepository.save(FinancialTransaction("tx-$id", type, Money.of(amount, currency), at, source, destination, "Shop", from, null, listOf("event-$id"),
            rate?.let(::BigDecimal), rate?.let { ExchangeRateSource.entries.first() }, zone.id), listOf("raw-$id"))
        if (decided) userCorrectionRepository.save(UserCorrection("said-$id", "raw-$id", null, null, null, "He said", at))
    }

    private fun csv(account: Own, vararg rows: String, from: String = "2026-10-01", to: String = "2026-10-31"): PickedStatement {
        val body = rows.joinToString("\n") { row -> row.split(',').let { (date, side, amount, text) -> "${account.bank},${account.number},$date,$side,$amount,SAR,$text" } }
        return PickedStatement("statement.csv") { "# masroof-statement-v1\n# periodStart=$from\n# periodEnd=$to\nbankId,accountMasked,bookedAt,direction,amount,currency,description\n$body\n".toByteArray().inputStream() }
    }

    private fun fixture(block: suspend (AppContainer) -> Unit) = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val storage = "late-${UUID.randomUUID()}"
        val zoneBefore = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        val container = AppContainer(TestStorageContext(host, storage), smsDataSourceOverride = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = emptySequence()
        })
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host, Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = false
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(60_000) { container.awaitStartupMaintenance() })
            for (own in listOf(A, B, OTHER)) container.accountRegistryRepository.setOwnership(AccountReference(Bank(own.bank), own.number), OwnershipStatus.OWNED)
            assertNull(container.statementUploads.last())
            block(container)
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            File(host.filesDir, storage).deleteRecursively()
            TimeZone.setDefault(zoneBefore)
        }
    }

    private companion object {
        const val BANK = "BANK_SAB"
        /** Two of his accounts at one bank, and one at another. */
        val A = Own("2345", BANK)
        val B = Own("6789", BANK)
        val OTHER = Own("5432", "BANK_ALINMA")
    }
}
