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
    private inner class Installment(val on: String, val amount: String, val left: String?, val arrived: String = on)
    private inner class Grant(val on: String, val amount: String)

    private fun build(at: String, installments: List<Installment>, closures: List<String> = emptyList(), grants: List<Grant> = emptyList(),
        type: LoanType = LoanType.PERSONAL): LoansOverview {
        val records = mutableListOf<ParsedEventRecord>()
        val raw = mutableListOf<RawSms>()
        val payments = mutableListOf<FinancialTransaction>()
        fun event(id: String, family: MessageFamily, amount: Money?, details: ParsedEventDetails, arrived: Instant) {
            raw += RawSms(id, "TESTFIN", "fictional $id", arrived, id, id)
            records += ParsedEventRecord(ParsedEvent(id = "evt-$id", rawSmsId = id, bank = bank, messageFamily = family, direction = null, amount = amount,
                purchaseChannel = null, sourceAccountRef = null, destinationAccountRef = null, cardRef = null, merchant = null, counterparty = null,
                occurredAt = null, bankNetworkType = null, confidence = Confidence(1.0),
                parseStatus = if (family == MessageFamily.NON_FINANCIAL) ParseStatus.NON_FINANCIAL else ParseStatus.SUCCESS), details)
        }
        installments.forEachIndexed { index, it ->
            event("i$index", MessageFamily.FINANCING_INSTALLMENT, sar(it.amount), ParsedEventDetails(outstandingBalance = it.left?.let(::sar), loanType = type,
                occurredAtLocal = LocalDate.parse(it.on).atTime(9, 0)), day(it.arrived))
            payments += FinancialTransaction(id = "t$index", type = FinancialTransactionType.LOAN_REPAYMENT, amount = sar(it.amount), occurredAt = day(it.on),
                sourceContainerId = "account:BANK_TESTFIN:1234", destinationContainerId = loanId, merchant = null, counterparty = null, categoryId = null,
                linkedParsedEventIds = listOf("evt-i$index"))
        }
        grants.forEachIndexed { index, it -> event("g$index", MessageFamily.NON_FINANCIAL, null,
            ParsedEventDetails(outstandingBalance = sar(it.amount), loanType = type), day(it.on)) }
        val period = FinancialPeriodPolicy.periodContaining(LocalDate.parse(at))
        return LoanOverviewBuilder.build(period, listOf(LoanRegistryEntry("l", bank, type, OwnershipStatus.OWNED, "Test loan", null, null)),
            payments.filter { !it.occurredAt.isBefore(FinancialPeriodPolicy.toInclusiveStartInstant(period.startDate, zone)) }, records,
            raw.associateBy { it.id }, Currency.SAR, emptyMap(), zone, repayments = payments,
            closures = closures.map { LoanClosure(bank.id, type, day(it)) })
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
        assertEquals(LoanClosure(bank.id, LoanType.PERSONAL, day("2026-05-08")), said.loans.single().end?.closure)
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

    @Test fun theOwnersClosuresAreStoredWithoutATableAndTravelInTheBackup() {
        val closures = listOf(LoanClosure(bank.id, LoanType.AUTO, day("2026-05-08")))
        val raw = LoanClosureCodec.encode(closures)
        assertEquals(closures, LoanClosureCodec.decodeOrEmpty(raw))
        assertTrue(LoanClosureCodec.decodeOrEmpty("broken").isEmpty())
        val snapshot = BackupPreferencesSnapshot(true, true, 1, true, "ar", "DARK", loanClosures = raw)
        val json = kotlinx.serialization.json.Json
        assertEquals(raw, json.decodeFromString(BackupPreferencesSnapshot.serializer(), json.encodeToString(BackupPreferencesSnapshot.serializer(), snapshot)).loanClosures)
        // A backup from before the archive has no such line.
        assertNull(json.decodeFromString(BackupPreferencesSnapshot.serializer(),
            json.encodeToString(BackupPreferencesSnapshot.serializer(), snapshot.copy(loanClosures = null))).loanClosures)
        assertEquals(raw, com.baraa.masroof.application.backup.DatabaseRestoreRecovery.incomingPreferences(snapshot).loanClosures)
    }
}
