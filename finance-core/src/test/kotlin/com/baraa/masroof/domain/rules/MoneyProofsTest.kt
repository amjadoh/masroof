package com.baraa.masroof.domain.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

/** Invented amounts, billers and banks. */
class MoneyProofsTest {
    private val zone = ZoneId.of("Asia/Riyadh")
    private val later = Instant.parse("2026-12-01T00:00:00Z")
    private fun at(value: String) = Instant.parse(value)
    private fun reading(at: String, remaining: String, change: String?) =
        CardLimitReading(at(at), BigDecimal(remaining), change?.let(::BigDecimal))
    private fun paid(biller: String, at: String, amount: String) = BillerPayment(biller, at(at), BigDecimal(amount))
    private fun debit(bank: String, at: String, amount: String) = FinancingDebit(bank, at(at), BigDecimal(amount))

    @Test
    fun aCodedRepaymentIsProvenOnlyWhenTheNextLimitIsHigherByExactlyThatAmount() {
        val code = at("2026-05-10T09:00:00Z")
        val before = reading("2026-05-09T09:00:00Z", "40.00", "-60.00")
        val spent = reading("2026-05-10T12:00:00Z", "310.00", "-30.00")
        assertTrue(CardLimitProof.provesRepayment(BigDecimal("300"), code, listOf(before, spent)))
        // Another amount, a cancelled code (the limit only fell), or no later message prove nothing.
        assertFalse(CardLimitProof.provesRepayment(BigDecimal("299.99"), code, listOf(before, spent)))
        assertFalse(CardLimitProof.provesRepayment(BigDecimal("300"), code, listOf(before, reading("2026-05-10T12:00:00Z", "10.00", "-30.00"))))
        assertFalse(CardLimitProof.provesRepayment(BigDecimal("300"), code, listOf(before)))
        // The next operation is in another currency: its effect on the limit is not stated.
        assertFalse(CardLimitProof.provesRepayment(BigDecimal("300"), code, listOf(before, reading("2026-05-10T12:00:00Z", "310.00", null))))
    }

    @Test
    fun messagesOfOneBurstMayArriveOutOfOrder() {
        val readings = listOf(reading("2026-05-09T09:00:00Z", "40.00", "-60.00"),
            reading("2026-05-10T09:03:00Z", "220.00", "-20.00"), reading("2026-05-10T09:03:01Z", "240.00", "-100.00"))
        assertTrue(CardLimitProof.provesRepayment(BigDecimal("300"), at("2026-05-10T09:00:00Z"), readings))
    }

    @Test
    fun aBillerIsLearnedAfterTheFinancingConsumedItsPaymentsExactlyInTwoMonths() {
        val payments = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-05-26T07:00:00Z", "1450.00"))
        val debits = listOf(debit("BANK_TESTFIN", "2026-04-01T00:10:00Z", "700.00"),
            // An installment, a late fee and the next installment: together what was paid.
            debit("BANK_TESTFIN", "2026-05-27T20:00:00Z", "690.00"), debit("BANK_TESTFIN", "2026-05-27T20:30:00Z", "60.00"),
            debit("BANK_TESTFIN", "2026-06-01T00:10:00Z", "700.00"))
        assertEquals(mapOf("905" to "BANK_TESTFIN"), FinancingBillerProof.find(payments, debits, zone, later))
        // One month may be chance, and so may the same month twice.
        assertTrue(FinancingBillerProof.find(payments.take(1), debits, zone, later).isEmpty())
        // A biller whose payments the debits do not add up to, or that came too long before them.
        assertTrue(FinancingBillerProof.find(payments.map { it.copy(amount = it.amount + BigDecimal("0.01")) }, debits, zone, later).isEmpty())
        assertTrue(FinancingBillerProof.find(payments.map { it.copy(at = it.at.minusSeconds(8 * 86_400L)) }, debits, zone, later).isEmpty())
    }

    @Test
    fun oneDebitProvesOnePaymentAndAPaymentNothingUsedSpeaksAgainstItsBiller() {
        val two = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-04-27T07:00:00Z", "700.00"))
        val debits = listOf(debit("BANK_TESTFIN", "2026-04-01T00:10:00Z", "700.00"), debit("BANK_TESTFIN", "2026-05-01T00:10:00Z", "700.00"))
        assertEquals(mapOf("905" to "BANK_TESTFIN"), FinancingBillerProof.find(two, debits, zone, later))
        // Two bills across a month's end and one debit after them: the debit belongs to one of them only.
        val close = listOf(paid("905", "2026-03-31T07:00:00Z", "700.00"), paid("905", "2026-04-01T07:00:00Z", "700.00"))
        assertTrue(FinancingBillerProof.find(close, listOf(debit("BANK_TESTFIN", "2026-04-02T00:10:00Z", "700.00")), zone, later).isEmpty())
        // A third payment no debit used: the biller is not (only) the financing's.
        assertTrue(FinancingBillerProof.find(two + paid("905", "2026-06-10T07:00:00Z", "55.00"), debits, zone, later).isEmpty())
        // Unless its days are not over yet.
        assertEquals(mapOf("905" to "BANK_TESTFIN"), FinancingBillerProof.find(two + paid("905", "2026-06-10T07:00:00Z", "55.00"), debits, zone, at("2026-06-12T00:00:00Z")))
        // Two billers with proof for one financing: neither.
        val both = two + two.map { it.copy(billerCode = "911", at = it.at.plusSeconds(60)) }
        val twice = debits + debits.map { it.copy(at = it.at.plusSeconds(60)) }
        assertTrue(FinancingBillerProof.find(both, twice, zone, later).isEmpty())
    }

    @Test
    fun aBillerThatFitsTwoFinancingsIsNotGuessed() {
        val payments = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-04-27T07:00:00Z", "700.00"))
        val debits = listOf("BANK_TESTFIN", "BANK_OTHERFIN").flatMap { bank ->
            listOf(debit(bank, "2026-04-01T00:10:00Z", "700.00"), debit(bank, "2026-05-01T00:10:00Z", "700.00"))
        }
        assertTrue(FinancingBillerProof.find(payments, debits, zone, later).isEmpty())
    }

    @Test
    fun fillingAWalletIsTheOwnersOwnMoney() {
        assertTrue(CashDepositPolicy.isCashDeposit("إضافة أموال لحسابك\nبـ:50.00 ر.س"))
        assertTrue(CashDepositPolicy.isCashDeposit("Adding money to account\nAmount: 50 SAR"))
        assertFalse(CashDepositPolicy.isCashDeposit("حوالة داخلية واردة\nبـ:50.00 ر.س"))
        assertEquals("6621", CashDepositPolicy.fillingCard("إضافة أموال لحسابك\nبـ:50.00 ر.س\nعبر:*6621\nفي:12/10/26 18:06"))
        assertEquals(null, CashDepositPolicy.fillingCard("إضافة أموال لحسابك\nبـ:50.00 ر.س"))
        assertEquals(null, CashDepositPolicy.fillingCard("حوالة داخلية واردة\nبـ:50.00 ر.س\nحساب:*6621"))
    }
}
