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
 *
 * A debit proves one payment only. A payment to the biller that no debits used up speaks against it, so the biller is
 * not learned; so do two billers that both seem to feed one financing, or one that fits two. Those stay the user's.
 */
object FinancingBillerProof {
    private val WINDOW: Duration = Duration.ofDays(7)
    private const val MONTHS = 2

    /** Biller code to financing. [now] tells a payment nothing used up from one whose days are not over yet. */
    fun find(payments: List<BillerPayment>, debits: List<FinancingDebit>, zone: ZoneId, now: Instant): Map<String, String> {
        val found = mutableListOf<Pair<String, String>>()
        for ((financing, rows) in debits.groupBy { it.financing }) {
            val free = rows.sortedBy { it.at }.toMutableList()
            val months = hashMapOf<String, MutableSet<YearMonth>>()
            val against = hashSetOf<String>()
            for (payment in payments.sortedBy { it.at }) {
                val used = consumedExactly(payment, free)
                if (used != null) {
                    free.removeAll(used)
                    months.getOrPut(payment.billerCode) { hashSetOf() } += YearMonth.from(payment.at.atZone(zone))
                } else if (!now.isBefore(payment.at.plus(WINDOW))) against += payment.billerCode
            }
            // One financing has one way in: two billers with proof mean the amounts agree by chance somewhere.
            months.filterValues { it.size >= MONTHS }.keys.singleOrNull()?.takeIf { it !in against }?.let { found += it to financing }
        }
        return found.groupBy({ it.first }, { it.second }).mapNotNull { (biller, financings) ->
            financings.singleOrNull()?.let { biller to it } }.toMap()
    }

    /** The debits right after the payment, none skipped, when they reach exactly its amount. */
    private fun consumedExactly(payment: BillerPayment, debits: List<FinancingDebit>): List<FinancingDebit>? {
        var total = BigDecimal.ZERO
        val used = mutableListOf<FinancingDebit>()
        for (debit in debits) {
            if (!debit.at.isAfter(payment.at)) continue
            if (debit.at.isAfter(payment.at.plus(WINDOW))) return null
            total += debit.amount
            used += debit
            if (total.compareTo(payment.amount) == 0) return used
            if (total > payment.amount) return null
        }
        return null
    }
}
