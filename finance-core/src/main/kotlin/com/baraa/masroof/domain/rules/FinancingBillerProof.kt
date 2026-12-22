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
 *
 * Two things explain a payment the debits did not use up in those days: its money left the financing bank's own account
 * another way first (cash drawn from it, a transfer), or it was paid well ahead and the next debits, weeks later, took
 * exactly it. That payment then says nothing either way, and the others must prove more: three exact ones, one of them made up of several debits, which an ordinary
 * bill of an installment's size cannot be. What is explained
 * away must stay the exception: fewer payments than those proven exactly.
 *
 * When payments to two billers fit the same debits, nothing tells which one fed them: neither is proven by them.
 */
object FinancingBillerProof {
    private val WINDOW: Duration = Duration.ofDays(7)
    private val WAITED: Duration = Duration.ofDays(31)
    private const val MONTHS = 2
    private const val EXACT_WHEN_EXPLAINED = 3

    /** Biller code to financing. [now] tells a payment nothing used up from one whose days are not over yet. */
    fun find(payments: List<BillerPayment>, debits: List<FinancingDebit>, zone: ZoneId, now: Instant,
        /** Money that left the financing bank's own account for anything but the financing. */
        otherOutflows: List<FinancingDebit> = emptyList()): Map<String, String> {
        val found = mutableListOf<Pair<String, String>>()
        for ((financing, rows) in debits.groupBy { it.financing }) {
            val free = rows.sortedBy { it.at }.toMutableList()
            val months = hashMapOf<String, MutableSet<YearMonth>>()
            val against = hashSetOf<String>()
            val explained = hashMapOf<String, Int>()
            val shared = hashSetOf<BillerPayment>()
            val exact = hashMapOf<String, Int>()
            val inParts = hashSetOf<String>()
            val outflows = otherOutflows.filter { it.financing == financing }
            for (payment in payments.sortedBy { it.at }) {
                if (payment in shared) continue
                val used = consumedExactly(payment, free)
                val rivals = if (used == null) emptyMap() else payments.filter { it.billerCode != payment.billerCode && it !in shared }
                    .associateWith { consumedExactly(it, free) }.filterValues { fits -> fits != null && fits.any(used::contains) }
                if (used != null && rivals.isNotEmpty()) {
                    for (each in rivals.keys + payment) {
                        shared += each
                        explained.merge(each.billerCode, 1, Int::plus)
                    }
                    free.removeAll(used.toSet() + rivals.values.flatMap { it.orEmpty() })
                } else if (used != null) {
                    free.removeAll(used)
                    months.getOrPut(payment.billerCode) { hashSetOf() } += YearMonth.from(payment.at.atZone(zone))
                    exact.merge(payment.billerCode, 1, Int::plus)
                    if (used.size > 1) inParts += payment.billerCode
                } else if (!now.isBefore(payment.at.plus(WINDOW))) {
                    // Paid well ahead: the money waited, and the very next debits took exactly it, before more was paid in.
                    val next = payments.filter { it.billerCode == payment.billerCode && it.at.isAfter(payment.at) }.minOfOrNull { it.at }
                    val waited = consumedExactly(payment, free, next?.let { minOf(WAITED, Duration.between(payment.at, it)) } ?: WAITED)
                    if (waited != null) free.removeAll(waited)
                    if (waited != null || leftAnotherWay(payment, free, outflows)) explained.merge(payment.billerCode, 1, Int::plus) else against += payment.billerCode
                }
            }
            // One financing has one way in: two billers with proof mean the amounts agree by chance somewhere.
            months.filterValues { it.size >= MONTHS }.keys.singleOrNull()?.takeIf { it !in against }
                ?.takeIf { it !in explained || explained.getValue(it) < exact.getValue(it) && exact.getValue(it) >= EXACT_WHEN_EXPLAINED && it in inParts }?.let { found += it to financing }
        }
        return found.groupBy({ it.first }, { it.second }).mapNotNull { (biller, financings) ->
            financings.singleOrNull()?.let { biller to it } }.toMap()
    }

    /** Within the payment's days, what the financing took and what left its account otherwise come to at least the payment. */
    private fun leftAnotherWay(payment: BillerPayment, debits: List<FinancingDebit>, outflows: List<FinancingDebit>): Boolean {
        fun within(rows: List<FinancingDebit>) = rows.filter { it.at.isAfter(payment.at) && !it.at.isAfter(payment.at.plus(WINDOW)) }
            .fold(BigDecimal.ZERO) { sum, it -> sum + it.amount }
        val left = within(outflows)
        return left.signum() > 0 && left + within(debits) >= payment.amount
    }

    /** The debits right after the payment, none skipped, when they reach exactly its amount. */
    private fun consumedExactly(payment: BillerPayment, debits: List<FinancingDebit>, window: Duration = WINDOW): List<FinancingDebit>? {
        var total = BigDecimal.ZERO
        val used = mutableListOf<FinancingDebit>()
        for (debit in debits) {
            if (!debit.at.isAfter(payment.at)) continue
            if (debit.at.isAfter(payment.at.plus(window))) return null
            total += debit.amount
            used += debit
            if (total.compareTo(payment.amount) == 0) return used
            if (total > payment.amount) return null
        }
        return null
    }
}
