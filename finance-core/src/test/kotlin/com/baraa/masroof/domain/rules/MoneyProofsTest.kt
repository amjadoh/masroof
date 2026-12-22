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
    fun aPaymentShortBecauseItsMoneyWasDrawnOutSaysNothingAndTheRestMustProveMore() {
        val bank = "BANK_TESTFIN"
        val payments = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-04-27T07:00:00Z", "700.00"),
            paid("905", "2026-05-26T07:00:00Z", "1300.00"), paid("905", "2026-06-07T07:00:00Z", "50.00"))
        val debits = listOf(debit(bank, "2026-04-01T00:10:00Z", "700.00"), debit(bank, "2026-05-01T00:10:00Z", "20.00"),
            debit(bank, "2026-05-27T00:10:00Z", "680.00"), debit(bank, "2026-05-27T00:20:00Z", "50.00"), debit(bank, "2026-06-01T00:10:00Z", "570.00"),
            debit(bank, "2026-06-07T19:00:00Z", "50.00"))
        val drawn = listOf(debit(bank, "2026-04-30T15:00:00Z", "690.00"))
        assertEquals(mapOf("905" to bank), FinancingBillerProof.find(payments, debits, zone, later, drawn))
        // One paid three weeks ahead is neutral too, and proves nothing by itself.
        val early = payments + paid("905", "2026-01-05T07:00:00Z", "700.00")
        val taken = debits + debit(bank, "2026-01-27T00:10:00Z", "700.00")
        assertEquals(mapOf("905" to bank), FinancingBillerProof.find(early, taken, zone, later, drawn))
        assertTrue(FinancingBillerProof.find(early, debits, zone, later, drawn).isEmpty())
        // Nothing explains the short one, or what was drawn does not make up for it, or it was another bank's cash.
        assertTrue(FinancingBillerProof.find(payments, debits, zone, later).isEmpty())
        assertTrue(FinancingBillerProof.find(payments, debits, zone, later, listOf(debit(bank, "2026-04-30T15:00:00Z", "300.00"))).isEmpty())
        assertTrue(FinancingBillerProof.find(payments, debits, zone, later, listOf(debit("BANK_OTHER", "2026-04-30T15:00:00Z", "690.00"))).isEmpty())
        // An ordinary bill of an installment's size, three months exact and one explained away, is still not the financing's.
        val ordinary = listOf("2026-02-26", "2026-03-27", "2026-04-27", "2026-05-27").map { paid("911", "${it}T07:00:00Z", "700.00") }
        val same = listOf("2026-03-01", "2026-04-01", "2026-06-01").map { debit(bank, "${it}T00:10:00Z", "700.00") } + debit(bank, "2026-05-01T00:10:00Z", "20.00")
        assertTrue(FinancingBillerProof.find(ordinary, same, zone, later, drawn).isEmpty())
    }

    private fun chain(vararg changed: Pair<Int, String>): List<CardBalanceReading> {
        var left = BigDecimal("5000")
        return (0..40).map { step ->
            left = left - BigDecimal.TEN - (changed.firstOrNull { it.first == step }?.second?.let(::BigDecimal) ?: BigDecimal.ZERO)
            CardBalanceReading(at("2026-03-01T09:00:00Z").plusSeconds(step * 36_000L), left)
        }
    }
    private val tens = (0..40).map { CardBalanceEffect(at("2026-03-01T09:00:00Z").plusSeconds(it * 36_000L), BigDecimal("-10")) }

    @Test
    fun aBalanceThatFellBetweenTwoMessagesTellsOfAMovementOnlyOnACardThatAddsUp() {
        val gap = CardBalanceGaps.find(chain(20 to "130"), tens, later).single()
        assertEquals(0, gap.amount.compareTo(BigDecimal("130")))
        assertEquals(at("2026-03-01T09:00:00Z").plusSeconds(19 * 36_000L), gap.after)
        // Known already, halalas, risen, a hold that came back, or two together.
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + CardBalanceEffect(gap.after.plusSeconds(600), BigDecimal("-130")), later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "0.13"), tens, later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "-130"), tens, later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130", 25 to "-130"), tens, later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130", 21 to "70"), tens, later).isEmpty())
        // A foreign amount in that step, a card whose messages often do not add up, too few of them, or too soon.
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + CardBalanceEffect(gap.after.plusSeconds(600), null), later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(5 to "3", 10 to "7", 15 to "9", 20 to "130"), tens, later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130").take(25), tens, later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens, gap.until.plusSeconds(86_400)).isEmpty())
    }

    private fun step(number: Int) = at("2026-03-01T09:00:00Z").plusSeconds(number * 36_000L)

    @Test
    fun aMovementWhoseMessageCameLaterIsNotAGap() {
        // The purchase of 130 happened in step 20 and its message arrived after three later ones.
        fun late(amount: String?, happened: Instant) = CardBalanceEffect(step(23).plusSeconds(600), amount?.let(::BigDecimal), happened)
        assertEquals(1, CardBalanceGaps.find(chain(20 to "130"), tens, later).size)
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + late("-130", step(19).plusSeconds(7_200)), later).isEmpty())
        // The bank's clock is a few minutes off the message's arrival.
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + late("-130", step(19).minusSeconds(300)), later).isEmpty())
        // Another sum, or one in another currency, still leaves the step unproven.
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + late("-90", step(19).plusSeconds(7_200)), later).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens + late(null, step(19).plusSeconds(7_200)), later).isEmpty())
        // One that happened days before explains nothing here.
        assertEquals(1, CardBalanceGaps.find(chain(20 to "130"), tens + CardBalanceEffect(step(3), BigDecimal.ZERO, step(2)), later).size)
    }

    @Test
    fun anUnsettledMomentOrAnUncertainNeighbourLeavesTheStepUnproven() {
        val inside = step(19).plusSeconds(7_200)
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens, later, listOf(inside)).isEmpty())
        assertTrue(CardBalanceGaps.find(chain(20 to "130"), tens, later, listOf(step(18).plusSeconds(7_200))).isEmpty())
        assertEquals(1, CardBalanceGaps.find(chain(20 to "130"), tens, later, listOf(step(5).plusSeconds(7_200))).size)
    }

    @Test
    fun twoMessagesOfOneSecondInTheOtherOrderMakeNoMovement() {
        // Purchases of 10 then 130 in the same second, their messages stored the other way round.
        val ordered = chain(21 to "120")
        val same = step(20)
        val swapped = ordered.toMutableList()
        swapped[20] = CardBalanceReading(same, ordered[21].remaining)
        swapped[21] = CardBalanceReading(same, ordered[20].remaining)
        val effects = tens.toMutableList()
        effects[21] = CardBalanceEffect(same, BigDecimal("-130"))
        assertTrue(CardBalanceGaps.find(swapped, effects, later).isEmpty())
    }

    @Test
    fun aLoweredLimitIsNotSpending() {
        assertTrue(CardBalanceGaps.find(chain(20 to "1000"), tens, later).isEmpty())
        assertEquals(1, CardBalanceGaps.find(chain(20 to "1001"), tens, later).size)
    }

    @Test
    fun aDebitThatFitsPaymentsToTwoBillersProvesNeither() {
        val bank = "BANK_TESTFIN"
        val debits = listOf(debit(bank, "2026-04-01T00:10:00Z", "700.00"), debit(bank, "2026-05-01T00:10:00Z", "700.00"))
        val one = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-04-27T07:00:00Z", "700.00"))
        assertEquals(mapOf("905" to bank), FinancingBillerProof.find(one, debits, zone, later))
        // The other biller was paid the same sum once, a day later: that month says nothing for either.
        assertTrue(FinancingBillerProof.find(one + paid("911", "2026-03-28T07:00:00Z", "700.00"), debits, zone, later).isEmpty())
        assertTrue(FinancingBillerProof.find(one + paid("911", "2026-03-26T07:00:00Z", "700.00"), debits, zone, later).isEmpty())
    }

    @Test
    fun explainedPaymentsMustBeFewerThanTheExactOnes() {
        val bank = "BANK_TESTFIN"
        val exact = listOf(paid("905", "2026-03-27T07:00:00Z", "700.00"), paid("905", "2026-04-27T07:00:00Z", "700.00"), paid("905", "2026-05-27T07:00:00Z", "760.00"))
        val debits = listOf(debit(bank, "2026-04-01T00:10:00Z", "700.00"), debit(bank, "2026-05-01T00:10:00Z", "700.00"),
            debit(bank, "2026-05-28T00:10:00Z", "60.00"), debit(bank, "2026-06-01T00:10:00Z", "700.00"))
        val short = listOf("2026-07-05", "2026-08-05", "2026-09-05").map { paid("905", "${it}T07:00:00Z", "300.00") to debit(bank, "${it}T12:00:00Z", "300.00") }
        fun with(count: Int) = FinancingBillerProof.find(exact + short.take(count).map { it.first }, debits, zone, later, short.take(count).map { it.second })
        assertEquals(mapOf("905" to bank), with(2))
        assertTrue(with(3).isEmpty())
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
