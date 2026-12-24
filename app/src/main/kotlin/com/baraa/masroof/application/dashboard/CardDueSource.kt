package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Money
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A card's amount due from its companion (limit, installments, latest balance). Negative is a credit. */
data class CompanionDue(val amount: SignedMoneyAmount, val payBy: LocalDate,
    /** The day the running statement closes: what was bought since the last one is to be paid by then. */
    val closeOn: LocalDate = payBy)

/** Resolves [CompanionDue] per card, keyed `bankId:last4`. Cards without a limit are absent. */
fun interface CardDueSource {
    suspend fun dues(cards: List<CreditCardDashboardRow>): Map<String, CompanionDue>

    companion object {
        val NONE = CardDueSource { emptyMap() }

        fun key(row: CreditCardDashboardRow): String = "${row.bank.id}:${row.last4.trim()}"
    }
}

/** This long past its date a newer statement took its place, or the card is closed: it is not told as late any more. */
private const val STATEMENT_STANDS_DAYS = 31L

/**
 * Brings each facility's due in line with what is known today, with or without a companion for its primary card.
 *
 * What the bank's own statement asks for by its date is a figure of the bank: what is left of it stays on that date, also
 * after the date passed, and never moves to a later one. Everything owed beyond it was bought after the statement, so it
 * stands on its own, by the day the running one closes ([CreditFacilityOverview.beforeClose]). Only without a statement
 * that still stands is the whole amount one due, by the companion's own date. A credit becomes a zero due (settled) and a
 * negative current owed.
 *
 * [current] is false for a period that ended: what was paid after it is not in hand, so a date that passed is not late.
 */
internal fun CreditFacilitiesOverview.withCompanionDues(
    dues: Map<String, CompanionDue>,
    now: Instant,
    today: LocalDate = now.atZone(ZoneId.systemDefault()).toLocalDate(),
    current: Boolean = true,
): CreditFacilitiesOverview {
    val oldest = if (current) today.minusDays(STATEMENT_STANDS_DAYS) else today
    return copy(facilities = facilities.map { facility ->
        val companion = dues[CardDueSource.key(facility.primary)]?.takeIf { it.amount.currency == facility.currency }
        if (companion != null) facility.withCompanion(companion, now, oldest) else facility.withItsStatementOnly(oldest, current)
    })
}

private fun CreditFacilityOverview.withCompanion(companion: CompanionDue, now: Instant, oldest: LocalDate): CreditFacilityOverview {
    val owed = companion.amount.amount.max(BigDecimal.ZERO)
    val left = leftOfStatement().takeIf { facilityDue?.dueDate?.isBefore(oldest) == false }
        ?: return copy(facilityDue = StatementDueSnapshot(money(owed), now, companion.payBy), currentOwed = companion.amount, companionDue = companion)
    // The card's own balance is the last word: it may owe less than the statement less the payments the app saw.
    val rest = left.min(owed)
    val after = owed - rest
    return copy(
        facilityDue = if (rest < left) facilityDue?.copy(amount = money(rest), updatedAt = now) else facilityDue,
        statementLeft = money(rest),
        beforeClose = if (after.signum() > 0) StatementDueSnapshot(money(after), now, companion.closeOn) else null,
        currentOwed = companion.amount,
        companionDue = companion,
    )
}

/** No limit is saved, so what came after the statement has no day of its own; what is left of the statement is known. */
private fun CreditFacilityOverview.withItsStatementOnly(oldest: LocalDate, current: Boolean): CreditFacilityOverview {
    val left = leftOfStatement() ?: return this
    val passed = facilityDue?.dueDate?.isBefore(oldest) == true
    return when {
        !passed || current && left.signum() == 0 -> copy(statementLeft = money(left))
        current -> copy(facilityDue = null, currentOwed = null)
        else -> this
    }
}

/** What the last statement asks for less every payment since it; null when none is known in the card's currency. */
private fun CreditFacilityOverview.leftOfStatement(): BigDecimal? {
    val asked = facilityDue?.amount?.takeIf { it.currency == currency } ?: return null
    return allCards.fold(asked.amount) { left, card -> left - card.paymentsSinceStatement.amount }.max(BigDecimal.ZERO)
}

private fun CreditFacilityOverview.money(value: BigDecimal) = Money(value.setScale(Money.SCALE), currency)
