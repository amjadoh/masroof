package com.baraa.masroof.application.statement

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.dashboard.AccountOpeningBalance
import com.baraa.masroof.application.dashboard.AccountOpeningBalanceStore
import com.baraa.masroof.application.maintenance.StartupMaintenanceOutcome
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.data.statement.StatementJournalStore
import com.baraa.masroof.data.statement.StoredUpload
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import com.baraa.masroof.domain.statement.StatementParseResult
import com.baraa.masroof.domain.statement.StatementRejection
import com.baraa.masroof.sms.datasource.InboxRow
import com.baraa.masroof.sms.datasource.SmsDataSource
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/** Uploading, applying and taking back statements through the real [AppContainer]. Every message, account and amount is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StatementUploadsTest {
    private val zone = ZoneId.of("Asia/Riyadh")

    /** Regression: a salary from an employer whose name reads like a biller's was written as money returned. */
    @Test fun aSalaryAnOlderVersionWroteAsMoneyReturnedBecomesIncomeAndTheUploadStillTakesItBack() = fixture { c ->
        account(c)
        settle(c)
        val before = rows(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,9100.00,وزارة الاختبار PAYROLL ايداع رواتب", closing = "9100.00"))))
        val salary = rows(c).single { it.amount.amount.toPlainString() == "9100.00" }
        assertEquals(FinancialTransactionType.INCOME, salary.type)
        // As the older version left it, in the ledger and in the journal.
        c.financialTransactionRepository.update(salary.copy(type = FinancialTransactionType.REFUND))
        c.statementJournal.update { log -> log.copy(uploads = log.uploads.map { upload -> upload.copy(added = upload.added.map { it.copy(type = "REFUND") }) }) }
        assertEquals(1, c.statementUploads.correctKinds())
        assertEquals(salary, rows(c).single { it.id == salary.id })
        assertEquals(0, c.statementUploads.correctKinds())
        assertEquals(0, c.statementUploads.undoLast()!!.kept)
        assertEquals(before, rows(c))
    }

    @Test fun cashFromHisCardAnOlderVersionWroteAsIncomeIsHisOwnMoneyAndTheUploadStillTakesItBack() = fixture { c ->
        account(c)
        settle(c)
        val before = rows(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,4500.00,ايداع من بطاقة ائتمان", closing = "4500.00"))))
        val cash = rows(c).single { it !in before }
        assertEquals(FinancialTransactionType.SELF_TRANSFER, cash.type)
        c.financialTransactionRepository.update(cash.copy(type = FinancialTransactionType.INCOME))
        c.statementJournal.update { log -> log.copy(uploads = log.uploads.map { upload -> upload.copy(added = upload.added.map { it.copy(type = "INCOME") }) }) }
        assertEquals(1, c.statementUploads.correctKinds())
        assertEquals(cash, rows(c).single { it.id == cash.id })
        // One he gave another type himself stays his.
        c.financialTransactionRepository.update(cash.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN))
        assertEquals(0, c.statementUploads.correctKinds())
        c.financialTransactionRepository.update(cash)
        assertEquals(0, c.statementUploads.undoLast()!!.kept)
        assertEquals(before, rows(c))
    }

    @Test fun aFinancingAnOlderVersionWroteAsIncomeIsTheFinancingItselfAndTheUploadStillTakesItBack() = fixture { c ->
        account(c)
        settle(c)
        val before = rows(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,7000.00,INWARD TRANSFER EMKAN FINANCE", "2026-10-06,CREDIT,9000.00,TRANSFER EMKAN FINANCE PAYROLL",
            closing = "16000.00"))))
        val (financing, salary) = rows(c).filter { it !in before }.sortedBy { it.amount.amount }
        assertEquals(listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.INCOME), listOf(financing.type, salary.type))
        // As the older version left it: a transfer from someone.
        val older = financing.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN, categoryId = null, merchant = null, counterparty = financing.merchant)
        c.financialTransactionRepository.update(older)
        c.statementJournal.update { log -> log.copy(uploads = log.uploads.map { upload -> upload.copy(added = upload.added.map {
            if (it.id == older.id) com.baraa.masroof.data.statement.StoredMovement.of(older) else it }) }) }
        assertEquals(1, c.statementUploads.correctKinds())
        assertEquals(FinancialTransactionType.ADJUSTMENT to com.baraa.masroof.domain.rules.FinanceCompanyPolicy.FUNDED, rows(c).single { it.id == older.id }.let { it.type to it.categoryId })
        assertEquals(salary, rows(c).single { it.id == salary.id })
        assertEquals(0, c.statementUploads.correctKinds())
        assertEquals(0, c.statementUploads.undoLast()!!.kept)
        assertEquals(before, rows(c))
    }

    /** Regression: he went back from an update's corrections, and the next version made the same ones again. Only what is new since then is corrected. */
    @Test fun aCorrectionHeWentBackFromIsNotMadeAgainByALaterVersion() = fixture { c ->
        account(c)
        settle(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,7000.00,INWARD TRANSFER EMKAN FINANCE", "2026-10-06,CREDIT,9100.00,وزارة الاختبار PAYROLL ايداع رواتب",
            closing = "16100.00"))))
        val (financing, salary) = rows(c).filter { it.linkedParsedEventIds.isEmpty() }.sortedBy { it.amount.amount }
        val older = listOf(financing.copy(type = FinancialTransactionType.EXTERNAL_TRANSFER_IN, categoryId = null, merchant = null, counterparty = financing.merchant), salary.copy(type = FinancialTransactionType.REFUND))
        older.forEach { c.financialTransactionRepository.update(it) }
        c.statementJournal.update { log -> log.copy(uploads = log.uploads.map { upload -> upload.copy(added = upload.added.map { added ->
            older.firstOrNull { it.id == added.id }?.let(com.baraa.masroof.data.statement.StoredMovement::of) ?: added }) }) }
        suspend fun types(wentBack: Int): List<FinancialTransactionType> {
            c.applicationContext.getSharedPreferences("auto_review", Context.MODE_PRIVATE).edit().putInt("update_went_back", wentBack).commit()
            c.autoReviewWorkflow.runPass()
            return older.map { row -> c.financialTransactionRepository.getById(row.id)!!.type }
        }
        assertEquals("from this version", listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.REFUND), types(3))
        assertEquals("from the one before the financings", listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.REFUND), types(2))
        assertEquals("never", listOf(FinancialTransactionType.ADJUSTMENT, FinancialTransactionType.INCOME), types(0))
    }

    /** Regression: an upload that a stop had cut was finished first, so the ledger kept for going back was not the one before the update. */
    @Test fun theLedgerIsKeptBeforeAnUploadThatWasCutIsFinished() {
        val storage = "statements-${UUID.randomUUID()}"
        val prepared = com.baraa.masroof.data.statement.StoredUpload.STATE_PREPARED
        fixture(storage, keep = true) { c ->
            account(c)
            c.onboardingPreferencesRepository.setOnboardingCompleted(true)
            c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,250.00,INWARD TRANSFER OTHER PERSON", closing = "250.00"))))
            c.statementJournal.update { log -> log.copy(uploads = log.uploads.map { it.copy(state = prepared) }) }
        }
        fixture(storage, automatic = true) { c ->
            withTimeout(60_000) { while (c.statementJournal.load().uploads.any { it.state == prepared } || c.statementJournal.load().uploads.isEmpty()) kotlinx.coroutines.delay(50) }
            val kept = c.ledgerCopies.listFiles().orEmpty().single { it.name.startsWith("u") }
            assertTrue(File(kept, "journal.json").readText().contains("\"$prepared\""))
        }
    }

    /** Regression: money back that only sounded like a salary was made income. */
    @Test fun moneyReturnedStaysMoneyReturnedWhenTheSalariesAreCorrected() = fixture { c ->
        account(c)
        settle(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,250.00,استرجاع راتب", "2026-10-06,CREDIT,90.00,شراء عبر نقاط بيع مراتب الاختبار", closing = "340.00"))))
        val before = rows(c)
        assertEquals(setOf(FinancialTransactionType.REFUND), before.map { it.type }.toSet())
        assertEquals(0, c.statementUploads.correctKinds())
        assertEquals(before, rows(c))
    }

    @Test fun applyingMakesEveryLineMatchAndUndoPutsBackExactlyWhatWas() = fixture { c ->
        account(c)
        c.send(transferIn("300.00", 5), "2026-10-05T09:00:00Z")
        c.send(transferIn("70.00", 6), "2026-10-06T09:00:00Z")
        settle(c)
        val before = rows(c)
        assertEquals(2, before.size)
        val file = csv("2026-10-05,CREDIT,300.00,حوالة واردة", "2026-10-06,CREDIT,70.40,حوالة واردة", "2026-10-09,DEBIT,25.00,رسوم خدمة", closing = "345.40")
        val preview = c.statementUploads.preview(listOf(file))
        assertEquals(1 to 1, preview.plan.added.size to preview.plan.corrected.size)
        assertEquals("nothing is written by looking", before, rows(c))

        c.statementUploads.apply(preview)
        settle(c)
        assertEquals(3, rows(c).size)
        assertEquals(listOf("25.00", "300.00", "70.40"), rows(c).map { it.amount.amount.setScale(2).toPlainString() }.sorted())
        assertEquals("345.40", balance(c))
        // Reading and matching everything again keeps what the bank's statement said.
        c.refreshReviewQueue()
        assertEquals(1, rows(c).count { it.amount.amount.compareTo("70.40".toBigDecimal()) == 0 })
        assertTrue(c.statementUploads.preview(listOf(file)).plan.changesNothing)

        assertNotNull(c.statementUploads.undoLast())
        settle(c)
        assertEquals(before, rows(c))
        assertNull(balance(c))
        assertNull(c.statementUploads.last())
        assertNull(c.statementUploads.undoLast())
    }

    @Test fun theSameFileTwiceInOnePickAndAnOverlappingOneCountOnce() = fixture { c ->
        account(c)
        val october = csv("2026-10-05,DEBIT,10.00,شراء", "2026-10-20,DEBIT,20.00,شراء")
        val late = csv("2026-10-20,DEBIT,20.00,شراء", "2026-10-28,DEBIT,30.00,شراء", from = "2026-10-15", to = "2026-11-10")
        c.statementUploads.apply(c.statementUploads.preview(listOf(october, october, late)))
        assertEquals(3, rows(c).size)
        c.statementUploads.apply(c.statementUploads.preview(listOf(late)))
        assertEquals(3, rows(c).size)
    }

    @Test fun aMessageThatComesAfterTheStatementTakesItsLine() = fixture { c ->
        account(c)
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,300.00,حوالة واردة", "2026-10-06,CREDIT,300.00,حوالة واردة"))))
        assertEquals(2, rows(c).size)
        val late = c.send(transferIn("300.00", 5), "2026-10-05T09:00:00Z")
        settle(c)
        assertEquals(2, rows(c).size)
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(late))
        // One of another amount in the same days was on no line: it is not hidden.
        c.send(transferIn("44.00", 7), "2026-10-07T09:00:00Z")
        settle(c)
        assertEquals(3, rows(c).size)
        // Taking the statement back leaves the two messages' own movements.
        assertNotNull(c.statementUploads.undoLast())
        settle(c)
        assertEquals(listOf("300.00", "44.00"), rows(c).map { it.amount.amount.setScale(2).toPlainString() }.sorted())
    }

    @Test fun aMovementNearTwoLinesIsOneOfThemAndNotAThird() = fixture { c ->
        account(c)
        val stood = c.send(transferIn("55.40", 5), "2026-10-05T09:00:00Z")
        settle(c)
        // Two lines near its amount: it is one of them, for every movement of these days has a line, and only the other is added.
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,55.00,حوالة واردة", "2026-10-05,CREDIT,55.80,حوالة واردة"))))
        assertEquals(2, rows(c).size)
        settle(c)
        assertEquals(listOf("55.00", "55.80"), rows(c).map { it.amount.amount.setScale(2).toPlainString() }.sorted())
        assertNotNull(c.financialTransactionRepository.findByRawSmsId(stood))
    }

    @Test fun whatTheOwnerIgnoredStaysIgnored() = fixture { c ->
        account(c)
        val ignored = c.send(transferIn("80.00", 5), "2026-10-05T09:00:00Z")
        settle(c)
        val row = requireNotNull(c.financialTransactionRepository.findByRawSmsId(ignored))
        assertEquals(com.baraa.masroof.application.transaction.IgnoreResult.Success, c.transactionIgnoreService.ignore(row.id))
        val plan = c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,CREDIT,80.00,حوالة واردة"))))
        assertEquals(1, plan.leftByOwner.size)
        assertTrue(rows(c).isEmpty())
    }

    @Test fun whenTheAppStopsInTheMiddleNothingIsHalfDone() = fixture { c ->
        account(c)
        val file = csv("2026-10-05,DEBIT,10.00,شراء", "2026-10-06,DEBIT,20.00,شراء", closing = "70.00")
        // The ledger write fails on its last step: nothing of it stays, and there is nothing to take back.
        val failing = uploads(c, inTransaction = { work -> c.withDatabaseTransaction { work(); error("stopped") } })
        assertTrue(runCatching { failing.first.apply(failing.first.preview(listOf(file))) }.isFailure)
        assertTrue(rows(c).isEmpty())
        assertNull(failing.first.last())

        // The ledger was written and the app stopped before the rest: the next start finishes it.
        val stopped = uploads(c, openings = object : AccountOpeningBalanceStore by openings() { override fun save(balance: AccountOpeningBalance) = error("stopped") })
        assertTrue(runCatching { stopped.first.apply(stopped.first.preview(listOf(file))) }.isFailure)
        assertEquals(2, rows(c).size)
        assertEquals(StoredUpload.STATE_PREPARED, stopped.second.load().uploads.single().state)
        val next = uploads(c, journal = stopped.second)
        next.first.recover()
        assertNotNull(next.first.last())
        assertTrue(next.first.preview(listOf(file)).plan.changesNothing)
        assertNotNull(next.first.undoLast())
        assertTrue(rows(c).isEmpty())

        // It stopped before the ledger was touched: the next start forgets it.
        val untouched = uploads(c)
        untouched.second.update { log -> log.copy(uploads = listOf(StoredUpload("x", 0, StoredUpload.STATE_PREPARED, emptyList(), emptyMap(),
            added = listOf(com.baraa.masroof.data.statement.StoredMovement("gone", "EXPENSE", "1.00", "SAR", 0))))) }
        untouched.first.recover()
        assertTrue(untouched.second.load().uploads.isEmpty())
    }

    @Test fun anUndoStoppedInTheMiddleIsFinishedAtTheNextStart() = fixture { c ->
        account(c)
        val balances = openings()
        val (first, journal) = uploads(c, openings = balances)
        first.apply(first.preview(listOf(csv("2026-10-05,DEBIT,10.00,شراء", closing = "70.00"))))
        assertEquals(1, balances.load().size)
        val stopped = uploads(c, journal = journal, openings = object : AccountOpeningBalanceStore by balances { override fun remove(bankId: String, maskedNumber: String) = error("stopped") }).first
        assertTrue(runCatching { stopped.undoLast() }.isFailure)
        assertTrue("the ledger went back already", rows(c).isEmpty())
        assertTrue(stopped.unfinished())
        uploads(c, journal = journal, openings = balances).first.recover()
        assertTrue(balances.load().isEmpty() && journal.load().uploads.isEmpty())
        // One whose ledger could not be put back is still applied, and can be taken back later.
        val again = uploads(c, openings = balances)
        again.first.apply(again.first.preview(listOf(csv("2026-10-05,DEBIT,10.00,شراء", closing = "70.00"))))
        val failing = uploads(c, journal = again.second, openings = balances, inTransaction = { error("stopped") }).first
        assertTrue(runCatching { failing.undoLast() }.isFailure)
        assertEquals(StoredUpload.STATE_APPLIED, again.second.load().uploads.single().state)
        assertNotNull(again.first.undoLast())
    }

    @Test fun anotherAppHandsOverAPdfAndNothingElse() = fixture { c ->
        val table = csv("2026-10-05,DEBIT,10.00,شراء").open()!!.readBytes()
        val figures = "# masroof-statement-v1\n# actualAt=2026-10-20T12:00:00\n# actualBalance=BANK_SAB;2345;1.00\n".toByteArray()
        val zip = java.io.ByteArrayOutputStream().also { out -> java.util.zip.ZipOutputStream(out).use { it.putNextEntry(java.util.zip.ZipEntry("t.csv")); it.write(figures) } }.toByteArray()
        fun shared(bytes: ByteArray) = PickedStatement({ "statement.pdf" }, shared = true) { bytes.inputStream() }
        for (bytes in listOf(table, figures, zip, ByteArray(0))) c.statementUploads.preview(listOf(shared(bytes))).let { preview ->
            assertEquals(StatementRejection.SHARED_NOT_PDF, preview.refused.single().reason)
            assertTrue(preview.plan.changesNothing)
        }
        // A PDF is read as ever, and says itself what is wrong with it.
        assertTrue(c.statementUploads.preview(listOf(shared("%PDF-1.4".toByteArray()))).refused.single().reason != StatementRejection.SHARED_NOT_PDF)
    }

    @Test fun everythingAFileOfFiguresChangesIsInThePlanBeforeItIsApplied() = fixture { c ->
        fun order(id: String, store: String) = com.baraa.masroof.application.commitment.PaymentSchedule(id, com.baraa.masroof.application.commitment.PaymentScheduleOrigin.TAMARA, store,
            com.baraa.masroof.application.commitment.PaymentSchedules.monthly(LocalDate.of(2026, 9, 25), List(3) { com.baraa.masroof.core.money.Money.of("75.00", com.baraa.masroof.core.money.Currency.SAR) }))
        listOf(order("listed", "Listed Store"), order("over", "Over Store")).forEach { c.paymentScheduleStore.put(it) }
        val text = listOf("masroof-statement-v1", "actualAt=2026-10-20T12:00:00", "actualBalance=BANK_D360;1234;0.00", "loanClosed=BANK_STC;PERSONAL", "payLater=TAMARA;2",
            "order=Listed Store;2;3;75.00;2026-10-25;149.99", "order=Never Told;1;2;60.00;2026-11-01;120.00").joinToString("\n", postfix = "\n") { "# $it" }
        val plan = c.statementUploads.preview(listOf(PickedStatement("f.csv") { text.toByteArray().inputStream() })).plan
        assertEquals(setOf("Over Store OVER 225.00", "Listed Store CHANGED 149.99", "Never Told NEW 120.00"), plan.orders.map { "${it.store} ${it.change} ${it.remaining.amount.toPlainString()}" }.toSet())
        assertEquals("1234", plan.newlyOwned.single().accountMasked)
        assertEquals(1, plan.actuals?.closedLoans?.size)
        assertEquals("nothing of it is written yet", 2, c.paymentScheduleBook.schedules().size)
    }

    @Test fun anAccountTheAppNeverMetIsAddedWithItsStatementAndOneHeSaidIsSomeoneElsesIsNot() = fixture { c ->
        val rajhi = QualifiedAccount(Bank("BANK_ALRAJHI"), "2222")
        var heading = "كشف حساب\nاسم العميل فهد سالم الاختبار"
        val reader = StatementFileReader { stream, own ->
            stream.close()
            if (rajhi in own) StatementParseResult.Accepted(com.baraa.masroof.domain.statement.ParsedBankStatement(1,
                com.baraa.masroof.domain.statement.StatementCoverage(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)), listOf(rajhi), emptyList(), emptyList(),
                com.baraa.masroof.domain.statement.StatementProof("5.00".toBigDecimal(), "5.00".toBigDecimal())))
            else StatementParseResult.Rejected(StatementRejection.UNOWNED_ACCOUNT, rajhi, heading)
        }
        val named = PlannerFactsSource { from -> c.statementFacts.load(from).copy(ownerNames = setOf("فهد سالم الاختبار")) }
        val (uploads) = uploads(c, reader = reader, facts = named)
        val file = PickedStatement("x.pdf") { byteArrayOf(1).inputStream() }
        // His child's statement names him too, after the child's own name.
        heading = "كشف حساب\nاسم العميل يوسف فهد سالم الاختبار"
        assertTrue(uploads.preview(listOf(file)).plan.accounts.isEmpty())
        heading = "كشف حساب\nاسم العميل فهد سالم الاختبار"
        val preview = uploads.preview(listOf(file))
        assertTrue(preview.plan.accounts.single().isNew)
        assertEquals(OwnershipStatus.UNKNOWN, c.accountRegistryRepository.resolve(AccountReference(rajhi.bank, "2222")))
        uploads.apply(preview)
        assertEquals(OwnershipStatus.OWNED, c.accountRegistryRepository.resolve(AccountReference(rajhi.bank, "2222")))
        assertNotNull(uploads.undoLast())
        c.accountRegistryRepository.setOwnership(AccountReference(rajhi.bank, "2222"), OwnershipStatus.EXTERNAL)
        val refused = uploads.preview(listOf(file))
        assertTrue(refused.plan.accounts.isEmpty())
        assertEquals(rajhi, refused.refused.single().named)
    }

    @Test fun aStatementWhoseAccountTheUploadedTableGivesABalanceForIsHisWhateverItsOrder() = fixture { c ->
        val rajhi = QualifiedAccount(Bank("BANK_ALRAJHI"), "2222")
        val october = com.baraa.masroof.domain.statement.StatementCoverage(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))
        val reader = StatementFileReader { stream, own ->
            when {
                stream.use { it.read() } == 2 -> StatementParseResult.Accepted(com.baraa.masroof.domain.statement.ParsedBankStatement(1, october, emptyList(), emptyList(), emptyList(),
                    actuals = com.baraa.masroof.domain.statement.StatementActuals(Instant.parse("2026-10-20T09:00:00Z"), mapOf(rajhi to "8.00".toBigDecimal()))))
                rajhi in own -> StatementParseResult.Accepted(com.baraa.masroof.domain.statement.ParsedBankStatement(1, october, listOf(rajhi), emptyList(), emptyList(),
                    com.baraa.masroof.domain.statement.StatementProof("5.00".toBigDecimal(), "5.00".toBigDecimal())))
                else -> StatementParseResult.Rejected(StatementRejection.UNOWNED_ACCOUNT, rajhi, "a heading with no name the app knows")
            }
        }
        val (uploads) = uploads(c, reader = reader)
        val statement = PickedStatement("a.pdf") { byteArrayOf(1).inputStream() }
        assertEquals(rajhi, uploads.preview(listOf(statement)).refused.single().named)
        val both = uploads.preview(listOf(statement, PickedStatement("b.csv") { byteArrayOf(2).inputStream() }))
        assertTrue("${both.refused}", both.refused.isEmpty() && both.plan.accounts.single().isNew)
        c.accountRegistryRepository.setOwnership(AccountReference(rajhi.bank, "2222"), OwnershipStatus.EXTERNAL)
        val after = uploads.preview(listOf(statement, PickedStatement("b.csv") { byteArrayOf(2).inputStream() }))
        assertEquals("what he said about the account stands", 1, after.refused.size)
        assertTrue(after.plan.changesNothing)
    }

    @Test fun aMonthlyFeeWithNoMessageIsExpectedAfterThreeMonthsAndTheNextStatementSettlesIt() = fixture { c ->
        account(c)
        val fee = "DEBIT,11.50,رسوم خدمة شهرية"
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-07-10,$fee", "2026-08-10,$fee", from = "2026-07-01", to = "2026-08-31"))))
        val expected = ExpectedMovements(journalOf(c), c.financialTransactionRepository, { id, at -> c.statementUploads.covers(id, at) }, now = { Instant.parse("2026-10-20T09:00:00Z") }, zone = zone)
        assertEquals("two months prove nothing", 0, expected.run())
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-09-10,$fee", from = "2026-09-01", to = "2026-09-30"))))
        // The app itself brought them up to today already; as of the twentieth only October's is due.
        expected.run()
        assertEquals(0, expected.run())
        val written = rows(c).single { it.categoryId == ExpectedMovements.CATEGORY }
        assertEquals(LocalDate.of(2026, 10, 10), written.occurredAt.atZone(zone).toLocalDate())
        // October came without it: the expected row goes away with October's statement.
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-03,DEBIT,9.00,شراء", from = "2026-10-01", to = "2026-10-31"))))
        expected.run()
        assertTrue(rows(c).none { it.categoryId == ExpectedMovements.CATEGORY })
        assertEquals(0, expected.run())
    }

    @Test fun anAccountIsAskedForItsStatementOnlyWhenItsBankWroteAnotherBalance() = fixture { c ->
        account(c)
        val number = AccountReference(Bank(BANK), "2345")
        val store = openings().apply { save(AccountOpeningBalanceStore.of(BANK, "2345", SignedMoneyAmount("100.00".toBigDecimal(), Currency.SAR), Instant.parse("2026-10-01T00:00:00Z"), zone)) }
        c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,DEBIT,30.00,شراء"))))
        suspend fun find(said: String?) = BalanceDrift(store, { account -> said?.takeIf { account == number }?.let {
            com.baraa.masroof.application.settings.StatedAccountBalance(SignedMoneyAmount(it.toBigDecimal(), Currency.SAR), Instant.parse("2026-10-08T09:00:00Z")) } },
            c.financialTransactionRepository, { emptyMap() }, zone).find()
        assertTrue(find("70.00").isEmpty())
        assertTrue("a bank that writes no balance is never asked about", find(null).isEmpty())
        assertEquals("50.00", find("20.00").single().difference.setScale(2).toPlainString())
    }

    @Test fun aFormatTheAppCouldNotReadIsLearnedFromTheOneLineItIsAboutAndNeverFromAnUnsureOne() = fixture { c ->
        account(c)
        val learning = StatementFormatLearning(c.messagePatternsWorkflow, c.reviewRepository, c.rawSmsRepository, zone)
        suspend fun learn(vararg rows: String) = learning.learn(c.statementUploads.preview(listOf(csv(*rows))).plan.lines)
        suspend fun taught() = c.messagePatternsWorkflow.load().banks.single { it.bankId == BANK }.currentPatterns.count { it.roleProfile == null }
        val before = taught()
        c.send(unknown("61.35"), "2026-10-05T09:00:00Z")
        assertEquals("another line of the same amount makes it unsure", 0, learn("2026-10-05,DEBIT,61.35,رسوم خدمة", "2026-10-06,DEBIT,61.35,رسوم خدمة"))
        assertEquals("a line far from the message says nothing about it", 0, learn("2026-10-15,DEBIT,61.35,رسوم خدمة"))
        assertEquals(before, taught())
        assertEquals(1, learn("2026-10-05,DEBIT,61.35,رسوم خدمة"))
        assertEquals(before + 1, taught())
        assertEquals("once is enough", 0, learn("2026-10-05,DEBIT,61.35,رسوم خدمة"))
    }

    @Test
    fun aLearnedFormatReadsItsMessageIntoTheLineItCameFromAndARefusedOneTeachesNothing() = fixture { c ->
        account(c)
        c.accountRegistryRepository.setOwnership(AccountReference(Bank(BANK), "9999"), OwnershipStatus.OWNED)
        c.send(unknown("61.35"), "2026-10-05T09:00:00Z")
        val plan = c.statementUploads.apply(c.statementUploads.preview(listOf(csv("2026-10-05,DEBIT,61.35,رسوم خدمة"))))
        c.learnFromStatement(plan)
        c.refreshReviewQueue()
        settle(c)
        repeat(2) { c.statementUploads.meetLateMessages() }
        assertEquals(listOf("61.35"), rows(c).map { it.amount.amount.setScale(2).toPlainString() })
        val learning = StatementFormatLearning(c.messagePatternsWorkflow, c.reviewRepository, c.rawSmsRepository, zone)
        c.send("إشعار مرفوض جديد\nالقيمة: 72.10 SAR\nالجهة: خدمة تجريبية\nفي: 2026-10-07 12:00:00", "2026-10-07T09:00:00Z")
        assertEquals(0, learning.learn(c.statementUploads.preview(listOf(csv("2026-10-07,DEBIT,72.10,رسوم خدمة"))).plan.lines))
    }

    @Test
    fun theFailureTellsWhetherAnythingWasSaved() = fixture { c ->
        account(c)
        kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.Dispatchers.Unconfined)
        try {
            suspend fun failure(uploads: StatementUploads): com.baraa.masroof.presentation.statement.StatementFailure? {
                val model = com.baraa.masroof.presentation.statement.StatementUploadViewModel(uploads, zone = zone)
                fun step() = model.uiState.value.step
                model.read(listOf(csv("2026-10-05,DEBIT,10.00,شراء", closing = "90.00")))
                withTimeout(30_000) { while (step() == com.baraa.masroof.presentation.statement.StatementUploadStep.READING) kotlinx.coroutines.delay(20) }
                model.apply()
                withTimeout(30_000) { while (step() == com.baraa.masroof.presentation.statement.StatementUploadStep.APPLYING) kotlinx.coroutines.delay(20) }
                return model.uiState.value.failed
            }
            assertEquals(com.baraa.masroof.presentation.statement.StatementFailure.NOTHING_CHANGED, failure(uploads(c, inTransaction = { error("full") }).first))
            assertTrue(rows(c).isEmpty())
            val half = uploads(c, openings = object : AccountOpeningBalanceStore by openings() { override fun save(balance: AccountOpeningBalance) = error("stopped") })
            assertEquals(com.baraa.masroof.presentation.statement.StatementFailure.SAVED, failure(half.first))
            assertEquals(1, rows(c).size)
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun aFileThatHangsOrFillsTheMemoryIsLostAloneAndHoldsNothing() = fixture { c ->
        account(c)
        val (uploads) = uploads(c, timeout = 300)
        val good = csv("2026-10-05,DEBIT,10.00,شراء")
        val stuck = java.util.concurrent.CountDownLatch(1)
        val files = listOf(PickedStatement("bomb.pdf") { throw OutOfMemoryError("invented") }, PickedStatement("deep.pdf") { throw StackOverflowError() },
            PickedStatement("broken.pdf") { error("invented") }, PickedStatement("stuck.pdf") { stuck.await(); null }, PickedStatement({ stuck.await(); "" }) { null }, good)
        val preview = uploads.preview(files)
        assertEquals(5, preview.refused.size)
        assertEquals(1, preview.plan.added.size)
        stuck.countDown()
    }

    @Test
    fun leavingThePageInTheMiddleFinishesTheUploadAndAnErrorAfterTheSaveIsNoFailure() = fixture { c ->
        account(c)
        val saving = kotlinx.coroutines.CompletableDeferred<Unit>()
        val leave = kotlinx.coroutines.CompletableDeferred<Unit>()
        val (uploads, journal) = uploads(c, inTransaction = { work -> c.withDatabaseTransaction { work() }; saving.complete(Unit); leave.await(); error("the page is gone") })
        val preview = uploads.preview(listOf(csv("2026-10-05,DEBIT,10.00,شراء")))
        kotlinx.coroutines.coroutineScope {
            val page = launch { uploads.apply(preview) }
            saving.await()
            page.cancel()
            leave.complete(Unit)
            page.join()
        }
        assertEquals(1, rows(c).size)
        assertEquals(StoredUpload.STATE_APPLIED, journal.load().uploads.single().state)
        assertNotNull(uploads.last())
    }

    @Test
    fun anAccountHeSaidSinceIsSomeoneElsesStaysSoWhenTheStatementIsTakenBack() = fixture { c ->
        val number = AccountReference(Bank("BANK_ALRAJHI"), "2222")
        val journal = StatementJournalStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "journal-${UUID.randomUUID()}.json"))
        journal.update { it.copy(uploads = listOf(StoredUpload("x", 0, StoredUpload.STATE_APPLIED, emptyList(), emptyMap(), newAccounts = mapOf("BANK_ALRAJHI:2222" to null)))) }
        c.accountRegistryRepository.setOwnership(number, OwnershipStatus.EXTERNAL)
        assertNotNull(uploads(c, journal = journal).first.undoLast())
        assertEquals(OwnershipStatus.EXTERNAL, c.accountRegistryRepository.resolve(number))
    }

    @Test
    fun anUploadHoldsItsMessagesFromTheMomentItIsWrittenDown() = fixture { c ->
        val (uploads, journal) = uploads(c)
        val row = com.baraa.masroof.data.statement.StoredMovement("t", "EXPENSE", "1.00", "SAR", 0)
        journal.update { it.copy(uploads = listOf(StoredUpload("x", 0, StoredUpload.STATE_PREPARED, emptyList(), emptyMap(),
            corrected = listOf(com.baraa.masroof.data.statement.StoredCorrection(row, row.copy(amount = "2.00"), listOf("raw")))))) }
        assertTrue(uploads.holds("raw"))
        // It was never written: a start drops it, and one whose only step was to take rows off looks whether they are gone.
        c.financialTransactionRepository.saveWithoutSms(row.toDomain())
        journal.update { it.copy(uploads = listOf(StoredUpload("y", 0, StoredUpload.STATE_PREPARED, emptyList(), emptyMap(), replaced = listOf(row)))) }
        uploads.recover()
        assertTrue(journal.load().uploads.isEmpty())
    }

    @Test
    fun aCardIsLinkedWithTheStatementThatPrintsItAndUnlinkedWhenItIsTakenBack() = fixture { c ->
        account(c)
        c.accountRegistryRepository.setOwnership(AccountReference(Bank(BANK), "9999"), com.baraa.masroof.domain.model.OwnershipStatus.OWNED)
        val card = com.baraa.masroof.domain.model.CardReference(Bank(BANK), "4545")
        c.cardRegistryRepository.setOwnership(card, com.baraa.masroof.domain.model.OwnershipStatus.OWNED)
        listOf("11.00" to 3, "12.00" to 6, "13.00" to 9).forEach { (amount, day) ->
            c.financialTransactionRepository.saveWithoutSms(FinancialTransaction("card-$day", FinancialTransactionType.EXPENSE,
                com.baraa.masroof.core.money.Money.of(amount, com.baraa.masroof.core.money.Currency.SAR), Instant.parse("2026-10-%02dT09:00:00Z".format(day)),
                "card:$BANK:4545", null, "Shop", null, null, emptyList(), occurredAtZone = zone.id))
        }
        val before = rows(c)
        val registered = c.cardRegistryRepository.get(card)
        val (uploads, _) = uploads(c)
        val plan = uploads.apply(uploads.preview(listOf(csv("2026-10-03,DEBIT,11.00,POS", "2026-10-06,DEBIT,12.00,POS", "2026-10-09,DEBIT,13.00,POS"))))
        assertTrue(plan.added.isEmpty())
        assertEquals("2345", c.cardRegistryRepository.get(card)?.linkedAccount?.maskedNumber)
        assertNotNull(uploads.undoLast())
        assertEquals(before, rows(c))
        assertEquals(null, c.cardRegistryRepository.get(card)?.linkedAccount)
        assertEquals(registered?.cardType to registered?.cardNetwork, c.cardRegistryRepository.get(card)?.let { it.cardType to it.cardNetwork })
    }

    @Test
    fun aTopUpOfAPrepaidCardIsTheAccountsOwnLine() = fixture { c ->
        account(c)
        val card = com.baraa.masroof.domain.model.CardReference(Bank(BANK), "4646")
        c.cardRegistryRepository.setOwnership(card, com.baraa.masroof.domain.model.OwnershipStatus.OWNED)
        c.cardRegistryRepository.updateCardType(card, com.baraa.masroof.domain.model.CardType.PREPAID)
        c.financialTransactionRepository.saveWithoutSms(FinancialTransaction("top-up", FinancialTransactionType.SELF_TRANSFER,
            com.baraa.masroof.core.money.Money.of("70.00", com.baraa.masroof.core.money.Currency.SAR), Instant.parse("2026-10-04T09:00:00Z"),
            "account:$BANK:2345", "card:$BANK:4646", null, null, null, emptyList(), occurredAtZone = zone.id))
        val before = rows(c)
        val (uploads, _) = uploads(c)
        assertTrue(uploads.apply(uploads.preview(listOf(csv("2026-10-04,DEBIT,70.00,تحويل")))).added.isEmpty())
        assertEquals(before, rows(c))
    }

    private fun unknown(amount: String) = "إشعار اختباري جديد\nالقيمة: $amount SAR\nالجهة: خدمة تجريبية\nفي: 2026-10-05 12:00:00"

    private fun uploads(c: AppContainer, reader: StatementFileReader? = null, openings: AccountOpeningBalanceStore = openings(),
        journal: StatementJournalStore = StatementJournalStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "journal-${UUID.randomUUID()}.json")),
        inTransaction: suspend (suspend () -> Unit) -> Unit = { work -> c.withDatabaseTransaction { work() } }, facts: PlannerFactsSource = c.statementFacts,
        timeout: Long = 60_000): Pair<StatementUploads, StatementJournalStore> =
        StatementUploads(reader ?: com.baraa.masroof.data.statement.StatementFiles({ _, _ -> error("no PDF here") }, com.baraa.masroof.data.statement.CanonicalCsvStatementParser()),
            facts, c.accountRegistryRepository, c.cardRegistryRepository, c.financialTransactionRepository, openings, journal, inTransaction, zone = zone, fileTimeoutMillis = timeout) to journal

    private fun journalOf(c: AppContainer) = c.statementJournal

    private fun openings() = object : AccountOpeningBalanceStore {
        private val all = linkedMapOf<String, AccountOpeningBalance>()
        override fun load() = all.values.toList()
        override fun save(balance: AccountOpeningBalance) { all[balance.key] = balance }
        override fun remove(bankId: String, maskedNumber: String) { all.remove("$bankId:$maskedNumber") }
    }

    private suspend fun rows(c: AppContainer): List<FinancialTransaction> = c.financialTransactionRepository.listAll().sortedBy { it.id }

    private fun balance(c: AppContainer): String? = c.accountBalanceSettingsWorkflow.opening(AccountReference(Bank(BANK), "2345"))?.amount

    private suspend fun account(c: AppContainer) {
        val account = c.messagePatternsWorkflow.confirmPatternAccount(BANK, "2345")
        c.messagePatternsWorkflow.configureBankAccount(c.messagePatternsWorkflow.load().generation, BANK, account.id, "SAR", personalLoan = false)
    }

    private fun transferIn(amount: String, day: Int) = "إيداع حوالة واردة (سريع)\nمن: فلان بن فلان الاختبار\nالبنك الأهلي السعودي\nإلى: 2345\nآيبان: 7777\nمبلغ: SAR $amount\nفي: 2026-10-%02d 12:00:00".format(day)

    private suspend fun AppContainer.send(body: String, at: String): String {
        val raw = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, "SAB", body, Instant.parse(at)))
        processRawSmsUseCase.ingest(raw, logOutcome = false)
        return raw.id
    }

    private suspend fun settle(c: AppContainer) { repeat(3) { if (!c.autoReviewWorkflow.runPass().changed) return } }

    private fun csv(vararg rows: String, from: String = "2026-10-01", to: String = "2026-10-31", closing: String? = null): PickedStatement {
        val header = "bankId,accountMasked,bookedAt,direction,amount,currency,description" + if (closing == null) "" else ",closingBalance,closingBalanceCurrency"
        val body = rows.joinToString("\n") { row ->
            val (date, side, amount, text) = row.split(',')
            "$BANK,2345,$date,$side,$amount,SAR,$text" + if (closing == null) "" else ",$closing,SAR"
        }
        return PickedStatement("statement.csv") { "# masroof-statement-v1\n# periodStart=$from\n# periodEnd=$to\n$header\n$body\n".toByteArray().inputStream() }
    }

    private fun fixture(storage: String = "statements-${UUID.randomUUID()}", automatic: Boolean = false, keep: Boolean = false, block: suspend (AppContainer) -> Unit) = runBlocking<Unit> {
        val host = ApplicationProvider.getApplicationContext<Context>()
        val zoneBefore = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        val container = AppContainer(TestStorageContext(host, storage), smsDataSourceOverride = object : SmsDataSource {
            override fun queryInbox(receivedAfter: Instant?): Sequence<InboxRow> = emptySequence()
        })
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(host,
                Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(container.workerFactory).build())
            container.autoReviewEnabled = automatic
            container.runStartupMaintenance()
            assertEquals(StartupMaintenanceOutcome.READY, withTimeout(Duration.ofSeconds(60).toMillis()) { container.awaitStartupMaintenance() })
            block(container)
        } finally {
            runCatching { container.close() }
            runCatching { WorkManagerTestInitHelper.closeWorkDatabase() }
            if (!keep) File(host.filesDir, storage).deleteRecursively()
            TimeZone.setDefault(zoneBefore)
        }
    }

    private companion object { const val BANK = "BANK_SAB" }
}
