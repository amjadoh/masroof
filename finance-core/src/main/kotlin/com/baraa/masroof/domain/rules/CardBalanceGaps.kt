package com.baraa.masroof.domain.rules

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** A card message's remaining balance, at the moment it arrived. */
data class CardBalanceReading(val at: Instant, val remaining: BigDecimal)

/**
 * What a recorded movement did to the card; [change] is null when its amount in riyals is not certain to the halala.
 * [at] places it among the messages (its own message's arrival); [occurredAt] is when it happened, which a message
 * that arrived late still tells.
 */
data class CardBalanceEffect(val at: Instant, val change: BigDecimal?, val occurredAt: Instant = at)

/** The balance fell by [amount] between two messages with nothing recorded that explains it. */
data class CardBalanceGap(val after: Instant, val until: Instant, val amount: BigDecimal)

/**
 * A bank that writes the remaining balance after every card operation also tells of the ones it sent no message for:
 * the next message starts lower than the last one ended. That is the bank's own figure, to the halala.
 *
 * It is believed only on a card whose messages otherwise add up (nearly every step, over many of them), between two
 * steps that add up themselves, once the days a late message may take have passed. A step whose order or amount is not
 * certain (messages of the same minutes, a foreign amount) says nothing, and a balance that rose is never explained here.
 *
 * Anything else that could have moved the balance in those hours leaves the step unproven: a movement of this card whose
 * message came later, a message of the bank that names money and became no movement, another card that may share the
 * limit, words about the limit itself. So does a round fall of the size limits are changed by. What is not proven is
 * not recorded.
 */
object CardBalanceGaps {
    /** [com.baraa.masroof.domain.model.FinancialTransaction.categoryId] of a movement posted from this proof. */
    const val CATEGORY = "proof:card-balance"

    private const val STEPS = 30
    private val RELIABLE = BigDecimal("0.95")
    private val SMALLEST = BigDecimal.ONE
    private val EXACT = BigDecimal("0.01")
    private val SAME_MINUTES: Duration = Duration.ofMinutes(2)
    /** A bank's clock and the message's arrival differ by this much at most. */
    private val FEW_MINUTES: Duration = Duration.ofMinutes(10)
    /** The day of the movement is known only when the two messages are this close. */
    private val LONGEST: Duration = Duration.ofDays(3)
    private val LATE_MESSAGE: Duration = Duration.ofDays(3)
    /** A hold that is released brings the same sum back within this long. */
    private val HOLD: Duration = Duration.ofDays(30)
    /** Banks set a card's limit in steps of this: a fall of whole ones may be the limit, not spending. */
    private val LIMIT_STEP = BigDecimal("500")

    private class Step(val from: CardBalanceReading, val to: CardBalanceReading, val gap: BigDecimal?) {
        val clean: Boolean get() = gap != null && gap.abs() <= EXACT
    }

    fun find(readings: List<CardBalanceReading>, effects: List<CardBalanceEffect>, now: Instant,
        /** Moments at which something the messages do not settle may have moved the balance. */
        unsettled: List<Instant> = emptyList()): List<CardBalanceGap> {
        val ordered = readings.sortedBy { it.at }.distinct()
        if (ordered.size <= STEPS) return emptyList()
        val steps = ordered.zipWithNext { from, to ->
            val within = effects.filter { it.at.isAfter(from.at) && !it.at.isAfter(to.at) }
            val unordered = Duration.between(from.at, to.at) < SAME_MINUTES
            val open = unsettled.any { !it.isBefore(from.at.minus(SAME_MINUTES)) && !it.isAfter(to.at.plus(SAME_MINUTES)) }
            Step(from, to, if (unordered || open || within.any { it.change == null }) null
                else to.remaining - from.remaining - within.fold(BigDecimal.ZERO) { sum, it -> sum + it.change!! })
        }
        val usable = steps.filter { it.gap != null }
        if (usable.size < STEPS || BigDecimal(usable.count { it.clean }) < RELIABLE * BigDecimal(usable.size)) return emptyList()
        // Neighbours are the steps right before and after, uncertain ones included: one of those proves nothing.
        return steps.mapIndexedNotNull { index, step ->
            val gap = step.gap ?: return@mapIndexedNotNull null
            if (gap > -SMALLEST || Duration.between(step.from.at, step.to.at) > LONGEST || step.to.at.plus(LATE_MESSAGE).isAfter(now)) return@mapIndexedNotNull null
            if (steps.getOrNull(index - 1)?.clean != true || steps.getOrNull(index + 1)?.clean != true) return@mapIndexedNotNull null
            if (gap.remainder(LIMIT_STEP).signum() == 0 || toldLater(step, -gap, effects)) return@mapIndexedNotNull null
            val cameBack = usable.any { it !== step && it.gap!!.compareTo(-gap) == 0 && Duration.between(step.to.at, it.to.at).abs() <= HOLD }
            if (cameBack) null else CardBalanceGap(step.from.at, step.to.at, -gap)
        }
    }

    /** A movement placed elsewhere, because its message came late or early, that happened inside [step]: of [amount], or well inside it. */
    private fun toldLater(step: Step, amount: BigDecimal, effects: List<CardBalanceEffect>): Boolean = effects.any { effect ->
        val placedHere = !effect.at.isBefore(step.from.at) && !effect.at.isAfter(step.to.at)
        fun happenedWithin(margin: Duration) = !effect.occurredAt.isBefore(step.from.at.minus(margin)) && !effect.occurredAt.isAfter(step.to.at.plus(margin))
        !placedHere && (happenedWithin(SAME_MINUTES.negated()) ||
            happenedWithin(FEW_MINUTES) && (effect.change == null || (effect.change.abs() - amount).abs() <= EXACT))
    }
}
