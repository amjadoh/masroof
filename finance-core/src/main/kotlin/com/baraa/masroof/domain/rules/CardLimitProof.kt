package com.baraa.masroof.domain.rules

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * What one message says about a credit card: its remaining limit after the operation, and what the operation did to it
 * (a purchase lowers it, a repayment or a refund raises it). [change] is null when the message does not say it in riyals.
 */
data class CardLimitReading(val at: Instant, val remaining: BigDecimal, val change: BigDecimal?)

/**
 * A bank may send only the one-time code for a card repayment and never the message that it went through. The card
 * itself then tells: its next message states a remaining limit that is higher by exactly the coded amount. Limit
 * before + repayment + the next operation = the limit that next message states, to the halala. Without that the code
 * alone proves nothing: it may have been cancelled.
 */
object CardLimitProof {
    /** [com.baraa.masroof.domain.model.FinancialTransaction.categoryId] of a repayment posted from this proof. */
    const val CATEGORY = "proof:card-limit"

    /** Messages of one burst arrive out of order, so any of them may be the first operation after the repayment. */
    private val BURST: Duration = Duration.ofMinutes(2)

    fun provesRepayment(amount: BigDecimal, codeAt: Instant, readings: List<CardLimitReading>): Boolean {
        if (amount.signum() <= 0) return false
        val ordered = readings.sortedBy { it.at }
        val last = ordered.lastOrNull { !it.at.isAfter(codeAt) } ?: return false
        val first = ordered.firstOrNull { it.at.isAfter(codeAt) } ?: return false
        val before = ordered.filter { !it.at.isAfter(codeAt) && it.at >= last.at.minus(BURST) }
        val after = ordered.filter { it.at.isAfter(codeAt) && it.at <= first.at.plus(BURST) }
        fun fits(extra: BigDecimal) = before.any { old -> after.any { new ->
            new.change != null && (old.remaining + extra + new.change).compareTo(new.remaining) == 0
        } }
        // When the limits already agree without the repayment, nothing is missing.
        return fits(amount) && !fits(BigDecimal.ZERO)
    }
}
