package com.baraa.masroof.domain.rules

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** A bill the owner paid from another bank: which biller, when and how much. */
data class BillerPayment(val billerCode: String, val at: Instant, val amount: BigDecimal)

/** An installment or a late fee a financing took from its own account. */
data class FinancingDebit(val financing: String, val at: Instant, val amount: BigDecimal)

/**
 * Finds the biller through which the owner feeds a financing in another bank. A biller number alone says nothing, and
 * one equal amount may be chance. The proof is the money itself, twice: in two different months a payment to that
 * biller was followed within days by the financing's next debits, adding up to exactly what was paid.
 */
object FinancingBillerProof {
    private val WINDOW: Duration = Duration.ofDays(7)
    private const val MONTHS = 2

    /** Biller code to financing. A biller that fits two financings is left out. */
    fun find(payments: List<BillerPayment>, debits: List<FinancingDebit>, zone: ZoneId): Map<String, String> {
        val byFinancing = debits.groupBy { it.financing }.mapValues { (_, rows) -> rows.sortedBy { it.at } }
        val months = hashMapOf<Pair<String, String>, MutableSet<YearMonth>>()
        for (payment in payments) for ((financing, rows) in byFinancing) {
            if (consumedExactly(payment, rows)) months.getOrPut(payment.billerCode to financing) { hashSetOf() } +=
                YearMonth.from(payment.at.atZone(zone))
        }
        return months.filterValues { it.size >= MONTHS }.keys.groupBy({ it.first }, { it.second })
            .mapNotNull { (biller, financings) -> financings.singleOrNull()?.let { biller to it } }.toMap()
    }

    /** The debits right after the payment, none skipped, reach exactly its amount. */
    private fun consumedExactly(payment: BillerPayment, debits: List<FinancingDebit>): Boolean {
        var total = BigDecimal.ZERO
        for (debit in debits) {
            if (!debit.at.isAfter(payment.at)) continue
            if (debit.at.isAfter(payment.at.plus(WINDOW))) return false
            total += debit.amount
            if (total.compareTo(payment.amount) == 0) return true
            if (total > payment.amount) return false
        }
        return false
    }
}
