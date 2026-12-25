package com.baraa.masroof.application.review.auto

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.patterns.PatternApprovalStatus
import com.baraa.masroof.application.patterns.PatternStillAsksReason
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.model.ReviewStatus
import com.baraa.masroof.sms.hash.SmsBodyHasher
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** End to end through the real container. Every message, name, account and amount here is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AutoReviewWorkflowTest {
    private val notice = "تحديث بيانات\nتم تحديث رقم جوالك بنجاح"
    private val smallMove = "تحويل مبلغ\nالمبلغ: 120 SAR\nالى: حساب تجريبي"
    private val largeMove = "تحويل مبلغ\nالمبلغ: 7500 SAR\nالى: حساب تجريبي"
    private val stcOut = "Internal outward transfer\nAmount:54SR\nTo:B PERSON\nAcc:234\nAt:12/10/26 18:06"

    @Test fun aDoubtfulMovementStopsCountingOnceAnotherMessageOfTheSameOperationIsPosted() = runBlocking {
        fixture { c ->
            c.processRawSmsUseCase.ingest(sms("small", SNB, smallMove))
            c.processRawSmsUseCase.ingest(sms("large", SNB, largeMove))
            c.autoReviewWorkflow.runPass()
            assertEquals(2, c.autoReviewWorkflow.standing().size)
            // The same 120 a few minutes later, posted from a message that was read completely.
            val sar = com.baraa.masroof.core.money.Currency.SAR
            fun posted(id: String, amount: String, at: String) = com.baraa.masroof.domain.model.FinancialTransaction(
                id = id, type = com.baraa.masroof.domain.model.FinancialTransactionType.EXTERNAL_TRANSFER_OUT,
                amount = com.baraa.masroof.core.money.Money.of(amount, sar), occurredAt = Instant.parse(at),
                sourceContainerId = "account:BANK_SNB:1234", destinationContainerId = null, merchant = null, counterparty = null,
                categoryId = null, linkedParsedEventIds = emptyList())
            c.financialTransactionRepository.saveWithoutSms(posted("t-same", "120", "2026-10-15T10:04:00Z"))
            // Another day's 7500 is another operation: the large one still counts.
            c.financialTransactionRepository.saveWithoutSms(posted("t-other", "7500", "2026-10-17T10:00:00Z"))
            // The same 7500 in the same minutes on another bank's account is the other side of a move, not this message.
            c.financialTransactionRepository.saveWithoutSms(posted("t-bank", "7500", "2026-10-15T10:02:00Z").copy(sourceContainerId = "account:BANK_BARQ:1234"))
            assertEquals(listOf("7500.00"), c.autoReviewWorkflow.standing().map { it.amount.amount.setScale(2).toPlainString() })
            assertEquals(com.baraa.masroof.core.money.Money.of("7500", sar), c.autoReviewWorkflow.needsYou().doubtfulAmount)
        }
    }

    /** Regression: money given back that could not be read was income, and a card repayment was spending, and an older line in the log stayed so. */
    @Test fun aDoubtfulReturnAndACardRepaymentAreCountedAsWhatTheyAre() = runBlocking {
        fixture { c ->
            c.processRawSmsUseCase.ingest(sms("back", SNB, "استرجاع عملية انترنت\nالمبلغ: 45 SAR\nلدى: متجر تجريبي"))
            c.processRawSmsUseCase.ingest(sms("repaid", SNB, "سداد مستحقات البطاقة الائتمانية\nالمبلغ: 900 SAR"))
            c.autoReviewWorkflow.runPass()
            suspend fun read() = c.autoReviewWorkflow.standing().associate { it.amount.amount.toInt() to listOf(it.incoming, it.returned, it.ownMove) }
            val right = mapOf(45 to listOf(true, true, false), 900 to listOf(false, false, true))
            assertEquals(right, read())
            // What an older version wrote is put right by the next pass.
            c.autoDecisionStore.update { log -> log.copy(records = log.records.map { it.copy(returned = false, ownMove = false) }) }
            assertEquals(listOf(true, false, false), read()[45])
            c.autoReviewWorkflow.runPass()
            assertEquals(right, read())
        }
    }

    /** Regression: with one account at the bank, what a credit card there bought was taken out of that account as well. */
    @Test fun aDoubtfulPurchaseOnACreditCardIsSpendingAndLeavesTheAccountAsItIs() = runBlocking {
        fixture { c ->
            val sar = com.baraa.masroof.core.money.Currency.SAR
            fun money(value: String) = com.baraa.masroof.core.money.Money.of(value, sar)
            val snb = com.baraa.masroof.domain.model.Bank("BANK_SNB")
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(snb, "1234"))
            c.accountOpeningBalanceStore.save(com.baraa.masroof.application.dashboard.AccountOpeningBalance("BANK_SNB", "1234", "1000.00", "SAR", "2026-10-01"))
            suspend fun glance() = com.baraa.masroof.application.dashboard.MoneyAtAGlance.from(c.dashboardService.loadOverview(
                com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(java.time.LocalDate.parse("2026-10-15"))), java.time.LocalDate.parse("2026-10-16"))
            // One the message calls a credit card, and one that says nothing.
            c.processRawSmsUseCase.ingest(sms("credit", SNB, "عملية انترنت\nبطاقة ائتمانية\nالمبلغ: 120 SAR\nلدى: متجر تجريبي"))
            c.processRawSmsUseCase.ingest(sms("plain", SNB, "عملية انترنت\nالمبلغ: 60 SAR\nلدى: متجر اخر"))
            c.autoReviewWorkflow.runPass()
            assertEquals(mapOf("120" to true, "60" to false), c.autoReviewWorkflow.standing().associate { it.amount.amount.stripTrailingZeros().toPlainString() to it.offAccount })
            assertEquals(money("180"), glance().month!!.outflow)
            assertEquals(money("940"), glance().cashTotal)

            // The second names a card the owner then says is a credit card: the line written before is put right.
            val card = com.baraa.masroof.domain.model.CardReference(snb, "0000")
            val plain = c.parsedEventRepository.findByRawSmsId("plain")!!
            c.parsedEventRepository.save(plain.event.copy(cardRef = card), plain.details)
            c.autoReviewWorkflow.runPass()
            assertEquals(money("940"), glance().cashTotal)
            c.cardRegistryRepository.observe(card, "plain")
            c.cardRegistryRepository.setOwnership(card, com.baraa.masroof.domain.model.OwnershipStatus.OWNED)
            c.cardRegistryRepository.configure(card, com.baraa.masroof.domain.model.CardConfiguration(com.baraa.masroof.domain.model.CardNetwork.VISA,
                com.baraa.masroof.domain.model.CardType.CREDIT, com.baraa.masroof.domain.model.CardRole.STANDALONE))
            c.autoReviewWorkflow.runPass()
            assertEquals(money("180"), glance().month!!.outflow)
            assertEquals(money("1000"), glance().cashTotal)

            // The message names the account it left: that account paid, whatever card an advert under it offers.
            c.processRawSmsUseCase.ingest(sms("advert", SNB, "عملية انترنت\nمن حساب 1234\nالمبلغ: 40 SAR\nلدى: متجر ثالث\nبطاقة ائتمانية بدون رسوم سنوية"))
            val advert = c.parsedEventRepository.findByRawSmsId("advert")!!
            c.parsedEventRepository.save(advert.event.copy(sourceAccountRef = com.baraa.masroof.domain.model.AccountReference(snb, "1234")), advert.details)
            c.autoReviewWorkflow.runPass()
            assertEquals(money("220"), glance().month!!.outflow)
            assertEquals(money("960"), glance().cashTotal)
        }
    }

    /** What an old message could not say no longer matters once the bank's own balance came after it; anything later still does. */
    @Test fun anOldDoubtBeforeAKnownBalanceIsOnlyInTheLogAndOneThatMovesTheBalanceNowStillCounts() = runBlocking {
        fixture { c ->
            val snb = com.baraa.masroof.domain.model.AccountReference(com.baraa.masroof.domain.model.Bank("BANK_SNB"), "1234")
            c.onboardingOwnershipWorkflow.confirmAccountOwned(snb)
            c.processRawSmsUseCase.ingest(sms("large", SNB, largeMove))
            c.autoReviewWorkflow.runPass()
            assertEquals(1, c.autoReviewWorkflow.standing().size)
            fun known(day: String) = c.accountOpeningBalanceStore.save(com.baraa.masroof.application.dashboard.AccountOpeningBalance("BANK_SNB", "1234", "500.00", "SAR", day))
            known("2026-10-01")
            assertEquals("it moves the balance he sees", 1, c.autoReviewWorkflow.standing().size)
            known("2026-10-20")
            assertTrue(c.autoReviewWorkflow.standing().isEmpty())
            assertEquals(null, c.autoReviewWorkflow.needsYou().doubtfulAmount)
            // Kept with its reason, not forgotten.
            assertEquals(QuietReason.LARGE_UNREADABLE, c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.MESSAGE_QUIETED }.quietReason)
        }
    }

    @Test fun nothingAsksAndEverythingStaysInTheQueue() = runBlocking {
        fixture { c ->
            c.processRawSmsUseCase.ingest(sms("notice", SNB, notice))
            c.processRawSmsUseCase.ingest(sms("small", SNB, smallMove))
            c.processRawSmsUseCase.ingest(sms("large", SNB, largeMove))
            assertEquals(3, c.reviewRepository.listRequired().size)

            val report = c.autoReviewWorkflow.runPass()
            assertEquals(3, report.quietedMessages)
            // Nothing was resolved, posted or deleted: the full queue still holds all three.
            assertEquals(3, c.reviewRepository.listRequired().size)
            assertTrue(c.financialTransactionRepository.listAll().isEmpty())
            // What the user sees: no queue at all; the large movement is a doubtful mark in the log.
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            assertEquals(2, c.autoReviewWorkflow.needsYou().doubtful)
            // Both movements are counted with their amounts (120 + 7500), on the day their message arrived.
            assertEquals(com.baraa.masroof.core.money.Money.of("7620", com.baraa.masroof.core.money.Currency.SAR),
                c.autoReviewWorkflow.needsYou().doubtfulAmount)
            val standing = c.autoReviewWorkflow.standing()
            assertEquals(setOf("120.00", "7500.00"), standing.map { it.amount.amount.setScale(2).toPlainString() }.toSet())
            assertTrue(standing.all { !it.incoming && it.occurredAt == Instant.parse("2026-10-15T10:00:00Z") })
            val overview = c.dashboardService.loadOverview(com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(java.time.LocalDate.parse("2026-10-15")))
            assertEquals(2, overview.doubtfulMovements.size)
            val glance = com.baraa.masroof.application.dashboard.MoneyAtAGlance.from(overview, java.time.LocalDate.parse("2026-10-16"))
            assertEquals(com.baraa.masroof.core.money.Money.of("7620", com.baraa.masroof.core.money.Currency.SAR), glance.month!!.outflow)
            assertEquals(com.baraa.masroof.core.money.Money.of("7620", com.baraa.masroof.core.money.Currency.SAR), glance.doubtfulReading)
            assertEquals(0, c.notificationCenterMetricsWorkflow.requiredReviewCount())
            assertTrue(c.reviewWorkflowService.listRequiredReviews().isEmpty())
            val log = c.autoReviewWorkflow.decisions()
            assertEquals(setOf(QuietReason.NO_AMOUNT, QuietReason.SMALL_UNREADABLE, QuietReason.LARGE_UNREADABLE),
                log.mapNotNull { it.quietReason }.toSet())
            assertEquals(setOf(QuietReason.SMALL_UNREADABLE, QuietReason.LARGE_UNREADABLE), log.filter { it.doubtful }.mapNotNull { it.quietReason }.toSet())

            // A second pass decides nothing new.
            assertEquals(0, c.autoReviewWorkflow.runPass().quietedMessages)

            // Undo brings the message back and it is never set aside again.
            val small = log.single { it.quietReason == QuietReason.SMALL_UNREADABLE }
            assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(small.id))
            assertEquals(AutoUndoResult.ALREADY_UNDONE, c.autoReviewWorkflow.undo(small.id))
            // The large movement has the same structure, so the undo brings it back as well.
            assertEquals(2, c.autoReviewWorkflow.needsYou().total)
            assertEquals(0, c.autoReviewWorkflow.needsYou().doubtful)
            // Back with the user: no longer counted.
            assertTrue(c.autoReviewWorkflow.standing().isEmpty())
            assertEquals(null, c.autoReviewWorkflow.needsYou().doubtfulAmount)
            assertEquals(0, c.autoReviewWorkflow.runPass().quietedMessages)
            assertEquals(2, c.autoReviewWorkflow.needsYou().total)
            // A sibling with the same structure also keeps asking after that undo.
            c.processRawSmsUseCase.ingest(sms("small-2", SNB, smallMove.replace("120", "95")))
            assertEquals(0, c.autoReviewWorkflow.runPass().quietedMessages)
        }
    }

    @Test fun aStructureBecomesARuleOnlyAfterTwoMatchingAnswers() = runBlocking {
        fixture { c ->
            c.processRawSmsUseCase.ingest(sms("first", SNB, largeMove))
            c.autoReviewWorkflow.runPass()
            c.reviewWorkflowService.resolveAsNonFinancial(c.reviewRepository.findByRawSmsId("first")!!.id)
            // One answer is not a rule yet: the next one is still only doubtful.
            c.processRawSmsUseCase.ingest(sms("second", SNB, largeMove.replace("7500", "8100")))
            assertEquals(1, c.autoReviewWorkflow.runPass().quietedMessages)
            assertEquals(QuietReason.LARGE_UNREADABLE, c.autoReviewWorkflow.decisions().first().quietReason)
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            // The second matching answer makes it one.
            c.reviewWorkflowService.resolveAsNonFinancial(c.reviewRepository.findByRawSmsId("second")!!.id)
            c.processRawSmsUseCase.ingest(sms("third", SNB, largeMove.replace("7500", "6300")))
            assertEquals(1, c.autoReviewWorkflow.runPass().quietedMessages)
            val rule = c.autoReviewWorkflow.decisions().first()
            assertEquals(QuietReason.YOU_IGNORED_SIMILAR, rule.quietReason)
            assertFalse(rule.doubtful)
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            // Undo cancels the rule: the message comes back and the next sibling shows too.
            assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(rule.id))
            c.processRawSmsUseCase.ingest(sms("fourth", SNB, largeMove.replace("7500", "6900")))
            assertEquals(0, c.autoReviewWorkflow.runPass().quietedMessages)
            assertEquals(2, c.autoReviewWorkflow.needsYou().total)
        }
    }

    @Test fun knownFormatIsApprovedOnceWithTheOnlyAccountAndUndoStopsIt() = runBlocking {
        fixture { c ->
            val w = c.messagePatternsWorkflow
            w.confirmPatternAccount(STC, "7788")
            c.processRawSmsUseCase.ingest(sms("stc-1", "STC Bank", stcOut))
            assertEquals(PatternApprovalStatus.PREVIEW_ONLY, status(c, "stc-internal-out"))

            val report = c.autoReviewWorkflow.runPass()
            assertEquals(c.autoReviewWorkflow.needsYou().patterns.toString(), 2, report.approvedPatterns)
            assertEquals(PatternApprovalStatus.APPROVED, status(c, "stc-internal-out"))
            // Two decisions, each undone by itself: the bank's one account, and this format.
            val approved = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.PATTERN_APPROVED && it.patternLabel != null }
            assertEquals("7788", approved.accountLast4)
            assertEquals(ParseStatus.SUCCESS, c.parsedEventRepository.findByRawSmsId("stc-1")!!.event.parseStatus)
            val posted = c.financialTransactionRepository.listAll()
            assertTrue("one message posts at most once", posted.size <= 1)

            // Passes are idempotent: no second approval, no second posting.
            assertEquals(0, c.autoReviewWorkflow.runPass().approvedPatterns)
            assertEquals(posted.size, c.financialTransactionRepository.listAll().size)

            // A new message of the same format reads by itself.
            c.processRawSmsUseCase.ingest(sms("stc-2", "STC Bank", stcOut.replace("54SR", "61SR").replace("12/10/26", "13/10/26")))
            assertEquals(ParseStatus.SUCCESS, c.parsedEventRepository.findByRawSmsId("stc-2")!!.event.parseStatus)

            assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(approved.id))
            assertEquals(PatternApprovalStatus.PREVIEW_ONLY, status(c, "stc-internal-out"))
            c.processRawSmsUseCase.ingest(sms("stc-3", "STC Bank", stcOut.replace("54SR", "5400SR").replace("12/10/26", "14/10/26")))
            assertEquals(0, c.autoReviewWorkflow.runPass().approvedPatterns)
            assertEquals(PatternApprovalStatus.PREVIEW_ONLY, status(c, "stc-internal-out"))
            assertEquals(PatternStillAsksReason.BLOCKED_BY_YOU,
                c.autoReviewWorkflow.needsYou().patterns.single { it.patternId == "stc-internal-out" }.reason)
        }
    }

    @Test fun twoOwnedAccountsMeanTheFormatStillAsksForTheAccount() = runBlocking {
        fixture { c ->
            val w = c.messagePatternsWorkflow
            w.confirmPatternAccount(STC, "7788")
            w.confirmPatternAccount(STC, "9900")
            // A small one too: it must not be set aside while its format still needs the account answer.
            c.processRawSmsUseCase.ingest(sms("stc-big", "STC Bank", stcOut.replace("54SR", "5400SR")))
            c.processRawSmsUseCase.ingest(sms("stc-small", "STC Bank", stcOut.replace("54SR", "35SR").replace("18:06", "19:10")))
            assertEquals(0, c.autoReviewWorkflow.runPass().approvedPatterns)
            assertEquals(PatternApprovalStatus.PREVIEW_ONLY, status(c, "stc-internal-out"))
            val asks = c.autoReviewWorkflow.needsYou()
            assertEquals(PatternStillAsksReason.ACCOUNT_CHOICE, asks.patterns.single().reason)
            // The format question covers its messages: one question, not two, and nothing set aside behind it.
            assertEquals(1, asks.total)
            assertEquals(2, asks.patterns.single().waiting)
            assertTrue(c.autoReviewWorkflow.decisions().none { it.kind == AutoDecisionKind.MESSAGE_QUIETED })
            assertTrue(c.financialTransactionRepository.listAll().isEmpty())
            val review = c.reviewRepository.findByRawSmsId("stc-big")
            assertNotNull(review)
            assertEquals(ReviewStatus.REQUIRED, review!!.status)
            assertFalse(c.autoReviewWorkflow.decisions().any { it.kind == AutoDecisionKind.PATTERN_APPROVED })
        }
    }

    /**
     * With the bank's one account set up (its currency confirmed), a format whose amount has no currency word and one
     * that names the user's own account by its last digits are approved by themselves. Digits of another account ask.
     */
    @Test fun aSetUpAccountApprovesFormatsWithoutACurrencyWordOrNamingItsOwnDigits() = runBlocking {
        fixture { c ->
            val w = c.messagePatternsWorkflow
            val account = w.confirmPatternAccount(STC, "7123")
            w.configureBankAccount(w.load().generation, STC, account.id, "SAR", personalLoan = false)
            c.processRawSmsUseCase.ingest(sms("qattah", "STC Bank", "دفع قطة\nمبلغ:25.50 ر.س\nإلى:فلان الاختبار\nفي:12/10/26 18:06"))
            c.processRawSmsUseCase.ingest(sms("sarie", "STC Bank",
                "حوالة صادرة (سريع)\n150.00 ر.س\nإلى فلان الاختبار\nإلى البنك الأهلي السعودي \nحساب *123\nرسوم 0.58 ر.س\n15/05/26 09:32\nمرجع *AB12"))
            c.autoReviewWorkflow.runPass()
            assertEquals(why(c, "stc-qattah-ar"), PatternApprovalStatus.APPROVED, status(c, "stc-qattah-ar"))
            assertEquals(why(c, "stc-sarie-out-ar", "source_account"), PatternApprovalStatus.APPROVED, status(c, "stc-sarie-out-ar"))
            for (id in listOf("qattah", "sarie")) {
                val tx = c.financialTransactionRepository.findByRawSmsId(id)
                assertNotNull(id, tx)
                assertEquals(id, "account:BANK_STC:7123", tx!!.sourceContainerId)
            }
        }
    }

    /**
     * Regression: he owned one account at the bank but never opened the screen that says the bank's short messages are
     * about it, so every message that names no account stayed doubtful for good. One account is no choice to wait for.
     */
    @Test fun theOnlyAccountOfABankReceivesItsMessagesWithoutTheOwnerSettingItUpAndUndoStopsIt() = runBlocking {
        fixture { c ->
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(com.baraa.masroof.domain.model.Bank("BANK_EMIRATES_NBD"), "1234"))
            c.processRawSmsUseCase.ingest(sms("out", "EmiratesNBD", "حوالة صادرة\nمن: XX1234\nمبلغ: 90.00 SAR"))
            assertNull(c.financialTransactionRepository.findByRawSmsId("out"))
            c.autoReviewWorkflow.runPass()
            assertEquals("account:BANK_EMIRATES_NBD:1234", c.financialTransactionRepository.findByRawSmsId("out")?.sourceContainerId)
            assertEquals(0, c.autoReviewWorkflow.standing().size)
            assertEquals(0, c.autoReviewWorkflow.needsYou().total)
            // Written once, undone once, and never made again by itself.
            val made = c.autoReviewWorkflow.decisions().single { it.kind == AutoDecisionKind.PATTERN_APPROVED }
            assertEquals("1234", made.accountLast4)
            c.autoReviewWorkflow.runPass()
            assertEquals(1, c.autoReviewWorkflow.decisions().count { it.kind == AutoDecisionKind.PATTERN_APPROVED })
            assertEquals(AutoUndoResult.UNDONE, c.autoReviewWorkflow.undo(made.id))
            c.autoReviewWorkflow.runPass()
            assertEquals(1, c.autoReviewWorkflow.decisions().count { it.kind == AutoDecisionKind.PATTERN_APPROVED })
        }
    }

    @Test fun aSecondAccountThatAppearsLaterStopsTheLinkMadeWhenThereWasOnlyOne() = runBlocking {
        fixture { c ->
            val bank = com.baraa.masroof.domain.model.Bank("BANK_EMIRATES_NBD")
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(bank, "1234"))
            c.autoReviewWorkflow.runPass()
            assertNotNull(c.messagePatternsWorkflow.bankAccountSetup(bank.id).selectedAccountId)
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(bank, "5678"))
            c.autoReviewWorkflow.runPass()
            assertNull(c.messagePatternsWorkflow.bankAccountSetup(bank.id).selectedAccountId)
            // Which one it is belongs to him from now on: his choice is not taken off again.
            val w = c.messagePatternsWorkflow
            w.configureBankAccount(w.load().generation, bank.id, w.bankAccountSetup(bank.id).accounts.single { it.last4 == "1234" }.id, "SAR", personalLoan = false)
            c.autoReviewWorkflow.runPass()
            assertNotNull(w.bankAccountSetup(bank.id).selectedAccountId)
        }
    }

    /** The app was stopped between writing the decision and doing it: the next pass finishes the same decision. */
    @Test fun anAccountSetUpThatWasStoppedIsFinishedByTheNextPass() = runBlocking {
        fixture { c ->
            val bank = com.baraa.masroof.domain.model.Bank("BANK_EMIRATES_NBD")
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(bank, "1234"))
            c.processRawSmsUseCase.ingest(sms("out", "EmiratesNBD", "حوالة صادرة\nمن: XX1234\nمبلغ: 90.00 SAR"))
            fun kept() = c.autoDecisionStore.load().records.filter { it.reason == com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_ONLY_ACCOUNT }
            c.autoDecisionStore.update { it.copy(records = it.records + com.baraa.masroof.data.autoreview.AutoDecisionRecord("stopped", "PATTERN_APPROVED", 1L, bank.id,
                com.baraa.masroof.data.autoreview.AutoDecisionRecord.REASON_ONLY_ACCOUNT, patternId = "account-setup", accountLast4 = "1234", unfinished = true)) }
            // Stopped later still: the account is set, its waiting message is not read yet.
            val w = c.messagePatternsWorkflow
            val approval = AppContainer::class.java.getDeclaredField("patternApprovalWorkflow\$delegate").apply { isAccessible = true }.get(c)
                .let { (it as Lazy<*>).value } as com.baraa.masroof.application.patterns.PatternApprovalWorkflow
            approval.setUpOnlyAccount(bank.id, w.bankAccountSetup(bank.id).accounts.single())
            assertNull(c.financialTransactionRepository.findByRawSmsId("out"))
            c.autoReviewWorkflow.runPass()
            assertNotNull(c.financialTransactionRepository.findByRawSmsId("out"))
            assertEquals(listOf("stopped" to false), kept().map { it.id to it.unfinished })
        }
    }

    @Test fun anAccountNamedByADoubtIsNotSettledByAnotherAccountsBalance() = runBlocking {
        fixture { c ->
            val at = Instant.parse("2026-10-15T10:00:00Z").toEpochMilli()
            c.autoDecisionStore.update { it.copy(records = it.records + com.baraa.masroof.data.autoreview.AutoDecisionRecord("named", "MESSAGE_QUIETED", at, "BANK_SNB", QuietReason.LARGE_UNREADABLE.name,
                amount = "7500.00", currency = "SAR", incoming = false, messageAtEpochMillis = at, accountLast4 = "1234")) }
            fun known(last4: String) = c.accountOpeningBalanceStore.save(com.baraa.masroof.application.dashboard.AccountOpeningBalance("BANK_SNB", last4, "500.00", "SAR", "2026-10-20"))
            known("5678")
            assertEquals(1, c.autoReviewWorkflow.standing().size)
            known("1234")
            assertTrue(c.autoReviewWorkflow.standing().isEmpty())
        }
    }

    @Test fun aBankWithASecondKnownAccountIsNotSetUpByGuessing() = runBlocking {
        fixture { c ->
            val bank = com.baraa.masroof.domain.model.Bank("BANK_EMIRATES_NBD")
            c.onboardingOwnershipWorkflow.confirmAccountOwned(com.baraa.masroof.domain.model.AccountReference(bank, "1234"))
            c.onboardingOwnershipWorkflow.markAccountExternal(com.baraa.masroof.domain.model.AccountReference(bank, "5678"))
            c.autoReviewWorkflow.runPass()
            assertNull(c.messagePatternsWorkflow.bankAccountSetup(bank.id).selectedAccountId)
        }
    }

    @Test fun ownAccountDigitsOfAnotherAccountStillAsk() = runBlocking {
        fixture { c ->
            val w = c.messagePatternsWorkflow
            val account = w.confirmPatternAccount(STC, "7123")
            w.configureBankAccount(w.load().generation, STC, account.id, "SAR", personalLoan = false)
            c.processRawSmsUseCase.ingest(sms("sarie", "STC Bank",
                "حوالة صادرة (سريع)\n150.00 ر.س\nإلى فلان الاختبار\nإلى البنك الأهلي السعودي \nحساب *999\nرسوم 0.58 ر.س\n15/05/26 09:32\nمرجع *AB12"))
            c.autoReviewWorkflow.runPass()
            assertEquals(PatternApprovalStatus.PREVIEW_ONLY, status(c, "stc-sarie-out-ar"))
            assertEquals(PatternStillAsksReason.ACCOUNT_CHOICE,
                c.autoReviewWorkflow.needsYou().patterns.single { it.patternId == "stc-sarie-out-ar" }.reason)
            assertNull(c.financialTransactionRepository.findByRawSmsId("sarie"))
        }
    }

    /** What the approval preview says for a format's waiting examples, without and with the account's currency. */
    private suspend fun why(c: AppContainer, id: String, referenceField: String? = null): String = runCatching {
        fun field(name: String) = AppContainer::class.java.getDeclaredField(name).apply { isAccessible = true }.get(c)
            .let { if (it is Lazy<*>) it.value else it }
        val pending = field("pendingPatternsWorkflow\$delegate") as com.baraa.masroof.application.patterns.PendingPatternsWorkflow
        val approval = field("patternApprovalWorkflow\$delegate") as com.baraa.masroof.application.patterns.PatternApprovalWorkflow
        val generation = c.messagePatternsWorkflow.load().generation
        val examples = pending.approvalExamples(STC, generation, id)
        val account = approval.accounts(STC).single()
        "examples=${examples.size} asks=${c.autoReviewWorkflow.needsYou().patterns} " + listOf(null, com.baraa.masroof.finance.value.Currency.SAR).map { currency ->
            examples.map { e -> runCatching { approval.preview(generation, STC, id, com.baraa.masroof.application.patterns.PatternOperation.TRANSFER_OUT,
                account.id, e.body, referenceField, setOf("counterparty_bank"), currency, null) }.fold({ "ok" }, {
                    (it as? com.baraa.masroof.application.patterns.PatternApprovalException)?.problem?.name ?: it.toString() }) }
        }
    }.getOrElse { it.toString() }

    private suspend fun status(c: AppContainer, id: String) =
        c.messagePatternsWorkflow.catalog().banks.single { it.bankId == STC }.currentPatterns.single { it.id == id }.status

    private suspend fun fixture(block: suspend (AppContainer) -> Unit) {
        val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "auto-review-${java.util.UUID.randomUUID()}")
        val container = AppContainer(context)
        try { kotlinx.coroutines.withTimeout(30_000) { block(container) } }
        finally { container.close(); context.getDatabasePath("masroof.db").parentFile?.deleteRecursively() }
    }

    private fun sms(id: String, sender: String, body: String) =
        RawSms(id, sender, body, Instant.parse("2026-10-15T10:00:00Z"), id, SmsBodyHasher.sha256Hex(body))

    private companion object {
        const val SNB = "SNB-AlAhli"
        const val STC = "BANK_STC"
    }
}
