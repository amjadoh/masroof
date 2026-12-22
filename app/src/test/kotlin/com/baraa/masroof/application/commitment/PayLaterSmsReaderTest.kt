package com.baraa.masroof.application.commitment

import com.baraa.masroof.application.dashboard.CommitmentDues
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.CommitmentsOverviewBuilder
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Tamara and Tabby from their own messages. The wording is theirs; the stores, amounts and dates are invented.
 */
class PayLaterSmsReaderTest {
    private val zone = ZoneId.of("Asia/Riyadh")

    @Test
    fun tamaraPlan_firstPaymentAtCheckout_theStatedDateIsTheSecond_theRestMonthly() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store - Instore\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", "2026-03-14")
        assertEquals(PaymentScheduleOrigin.TAMARA, plan.origin)
        assertEquals("Test Store - Instore", plan.name)
        assertEquals(sar("900.00"), plan.total)
        assertEquals(listOf(1, 2, 3), plan.payments.map { it.number })
        assertEquals(listOf("2026-03-14", "2026-04-14", "2026-05-14"), plan.payments.map { it.dueDate.toString() })
        assertTrue(plan.payments.all { it.amount == sar("300.00") })
        // The first one was taken at checkout.
        assertEquals(listOf(LocalDate.parse("2026-03-14"), null, null), plan.payments.map { it.markedPaidOn })

        val states = PaymentSchedules.states(listOf(plan), emptyList(), zone)
        assertEquals(listOf(true, false, false), states.map { it.paid })
        assertEquals(sar("600.00"), states.first().remaining)
    }

    @Test
    fun tamaraPlan_anAmountThatDoesNotDivideKeepsItsHalalasInTheLastPayment() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 6\nالمتجر: Test Insurance\nالطلب: 1000.00 SAR\nالتاريخ: 05/02/2026", "2026-01-05")
        assertEquals(listOf("166.67", "166.67", "166.67", "166.67", "166.67", "166.65"), plan.payments.map { it.amount.amount.toPlainString() })
        assertEquals("2026-06-05", plan.payments.last().dueDate.toString())
        assertEquals(6, plan.payments.size)
    }

    @Test
    fun tamaraDebitsCloseTheirPaymentsAndShowTheNumberAndWhatIsLeft() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", "2026-03-14")
        val debits = listOf(
            debit("d1", "300.00", "2026-03-14", "TAMARA TEST"),
            debit("d2", "300.00", "2026-04-13", "tamara"),
            // A purchase somewhere else for the same amount pays nothing.
            debit("shop", "300.00", "2026-05-14", "TEST MARKET"),
        )
        val states = PaymentSchedules.states(listOf(plan), debits, zone)
        assertEquals(listOf("d1", "d2", null), states.map { it.paidBy?.id })
        assertEquals(LocalDate.parse("2026-04-13"), states[1].paidOn)
        val last = states.last()
        assertEquals(3, last.payment.number)
        assertEquals(3, last.count)
        assertEquals(sar("300.00"), last.remaining)
    }

    @Test
    fun aLongTamaraPlanTakesItsRealInstallmentFromTheBankDebit_andFromTamarasReminder() {
        // Twelve payments carry a fee the plan message does not state: the plan says 100.00 each, the bank takes 115.00.
        val plan = tamara("تأكيد دفعة مقسمة إلى 12\nالمتجر: Test Phones\nالطلب: 1200.00 SAR\nالتاريخ: 01/03/2026", "2026-02-01")
        assertFalse(plan.confirmed)
        val debits = listOf(debit("d1", "115.00", "2026-02-01", "Tamara"), debit("d2", "115.00", "2026-03-01", "Tamara"))
        val states = PaymentSchedules.states(listOf(plan), debits, zone)
        assertEquals(listOf("d1", "d2"), states.take(2).map { it.paidBy?.id })
        // What is left is counted at what is really taken.
        assertEquals(sar("115.00"), states[2].amount)
        assertEquals(sar("1150.00"), states[2].remaining)

        // Tamara's own reminder states the amount and the date: the schedule is corrected and no longer expected.
        val reminder = PayLaterSmsReader.read("Tamara", "دفعة قادمة بقيمة 115.00 SAR لطلبك من Test Phones مستحقة خلال يومين", LocalDate.parse("2026-03-30"))
        val corrected = PayLaterSchedules.apply(listOf(plan), reminder!!).single()
        assertTrue(corrected.confirmed)
        assertEquals("2026-04-01", corrected.payments[2].dueDate.toString())
        assertEquals(listOf("100.00", "100.00") + List(10) { "115.00" }, corrected.payments.map { it.amount.amount.toPlainString() })
        // The same reminder read again in a history scan changes nothing.
        assertEquals(listOf(corrected), PayLaterSchedules.apply(listOf(corrected), reminder))
    }

    @Test
    fun aTamaraReminderForAnOrderNeverSeenBecomesOnePayment() {
        val reminder = PayLaterSmsReader.read("Tamara", "دفعة قادمة بقيمة 75.50 SAR لطلبك من Test Books مستحقة خلال يومين", LocalDate.parse("2026-06-10"))!!
        val schedules = PayLaterSchedules.apply(emptyList(), reminder)
        val only = schedules.single()
        assertEquals("Test Books", only.name)
        assertEquals("2026-06-12", only.payments.single().dueDate.toString())
        assertEquals(sar("75.50"), only.payments.single().amount)
        assertEquals(schedules, PayLaterSchedules.apply(schedules, reminder))
    }

    @Test
    fun tabbyPurchase_theNumberOfPaymentsComesFromTheFirstDebit() {
        val body = "تم تأكيد عملية الشراء بقيمة 480.00 SAR من Test Shop. تتبع مدفوعاتك في تطبيق تابي"
        val four = tabby(body, "2026-05-10")
        assertEquals("Test Shop", four.name)
        assertEquals(sar("480.00"), four.total)
        assertFalse("expected until the first debit is seen", four.confirmed)

        // First debit is a quarter of the order: four payments, the first at the purchase and the rest monthly.
        val inFour = PaymentSchedules.states(listOf(four), listOf(debit("q", "120.00", "2026-05-10", "Tabby")), zone)
        assertEquals(listOf("2026-05-10", "2026-06-10", "2026-07-10", "2026-08-10"), inFour.map { it.payment.dueDate.toString() })
        assertTrue(inFour.all { it.amount == sar("120.00") && it.schedule.confirmed })
        assertEquals(listOf(true, false, false, false), inFour.map { it.paid })
        assertEquals(sar("360.00"), inFour.first().remaining)

        // First debit is a third of the order: three payments.
        val inThree = PaymentSchedules.states(listOf(four), listOf(debit("t", "160.00", "2026-05-10", "TABBY TEST")), zone)
        assertEquals(listOf("2026-05-10", "2026-06-10", "2026-07-10"), inThree.map { it.payment.dueDate.toString() })
        assertTrue(inThree.all { it.amount == sar("160.00") })
        assertEquals(sar("320.00"), inThree.first().remaining)
    }

    @Test
    fun tabbyReceivedPaymentClosesTheNearestPaymentOfThatAmountOnce() {
        val plan = tabby("تم تأكيد عملية الشراء بقيمة 480.00 SAR من Test Shop. تتبع مدفوعاتك في تطبيق تابي", "2026-05-10")
        val received = PayLaterSmsReader.read("Tabby", "لقد تلقينا سداد دفعتك بمقدار 120.00 SAR. شكراً لك", LocalDate.parse("2026-06-09"))!!
        val after = PayLaterSchedules.apply(listOf(plan), received).single()
        assertEquals(listOf(LocalDate.parse("2026-05-10"), LocalDate.parse("2026-06-09"), null, null), after.payments.map { it.markedPaidOn })
        // Read again: the next payment is a month away, so nothing else closes.
        assertEquals(after, PayLaterSchedules.apply(listOf(after), received).single())
        // Another amount closes nothing.
        val other = PayLaterSmsReader.read("Tabby", "لقد تلقينا سداد دفعتك بمقدار 55.00 SAR. شكراً لك", LocalDate.parse("2026-06-09"))!!
        assertEquals(listOf(plan), PayLaterSchedules.apply(listOf(plan), other))
    }

    @Test
    fun tabbyLongFinancingStatesItsTotalAndItsMonthlyInstallment() {
        val plan = tabby("تم تأكيد عملية الشراء من Tabby. نوع التمويل: مرابحة. إجمالي مبلغ التمويل: SAR 2,400.00. القسط الشهري: SAR 400.00. " +
            "رقم الحساب: 000. التاريخ: 2026-02-20", "2026-02-21")
        assertTrue(plan.confirmed)
        assertEquals(sar("2400.00"), plan.total)
        assertEquals(6, plan.payments.size)
        assertEquals("2026-03-20", plan.payments.first().dueDate.toString())
        assertEquals("2026-08-20", plan.payments.last().dueDate.toString())
        assertTrue(plan.payments.all { it.amount == sar("400.00") && it.markedPaidOn == null })
    }

    /** The service takes each payment from the card itself, so a debit message that never came says nothing about being late. */
    @Test
    fun aPayLaterDateThatPassedIsLateOnlyWhenTheServiceSaysSo() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", "2026-03-14")
        val today = LocalDate.parse("2026-04-24")
        fun states(schedule: PaymentSchedule, on: LocalDate = today) = PaymentSchedules.states(listOf(schedule), emptyList(), zone, since = on.minusDays(60), today = on)
        val period = com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(today)
        fun rows(schedule: PaymentSchedule) = CommitmentsOverviewBuilder.buildScheduleRows(states(schedule), period, Currency.SAR)

        assertEquals(listOf(false, true, false), states(plan).map { it.unseen })
        assertEquals(sar("300.00"), states(plan).first().remaining)
        assertEquals(CommitmentPaymentStatus.UNSEEN, rows(plan).single().status)
        // Neither owed, nor late, nor asked about.
        assertTrue(CommitmentDues.unique(rows(plan), today).isEmpty())
        assertTrue(com.baraa.masroof.application.credit.CommitmentPaymentAlerts.alerts(rows(plan), emptyList(), today).isEmpty())
        // Months later it is still not called paid.
        assertFalse(states(plan, LocalDate.parse("2026-07-24"))[1].paid)
        // One not due yet is as before.
        assertEquals(listOf(false, false, false), states(plan, LocalDate.parse("2026-04-14")).map { it.unseen })

        // The service writes that it is late: now it is, and it counts.
        val said = PayLaterSmsReader.read("Tamara", "دفعتك بقيمة 300.00 SAR لطلبك من Test Store متأخرة. سددها من التطبيق", LocalDate.parse("2026-04-18"))!!
        val late = PayLaterSchedules.apply(listOf(plan), said).single()
        assertEquals(LocalDate.parse("2026-04-18"), late.payments[1].saidLateOn)
        assertEquals(DueState.OVERDUE, CommitmentDues.unique(rows(late), today).single().state)
        assertEquals(sar("600.00"), states(late).first().remaining)
        assertEquals(listOf(late), PayLaterSchedules.apply(listOf(late), said))
        // Its debit arrives after all: paid.
        assertTrue(PaymentSchedules.states(listOf(late), listOf(debit("d", "300.00", "2026-04-20", "TAMARA")), zone, today = today)[1].paid)
        // It survives the file.
        val store = com.baraa.masroof.data.schedule.PaymentScheduleStore(java.io.File.createTempFile("schedules", ".json").apply { delete(); deleteOnExit() })
        store.put(late)
        assertEquals(late, store.all().single())
    }

    @Test
    fun onlyAWordAboutAPaymentThatPassedMakesItLate() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", "2026-03-14")
        fun after(body: String, day: String, sender: String = "Tamara", schedules: List<PaymentSchedule> = listOf(plan)): List<LocalDate?> {
            val message = PayLaterSmsReader.read(sender, body, LocalDate.parse(day)) ?: return emptyList()
            return PayLaterSchedules.apply(schedules, message).flatMap { schedule -> schedule.payments.map { it.saidLateOn } }.filterNotNull()
        }
        val day = LocalDate.parse("2026-04-17")
        for (body in listOf("لم نتمكن من خصم دفعتك بقيمة 300.00 SAR", "تذكير: دفعتك بقيمة 300.00 ر.س مستحقة", "Your payment of SAR 300.00 is overdue"))
            assertEquals(body, listOf(day), after(body, "2026-04-17"))
        for (body in listOf("سدد دفعتك لتجنب رسوم التأخير", "في حال تأخر دفعتك سيتم إيقاف حسابك", "تذكير: دفعتك القادمة بقيمة 300.00 SAR خلال يومين", "رمز التحقق 0000", "لم نتمكن من خصم دفعتك بقيمة 77.00 SAR"))
            assertEquals(body, emptyList<LocalDate>(), after(body, "2026-04-17"))
        // Before any date passed, or just before the next one, a reminder is about what is ahead.
        assertTrue(after("تذكير: دفعتك بقيمة 300.00 SAR مستحقة", "2026-04-12").isEmpty())
        assertTrue(after("تذكير: دفعتك بقيمة 300.00 SAR مستحقة", "2026-05-12").isEmpty())
        // Two orders fit: none is guessed.
        val other = plan.copy(id = "other", name = "Other Store")
        assertTrue(after("لم نتمكن من خصم دفعتك بقيمة 300.00 SAR", "2026-04-17", schedules = listOf(plan, other)).isEmpty())
    }

    @Test
    fun aLatePaymentTheServiceReceivedIsPaid() {
        val plan = tamara("تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", "2026-03-14")
        fun apply(schedules: List<PaymentSchedule>, body: String, day: String) =
            PayLaterSchedules.apply(schedules, requireNotNull(PayLaterSmsReader.read("Tamara", body, LocalDate.parse(day))) { body })
        val late = apply(listOf(plan), "لم نتمكن من خصم دفعتك بقيمة 300.00 SAR", "2026-04-17")
        assertEquals(LocalDate.parse("2026-04-17"), late.single().payments[1].saidLateOn)
        for (body in listOf("تلقينا سداد دفعتك المتأخرة", "تلقينا سداد دفعتك المتأخرة بمقدار 300.00 SAR", "We received your overdue payment of SAR 300.00")) {
            val paid = apply(late, body, "2026-04-20")
            assertEquals(body, listOf(LocalDate.parse("2026-03-14"), LocalDate.parse("2026-04-20"), null), paid.single().payments.map { it.markedPaidOn })
            assertEquals(body, paid, apply(paid, body, "2026-04-20"))
        }
        // Not received, or only what would happen: still late.
        for (body in listOf("لم يتم سداد دفعتك المتأخرة", "ما تلقينا سداد دفعتك المتأخرة"))
            assertTrue(body, PayLaterSmsReader.read("Tamara", body, LocalDate.parse("2026-04-20")) is PayLaterMessage.Late)
        assertNull(PayLaterSmsReader.read("Tamara", "إذا تم سداد دفعتك المتأخرة تجاهل الرسالة", LocalDate.parse("2026-04-20")))
    }

    @Test
    fun otherSendersAndOtherMessagesAreNotPayments() {
        val day = LocalDate.parse("2026-05-10")
        assertNull(PayLaterSmsReader.read("TestBank", "تأكيد دفعة مقسمة إلى 3\nالمتجر: X\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026", day))
        assertNull(PayLaterSmsReader.read("Tamara", "رمز التحقق 0000 لا تشاركه مع أحد", day))
        assertNull(PayLaterSmsReader.read("Tabby", "عرض خاص: تسوق الآن وادفع لاحقاً", day))
        assertNull(PayLaterSmsReader.read("Tamara", "تأكيد دفعة مقسمة إلى 3\nالمتجر: X\nالطلب: 0.00 SAR\nالتاريخ: 14/04/2026", day))
    }

    @Test
    fun intakeStoresAPlanOnce_andNeverThrows() {
        val stored = mutableListOf<PaymentSchedule>()
        var changes = 0
        val intake = PayLaterIntake(all = { stored.toList() }, put = { schedule ->
            stored.removeAll { it.id == schedule.id }
            stored += schedule
            true
        }, zoneId = zone, onChanged = { changes++ })
        val at = Instant.parse("2026-03-14T09:00:00Z")
        val body = "تأكيد دفعة مقسمة إلى 3\nالمتجر: Test Store\nالطلب: 900.00 SAR\nالتاريخ: 14/04/2026"
        assertTrue(intake.offer("Tamara", body, at))
        assertFalse("the history scan reads the same message again", intake.offer("Tamara", body, at))
        assertFalse(intake.offer("TestBank", "شراء بمبلغ 10 SAR", at))
        assertEquals(1, stored.size)
        assertEquals(1, changes)
    }

    private fun tamara(body: String, day: String) = plan("Tamara", body, day)

    private fun tabby(body: String, day: String) = plan("Tabby", body, day)

    private fun plan(sender: String, body: String, day: String): PaymentSchedule =
        (PayLaterSmsReader.read(sender, body, LocalDate.parse(day)) as PayLaterMessage.Plan).schedule

    private fun sar(value: String) = Money.of(value, Currency.SAR)

    private fun debit(id: String, amount: String, day: String, merchant: String) = FinancialTransaction(
        id = id, type = FinancialTransactionType.LOAN_REPAYMENT, amount = sar(amount),
        occurredAt = LocalDate.parse(day).atTime(12, 0).atZone(zone).toInstant(),
        sourceContainerId = "card:BANK_SNB:1111", destinationContainerId = null, merchant = merchant, counterparty = null,
        categoryId = null, linkedParsedEventIds = emptyList(),
    )
}
