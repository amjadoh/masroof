package com.baraa.masroof.application.dashboard

import com.baraa.masroof.application.backup.BackupPreferencesSnapshot
import com.baraa.masroof.application.commitment.PaymentScheduleBook
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.LoanRegistryEntry
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Paid-off loans and schedules: shown as over in the period they end, then only in the archive. Everything is invented. */
class LoanArchiveTest {
    private val zone = ZoneId.of("Asia/Riyadh")
    private val bank = Bank("BANK_TESTFIN")
    private val loanId = FinancialContainerIdFactory.loanId(bank, LoanType.PERSONAL)
    private fun sar(value: String) = Money.of(value, Currency.SAR)
    private fun day(value: String) = LocalDate.parse(value).atTime(9, 0).atZone(zone).toInstant()

    /** An installment message; [arrived] differs from [on] when it is read late, and then it carries its own date. */
    private inner class Installment(val on: String, val amount: String, val left: String?, val arrived: String = on, val body: String = "fictional")
    private inner class Grant(val on: String, val amount: String)

    private fun build(at: String, installments: List<Installment>, closures: List<String> = emptyList(), grants: List<Grant> = emptyList(),
        type: LoanType = LoanType.PERSONAL, marks: List<LoanMark> = emptyList(), others: List<FinancialTransaction> = emptyList(),
        today: String = at): LoansOverview {
        val records = mutableListOf<ParsedEventRecord>()
        val raw = mutableListOf<RawSms>()
        val payments = mutableListOf<FinancialTransaction>()
        fun event(id: String, family: MessageFamily, amount: Money?, details: ParsedEventDetails, arrived: Instant, body: String = "fictional") {
            raw += RawSms(id, "TESTFIN", body, arrived, id, id)
            records += ParsedEventRecord(ParsedEvent(id = "evt-$id", rawSmsId = id, bank = bank, messageFamily = family, direction = null, amount = amount,
                purchaseChannel = null, sourceAccountRef = null, destinationAccountRef = null, cardRef = null, merchant = null, counterparty = null,
                occurredAt = null, bankNetworkType = null, confidence = Confidence(1.0),
                parseStatus = if (family == MessageFamily.NON_FINANCIAL) ParseStatus.NON_FINANCIAL else ParseStatus.SUCCESS), details)
        }
        installments.forEachIndexed { index, it ->
            event("i$index", MessageFamily.FINANCING_INSTALLMENT, sar(it.amount), ParsedEventDetails(outstandingBalance = it.left?.let(::sar), loanType = type,
                occurredAtLocal = LocalDate.parse(it.on).atTime(9, 0)), day(it.arrived), it.body)
            payments += FinancialTransaction(id = "t$index", type = FinancialTransactionType.LOAN_REPAYMENT, amount = sar(it.amount), occurredAt = day(it.on),
                sourceContainerId = "account:BANK_TESTFIN:1234", destinationContainerId = loanId, merchant = null, counterparty = null, categoryId = null,
                linkedParsedEventIds = listOf("evt-i$index"))
        }
        grants.forEachIndexed { index, it -> event("g$index", MessageFamily.NON_FINANCIAL, null,
            ParsedEventDetails(outstandingBalance = sar(it.amount), loanType = type), day(it.on)) }
        val period = FinancialPeriodPolicy.periodContaining(LocalDate.parse(at))
        return LoanOverviewBuilder.build(period, listOf(LoanRegistryEntry("l", bank, type, OwnershipStatus.OWNED, "Test loan", null, null)),
            (payments + others).filter { !it.occurredAt.isBefore(FinancialPeriodPolicy.toInclusiveStartInstant(period.startDate, zone)) }, records,
            raw.associateBy { it.id }, Currency.SAR, emptyMap(), zone, repayments = payments + others,
            marks = marks + closures.map { LoanMark(bank.id, type, LoanMark.Kind.PAID_OFF, day(it)) }, today = LocalDate.parse(today))
    }

    private fun rows(overview: LoansOverview, at: String) = CommitmentsOverviewBuilder.build(
        salaryPeriod = FinancialPeriodPolicy.periodContaining(LocalDate.parse(at)), commitments = emptyList(),
        creditFacilities = CreditFacilitiesOverview(emptyList(), emptyList(), Currency.SAR), loansOverview = overview, transactions = emptyList(),
        primaryCurrency = Currency.SAR, sarEquivalents = emptyMap(), zoneId = zone)

    private val lastOne = listOf(Installment("2026-04-05", "500", "500"), Installment("2026-05-05", "500", "0"))

    @Test fun theBanksZeroEndsTheLoanThatPeriodAndArchivesItFromTheNext() {
        val ending = build("2026-05-10", lastOne)
        assertEquals(LoanEndReason.BANK_SAID_ZERO, ending.loans.single().end?.reason)
        assertTrue(ending.finished.isEmpty())
        val row = rows(ending, "2026-05-10").rows.single()
        assertTrue(row.paidOff)
        assertEquals(CommitmentPaymentStatus.PAID, row.status)
        assertEquals("0.00", rows(ending, "2026-05-10").remaining.amount.setScale(2).toPlainString())

        val after = build("2026-06-10", lastOne)
        assertTrue(after.loans.isEmpty())
        assertEquals(LocalDate.parse("2026-05-05"), after.finished.single().end?.on)
        assertEquals("1000.00", after.finished.single().recordedPaid?.amount?.setScale(2)?.toPlainString())
        assertTrue(rows(after, "2026-06-10").rows.isEmpty())
        // Looking back at an earlier period still shows it as it was then.
        assertNull(build("2026-04-10", lastOne).loans.single().end)
    }

    @Test fun theOwnersWordEndsItAndTakingItBackRestoresIt() {
        val running = listOf(Installment("2026-04-05", "500", "2500"))
        assertEquals("2500.00", build("2026-05-10", running).loans.single().remainingBalance?.amount?.setScale(2)?.toPlainString())
        val said = build("2026-05-10", running, closures = listOf("2026-05-08"))
        assertEquals(LoanEndReason.OWNER_SAID, said.loans.single().end?.reason)
        // Nothing of it is owed any more, in the total of the loans page and in the dues.
        assertEquals("0.00", said.aggregateRemainingBalance()?.amount?.setScale(2)?.toPlainString())
        assertTrue(rows(said, "2026-05-10").rows.isEmpty())
        assertEquals(1, build("2026-06-10", running, closures = listOf("2026-05-08")).finished.size)
        assertNull(build("2026-06-10", running).loans.single().end)
    }

    @Test fun aLoanWithoutProofIsNeverArchivedByTimeAlone() {
        val quiet = build("2026-12-10", listOf(Installment("2026-04-05", "500", "2500")))
        assertNull(quiet.loans.single().end)
        assertTrue(quiet.finished.isEmpty())
    }

    @Test fun aNewInstallmentBringsItBackAndAnOldOneReadLateDoesNot() {
        val said = listOf("2026-05-08")
        val before = listOf(Installment("2026-04-05", "500", "2500"))
        val again = build("2026-07-10", before + Installment("2026-07-05", "500", "2000"), said)
        assertNull(again.loans.single().end)
        assertEquals("2000.00", again.loans.single().remainingBalance?.amount?.setScale(2)?.toPlainString())
        // Read in July after a new analysis, but it is March's installment.
        val late = build("2026-07-10", before + Installment("2026-03-05", "500", "3000", arrived = "2026-07-05"), said)
        assertTrue(late.loans.isEmpty())
        assertEquals("1000.00", late.finished.single().recordedPaid?.amount?.setScale(2)?.toPlainString())
    }

    @Test fun theLastPaymentsMessageMinutesAfterTheOwnersWordDoesNotReopenIt() {
        val overview = build("2026-06-10", listOf(Installment("2026-04-05", "500", "500"), Installment("2026-05-09", "500", null)), closures = listOf("2026-05-08"))
        assertTrue(overview.loans.isEmpty())
        assertEquals("1000.00", overview.finished.single().recordedPaid?.amount?.setScale(2)?.toPlainString())
    }

    @Test fun aNewLoanOfTheSameKindShowsBesideTheFinishedOne() {
        val overview = build("2026-08-10", lastOne + Installment("2026-08-05", "300", "8700"))
        assertEquals("8700.00", overview.loans.single().remainingBalance?.amount?.setScale(2)?.toPlainString())
        assertEquals("300.00", overview.loans.single().recordedPaid?.amount?.setScale(2)?.toPlainString())
        assertEquals("1000.00", overview.finished.single().recordedPaid?.amount?.setScale(2)?.toPlainString())
        // A financing granted hours after the old one was closed is the new one, even before its first installment.
        val granted = build("2026-05-20", listOf(Installment("2026-04-05", "500", null)), closures = listOf("2026-05-08"), grants = listOf(Grant("2026-05-09", "4000")))
        assertNull(granted.loans.single().end)
        assertEquals("4000.00", granted.loans.single().principalLeft?.amount?.setScale(2)?.toPlainString())
        assertEquals(1, granted.finished.size)
    }

    @Test fun aScheduleIsArchivedOnlyWhenEveryPaymentIsProvenPaid() = runBlocking<Unit> {
        val today = LocalDate.parse("2026-08-10")
        fun plan(id: String, first: String) = PaymentSchedules.manual(id, "Lender $id", sar("200"), LocalDate.parse(first), 2, "BANK_TESTFIN:1234")
        fun debit(on: String) = FinancialTransaction(id = "d$on", type = FinancialTransactionType.LOAN_REPAYMENT, amount = sar("200"), occurredAt = day(on),
            sourceContainerId = "account:BANK_TESTFIN:1234", destinationContainerId = null, merchant = null, counterparty = null, categoryId = null,
            linkedParsedEventIds = emptyList())
        fun book(vararg movements: FinancialTransaction) = PaymentScheduleBook(all = { listOf(plan("a", "2026-05-05")) }, put = {}, remove = {}, mark = { _, _, _ -> },
            movementsBetween = { from, until -> movements.filter { !it.occurredAt.isBefore(from) && it.occurredAt.isBefore(until) } }, zoneId = zone)
        val start = FinancialPeriodPolicy.periodContaining(today).startDate
        val done = book(debit("2026-05-05"), debit("2026-06-05")).finished(today, start).single()
        assertEquals(LocalDate.parse("2026-06-05"), done.endedOn)
        assertEquals("400.00", done.paid.amount.setScale(2).toPlainString())
        // One payment nothing shows as paid: old, but not proven.
        assertTrue(book(debit("2026-05-05")).finished(today, start).isEmpty())
        // The period it ended in still lists it among the live ones.
        assertTrue(book(debit("2026-05-05"), debit("2026-06-05")).finished(LocalDate.parse("2026-06-10"),
            FinancialPeriodPolicy.periodContaining(LocalDate.parse("2026-06-10")).startDate).isEmpty())
    }

    @Test fun twoMessagesOfTheSameMinuteAreReadInTheOrderTheyArrived() {
        val later = Installment("2026-05-05", "500", "0", arrived = "2026-05-06")
        val sooner = Installment("2026-05-05", "500", "500")
        assertEquals(LoanEndReason.BANK_SAID_ZERO, build("2026-05-10", listOf(later, sooner)).loans.single().end?.reason)
        assertEquals(LoanEndReason.BANK_SAID_ZERO, build("2026-05-10", listOf(sooner, later)).loans.single().end?.reason)
        // A payment known only from its movement, in the same minute as a balance the bank wrote: the balance holds it.
        assertEquals("500.00", build("2026-05-10", listOf(sooner), others = listOf(outside("m", "2026-05-05", "20"))).left())
    }

    private fun outside(id: String, on: String, amount: String, name: String? = null) = FinancialTransaction(id = id,
        type = FinancialTransactionType.LOAN_REPAYMENT, amount = sar(amount), occurredAt = day(on), sourceContainerId = "account:BANK_TESTPAY:7788",
        destinationContainerId = if (name == null) loanId else null, merchant = null, counterparty = name,
        categoryId = if (name == null) null else com.baraa.masroof.domain.rules.FinanceCompanyPolicy.SETTLEMENT, linkedParsedEventIds = listOf("evt-$id"))

    private fun balance(on: String, amount: String) = LoanMark(bank.id, LoanType.PERSONAL, LoanMark.Kind.BALANCE, day(on), java.math.BigDecimal(amount))
    private fun LoansOverview.left() = loans.single().remainingBalance?.amount?.setScale(2)?.toPlainString()

    @Test fun theRemainingBalanceGoesDownWithEveryPaymentAndTheLastInstallmentEndsIt() {
        // The bank states what is left once, then only what was paid.
        val first = Installment("2026-03-27", "500", "1000")
        assertEquals("500.00", build("2026-04-28", listOf(first, Installment("2026-04-27", "500", null))).left())
        val done = build("2026-05-28", listOf(first, Installment("2026-04-27", "500", null), Installment("2026-05-27", "499.50", null)))
        assertEquals(LoanEndReason.PAID_DOWN, done.loans.single().end?.reason)
        assertEquals(LocalDate.parse("2026-05-27"), done.loans.single().end?.on)
        // A riyal and more is still owed, and a newer figure of the bank wins over the counted one.
        assertNull(build("2026-05-28", listOf(first, Installment("2026-04-27", "500", null), Installment("2026-05-27", "498", null))).loans.single().end)
        assertEquals("700.00", build("2026-04-28", listOf(first, Installment("2026-04-27", "500", "700"))).left())
    }

    @Test fun aLargePaymentThatClearsWhatIsLeftEndsItAndASmallerOneDoesNot() {
        val known = listOf(Installment("2026-03-27", "500", "8000"))
        assertEquals(LoanEndReason.PAID_DOWN, build("2026-04-10", known, others = listOf(outside("big", "2026-04-05", "8000"))).loans.single().end?.reason)
        // Less than what is left (an early-settlement discount perhaps), and no closing message: still a loan.
        val less = build("2026-04-10", known, others = listOf(outside("big", "2026-04-05", "7400")))
        assertNull(less.loans.single().end)
        assertEquals("600.00", less.left())
        // A transfer to the lender by its name counts; one to another lender does not.
        assertEquals("1000.00", build("2026-04-10", known, others = listOf(outside("named", "2026-04-05", "7000", "Test loan"))).left())
        assertEquals("8000.00", build("2026-04-10", known, others = listOf(outside("other", "2026-04-05", "7000", "Another lender"))).left())
    }

    @Test fun onePaymentToldByBothBanksAndOneBeforeTheStatedBalanceCountOnce() {
        val known = Installment("2026-03-27", "500", "1000")
        val both = build("2026-04-28", listOf(known, Installment("2026-04-27", "500", null)), others = listOf(outside("same", "2026-04-26", "500")))
        assertEquals("500.00", both.left())
        assertEquals("500.00", both.loans.single().salaryPeriodPayment.amount.setScale(2).toPlainString())
        // The paying side of the installment whose message already stated the balance, and an older payment.
        assertEquals("1000.00", build("2026-04-10", listOf(known), others = listOf(outside("same", "2026-03-28", "500"), outside("old", "2026-02-10", "900"))).left())
    }

    @Test fun thePrincipalPaidBackIsNotTheEndWhileTheProfitIsUnknown() {
        val overview = build("2026-06-10", listOf(Installment("2026-04-05", "2000", null), Installment("2026-05-05", "2300", null)),
            grants = listOf(Grant("2026-03-01", "4000")))
        val loan = overview.loans.single()
        assertNull(loan.end)
        assertNull(loan.remainingBalance)
        assertTrue(loan.needsBalance)
        assertEquals("0.00", loan.principalLeft?.amount?.setScale(2)?.toPlainString())
    }

    @Test fun whatTheOwnerWroteOnceGoesDownUntilItEnds() {
        val paid = listOf(Installment("2026-04-05", "500", null), Installment("2026-05-05", "500", null), Installment("2026-06-05", "500", null))
        val wrote = listOf(balance("2026-04-20", "1000"))
        assertEquals("500.00", build("2026-05-10", paid.take(2), marks = wrote).left())
        assertEquals(LoanEndReason.PAID_DOWN, build("2026-06-10", paid, marks = wrote).loans.single().end?.reason)
        // More money was borrowed after it: that figure no longer says what is owed.
        assertTrue(build("2026-05-10", paid.take(2), marks = wrote, grants = listOf(Grant("2026-04-25", "3000"))).loans.single().needsBalance)
    }

    @Test fun theBanksClosingWordsEndItAndOffersRefusalsAndInstallmentsDoNot() {
        val before = Installment("2026-04-05", "500", "7000")
        fun reason(body: String) = build("2026-05-10", listOf(before, Installment("2026-05-05", "6500", null, body = body))).loans.single().end?.reason
        for (body in listOf("تم السداد المبكر للتمويل بنجاح", "تم سداد كامل مبلغ التمويل", "تم إقفال التمويل الشخصي", "عزيزنا العميل\nانتهى التمويل الشخصي", "نفيدك أن تمويلك لدى بنك الاختبار قد اكتمل",
            "Your personal loan has been fully paid")) assertEquals(body, LoanEndReason.BANK_SAID_CLOSED, reason(body))
        for (body in listOf("سدد تمويلك مبكراً واحصل على خصم", "لم يتم إقفال التمويل", "تم استلام طلب السداد المبكر للتمويل", "تم السداد المبكر لقسط التمويل",
            "يمكنك السداد المبكر للتمويل", "تمويلك قد اكتمل طلبه", "سيتم إغلاق التمويل بعد السداد", "انتهت فترة السماح للتمويل", "Get your loan closed with our offer"))
            assertNull(body, reason(body))
    }

    @Test fun oneInstallmentSettledOrSomethingElseClosedLeavesTheLoanRunning() {
        val before = Installment("2026-04-05", "500", "7000")
        fun reason(body: String) = build("2026-05-10", listOf(before, Installment("2026-05-05", "500", null, body = body))).loans.single().end?.reason
        for (body in listOf("تم تسوية قسط التمويل بنجاح", "اكتمل سداد قسط التمويل لشهر مايو", "Your loan installment has been settled", "تم إغلاق الشكوى\nبخصوص التمويل الشخصي",
            "التمويل الشخصي\nتم إغلاق الشكوى", "تم إغلاق البلاغ الخاص بالتمويل", "تم تسوية المبلغ\nقسط التمويل", "قسط التمويل الشخصي\nتمت التسوية بنجاح", "تم سداد دفعتك من التمويل بالكامل",
            "تم إنهاء إجراءات التمويل", "انتهت إجراءات التمويل بنجاح", "تم تسوية المبلغ المستحق من التمويل", "تم سداد المبلغ المستحق بالكامل من التمويل", "The due amount of your loan has been settled"))
            assertNull(body, reason(body))
        for (body in listOf("اكتمل سداد القسط الأخير من التمويل", "تم تسوية آخر قسط من التمويل", "Your final loan installment has been settled", "التمويل الشخصي\nتم الإقفال"))
            assertEquals(body, LoanEndReason.BANK_SAID_CLOSED, reason(body))
    }

    /** 600 came from another bank; the lender then took 700: only the 100 it did not cover is new money. */
    @Test fun anInstallmentPartlyCoveredTakesDownOnlyTheRest() {
        val known = Installment("2026-03-05", "700", "7000")
        val partly = build("2026-04-10", listOf(known, Installment("2026-04-05", "700", null)), others = listOf(outside("fed", "2026-04-01", "600")))
        assertEquals("6300.00", partly.left())
        assertEquals("700.00", partly.loans.single().salaryPeriodPayment.amount.setScale(2).toPlainString())
        // What came in long before was used up then, and one after the installment feeds the next.
        assertEquals("5700.00", build("2026-04-10", listOf(known, Installment("2026-04-05", "700", null)), others = listOf(outside("after", "2026-04-08", "600"))).left())
        assertEquals("7000.00", build("2026-04-10", listOf(known), others = listOf(outside("old", "2026-01-01", "600"))).left())
    }

    /** One date passed two days ago and is not late yet, the next is ahead: two installments, two rows, both owed. */
    @Test fun aDatePassedWithinTheGraceAndTheNextOneAreTwoRows() {
        val taken = listOf(Installment("2026-02-26", "500", null), Installment("2026-03-26", "500", null))
        val rows = rows(build("2026-04-28", taken), "2026-04-28").rows.filter { it.status == CommitmentPaymentStatus.UNPAID }
        assertEquals(listOf(LocalDate.parse("2026-04-26"), LocalDate.parse("2026-05-26")), rows.map { it.expectedDate })
        assertEquals(2, rows.map { it.key }.distinct().size)
        assertEquals(2, CommitmentDues.unique(rows, LocalDate.parse("2026-04-28")).size)
        // The next period's own date is another installment, not a copy of this one.
        val next = CommitmentsOverviewBuilder.build(FinancialPeriodPolicy.periodContaining(LocalDate.parse("2026-05-28")), emptyList(),
            CreditFacilitiesOverview(emptyList(), emptyList(), Currency.SAR), build("2026-05-28", taken, today = "2026-04-28"), emptyList(), Currency.SAR, emptyMap(), zone).rows
        val both = CommitmentDues.unique(rows + next, LocalDate.parse("2026-04-28"))
        assertTrue(both.mapNotNull { it.dueDate }.containsAll(listOf(LocalDate.parse("2026-04-26"), LocalDate.parse("2026-05-26"), LocalDate.parse("2026-06-26"))))
    }

    @Test fun anEndTheOwnerTookBackDoesNotEndItAgain() {
        val kept = listOf(LoanMark(bank.id, LoanType.PERSONAL, LoanMark.Kind.KEPT_OPEN, day("2026-05-05")))
        assertNull(build("2026-06-10", lastOne, marks = kept).loans.single().end)
        // A later zero is new proof.
        assertEquals(LoanEndReason.BANK_SAID_ZERO, build("2026-06-10", lastOne + Installment("2026-06-05", "100", "0"), marks = kept).loans.single().end?.reason)
    }

    private val monthly = listOf(Installment("2026-02-27", "500", null), Installment("2026-03-27", "500", null))

    @Test fun anInstallmentIsLateThreeDaysAfterItsDateAndTwoMissedOnesAreTwo() {
        fun late(today: String) = build(today, monthly).let { overview -> rows(overview, today).rows.filter { it.status == CommitmentPaymentStatus.UNPAID } }
        assertEquals(0, CommitmentDues.unique(late("2026-04-29"), LocalDate.parse("2026-04-29")).count { it.state == DueState.OVERDUE })
        val one = CommitmentDues.unique(late("2026-04-30"), LocalDate.parse("2026-04-30")).single { it.state == DueState.OVERDUE }
        assertEquals(-3L, one.daysUntil)
        assertEquals("500.00", one.amount.amount.setScale(2).toPlainString())
        val two = CommitmentDues.unique(late("2026-05-30"), LocalDate.parse("2026-05-30")).filter { it.state == DueState.OVERDUE }
        assertEquals(listOf(LocalDate.parse("2026-04-27"), LocalDate.parse("2026-05-27")), two.map { it.dueDate })
        // Paying the older one leaves the newer; saying so from the menu does the same.
        val paidOne = build("2026-05-30", monthly + Installment("2026-05-10", "500", null)).loans.single().dues!!.filter { it.late }
        assertEquals(listOf(LocalDate.parse("2026-05-27")), paidOne.map { it.on })
        val said = build("2026-05-30", monthly, marks = listOf(LoanMark(bank.id, LoanType.PERSONAL, LoanMark.Kind.INSTALLMENT_PAID,
            LocalDate.parse("2026-04-27").atStartOfDay(zone).toInstant()))).loans.single().dues!!.filter { it.late }
        assertEquals(listOf(LocalDate.parse("2026-05-27")), said.map { it.on })
    }

    @Test fun nothingIsCalledLateWithoutAKnownDayOrAfterALongSilence() {
        // One installment, or payments on no fixed day: no ground to say late.
        assertNull(build("2026-06-10", monthly.take(1)).loans.single().dues)
        assertNull(build("2026-09-10", listOf(Installment("2026-02-27", "500", null), Installment("2026-06-10", "300", null),
            Installment("2026-06-20", "200", null))).loans.single().dues)
        assertTrue(rows(build("2026-06-10", monthly.take(1)), "2026-06-10").rows.none { it.expectedDate != null })
        // An old loan silent for months does not open with a pile of late installments.
        val dead = build("2026-12-10", monthly)
        assertTrue(dead.loans.single().dues!!.isEmpty())
        assertTrue(rows(dead, "2026-12-10").rows.isEmpty())
        // A month whose message never came is not owed once a later one was taken on its day.
        assertTrue(build("2026-05-30", monthly + Installment("2026-05-27", "500", null)).loans.single().dues!!.none { it.late })
    }

    @Test fun anInstallmentTakenInPartsIsOneInstallment() {
        val parts = listOf(Installment("2026-02-27", "500", null), Installment("2026-03-27", "500", null), Installment("2026-04-28", "450", null),
            Installment("2026-05-01", "50", null))
        val loan = build("2026-05-10", parts).loans.single()
        assertTrue(loan.dues!!.none { it.late })
        assertEquals("500.00", loan.latestInstallmentAmount?.amount?.setScale(2)?.toPlainString())
    }

    @Test fun aLoanTheAppClosedIsLoggedOnceAndTakenBackFromTheLog() {
        val file = java.io.File.createTempFile("decisions", ".json").apply { delete() }
        try {
            val decisions = com.baraa.masroof.data.autoreview.AutoDecisionStore(file)
            val marks = mutableListOf<LoanMark>()
            val store = object : LoanMarkStore {
                override fun load() = marks.toList()
                override fun add(mark: LoanMark) { marks += mark }
                override fun remove(mark: LoanMark) { marks -= mark }
            }
            val log = LoanEndLog(decisions, store) { day("2026-05-06") }
            repeat(2) { log.onLoansRead(build("2026-05-10", lastOne)) }
            val record = decisions.load().records.single()
            assertEquals("BANK_SAID_ZERO", record.reason)
            assertEquals(day("2026-05-05").toEpochMilli(), record.messageAtEpochMillis)
            assertTrue(log.undo(record))
            val open = build("2026-05-10", lastOne, marks = marks)
            assertNull(open.loans.single().end)
            log.onLoansRead(open)
            assertTrue(decisions.load().records.single().undoneAtEpochMillis != null)
            // The owner's own word is not the app's decision.
            log.onLoansRead(build("2026-05-10", monthly, closures = listOf("2026-05-08")))
            assertEquals(1, decisions.load().records.size)
        } finally { file.delete() }
    }

    @Test fun everyMenuChoiceHandsBackItsUndo() = runBlocking<Unit> {
        val marks = mutableListOf<LoanMark>()
        val store = object : LoanMarkStore {
            override fun load() = marks.toList()
            override fun add(mark: LoanMark) { marks += mark }
            override fun remove(mark: LoanMark) { marks -= mark }
        }
        val plans = mutableMapOf("manual:a" to PaymentSchedules.manual("manual:a", "Lender", sar("200"), LocalDate.parse("2026-05-05"), 3, null))
        val book = PaymentScheduleBook(all = { plans.values.toList() }, put = { plans[it.id] = it }, remove = { plans.remove(it) }, mark = { _, _, _ -> },
            movementsBetween = { _, _ -> emptyList() }, zoneId = zone)
        val actions = com.baraa.masroof.application.commitment.OwedItemActions(store, book, null, zone, now = { day("2026-05-10") })
        val loan = build("2026-05-10", monthly).loans.single()
        for (choice in listOf(actions.loanPaidOff(loan), actions.loanBalance(loan, sar("900")), actions.stopLoan(loan), actions.loanInstallmentPaid(loan, LocalDate.parse("2026-04-27")))) choice()
        assertTrue(marks.isEmpty())
        // Stopped: out of the loans, nothing owed, and back from its own menu.
        actions.stopLoan(loan)
        val stopped = build("2026-05-10", monthly, marks = marks)
        assertTrue(stopped.loans.isEmpty())
        val back = actions.reopenLoan(stopped.finished.single())!!
        assertTrue(marks.isEmpty())
        back()
        assertEquals(LoanMark.Kind.STOPPED, marks.single().kind)

        val today = LocalDate.parse("2026-05-10")
        val before = plans.getValue("manual:a")
        val undo = actions.schedulePaidOff("manual:a", today)!!
        val period = LocalDate.parse("2026-07-01")
        assertTrue(book.finished(period, period).single().byOwner)
        // Nothing recorded paid it, and it says so.
        assertEquals(0, book.finished(period, period).single().paid.amount.signum())
        undo()
        assertEquals(before, plans.getValue("manual:a"))
        actions.editSchedule("manual:a", "Lender", sar("250"), 2, LocalDate.parse("2026-06-10"), 2, null)!!
        assertEquals(listOf(1, 2, 3), plans.getValue("manual:a").payments.map { it.number })
        assertEquals(LocalDate.parse("2026-07-10"), plans.getValue("manual:a").payments.last().dueDate)
        actions.stopSchedule("manual:a")!!()
        assertEquals(1, plans.size)
    }

    @Test fun whatTheOwnerSaidIsStoredWithoutATableAndTravelsInTheBackup() {
        val marks = listOf(LoanMark(bank.id, LoanType.AUTO, LoanMark.Kind.PAID_OFF, day("2026-05-08")), balance("2026-05-09", "1200.50"))
        val raw = LoanMarkCodec.encode(marks)
        assertEquals(marks, LoanMarkCodec.decodeOrEmpty(raw))
        assertTrue(LoanMarkCodec.decodeOrEmpty("broken").isEmpty())
        val snapshot = BackupPreferencesSnapshot(true, true, 1, true, "ar", "DARK", loanMarks = raw)
        val json = kotlinx.serialization.json.Json
        val written = json.encodeToString(BackupPreferencesSnapshot.serializer(), snapshot)
        assertEquals(raw, json.decodeFromString(BackupPreferencesSnapshot.serializer(), written).loanMarks)
        assertNull(json.decodeFromString(BackupPreferencesSnapshot.serializer(), json.encodeToString(BackupPreferencesSnapshot.serializer(),
            snapshot.copy(loanMarks = null))).loanMarks)
        assertEquals(raw, com.baraa.masroof.application.backup.DatabaseRestoreRecovery.incomingPreferences(snapshot).loanMarks)
    }
}
