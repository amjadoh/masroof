package com.baraa.masroof.domain.rules

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** A card message's remaining balance, at the moment it arrived. */
data class CardBalanceReading(val at: Instant, val remaining: BigDecimal)

/** What a recorded movement did to the card; [change] is null when its amount in riyals is not certain to the halala. */
data class CardBalanceEffect(val at: Instant, val change: BigDecimal?)

/** The balance fell by [amount] between two messages with nothing recorded that explains it. */
data class CardBalanceGap(val after: Instant, val until: Instant, val amount: BigDecimal)

/**
 * A bank that writes the remaining balance after every card operation also tells of the ones it sent no message for:
 * the next message starts lower than the last one ended. That is the bank's own figure, to the halala.
 *
 * It is believed only on a card whose messages otherwise add up (nearly every step, over many of them), between two
 * steps that add up themselves, once the days a late message may take have passed. A step whose order or amount is not
 * certain (messages of the same minutes, a foreign amount) says nothing, and a balance that rose is never explained here.
 */
object CardBalanceGaps {
    /** [com.baraa.masroof.domain.model.FinancialTransaction.categoryId] of a movement posted from this proof. */
    const val CATEGORY = "proof:card-balance"

    private const val STEPS = 30
    private val RELIABLE = BigDecimal("0.95")
    private val SMALLEST = BigDecimal.ONE
    private val EXACT = BigDecimal("0.01")
    private val SAME_MINUTES: Duration = Duration.ofMinutes(2)
    /** The day of the movement is known only when the two messages are this close. */
    private val LONGEST: Duration = Duration.ofDays(3)
    private val LATE_MESSAGE: Duration = Duration.ofDays(3)
    /** A hold that is released brings the same sum back within this long. */
    private val HOLD: Duration = Duration.ofDays(30)

    private class Step(val from: CardBalanceReading, val to: CardBalanceReading, val gap: BigDecimal?) {
        val clean: Boolean get() = gap != null && gap.abs() <= EXACT
    }

    fun find(readings: List<CardBalanceReading>, effects: List<CardBalanceEffect>, now: Instant): List<CardBalanceGap> {
        val ordered = readings.sortedBy { it.at }.distinct()
        if (ordered.size <= STEPS) return emptyList()
        val steps = ordered.zipWithNext { from, to ->
            val within = effects.filter { it.at.isAfter(from.at) && !it.at.isAfter(to.at) }
            val unordered = Duration.between(from.at, to.at) < SAME_MINUTES
            Step(from, to, if (unordered || within.any { it.change == null }) null
                else to.remaining - from.remaining - within.fold(BigDecimal.ZERO) { sum, it -> sum + it.change!! })
        }
        val usable = steps.filter { it.gap != null }
        if (usable.size < STEPS || BigDecimal(usable.count { it.clean }) < RELIABLE * BigDecimal(usable.size)) return emptyList()
        return usable.mapIndexedNotNull { index, step ->
            val gap = step.gap!!
            if (gap > -SMALLEST || Duration.between(step.from.at, step.to.at) > LONGEST || step.to.at.plus(LATE_MESSAGE).isAfter(now)) return@mapIndexedNotNull null
            if (usable.getOrNull(index - 1)?.clean != true || usable.getOrNull(index + 1)?.clean != true) return@mapIndexedNotNull null
            val cameBack = usable.any { it !== step && it.gap!!.compareTo(-gap) == 0 && Duration.between(step.to.at, it.to.at).abs() <= HOLD }
            if (cameBack) null else CardBalanceGap(step.from.at, step.to.at, -gap)
        }
    }
}
