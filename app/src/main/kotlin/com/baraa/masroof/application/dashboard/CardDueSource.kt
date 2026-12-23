package com.baraa.masroof.application.dashboard

import java.time.LocalDate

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

/**
 * Brings each facility's due in line with its primary card's companion. A credit becomes a zero due (settled) and a
 * negative current owed.
 *
 * What the bank's own statement asks for by its date is a figure of the bank, and it stays that figure on that date.
 * Everything owed beyond it was bought after the statement: the bank asks for it on a later statement, so it stands on
 * its own, by the day the running one closes ([CreditFacilityOverview.beforeClose]). Only without a statement still
 * ahead is the whole amount one due.
 */
internal fun CreditFacilitiesOverview.withCompanionDues(
    dues: Map<String, CompanionDue>,
    now: java.time.Instant,
    today: LocalDate = now.atZone(java.time.ZoneId.systemDefault()).toLocalDate(),
): CreditFacilitiesOverview {
    if (dues.isEmpty()) return this
    return copy(facilities = facilities.map { facility ->
        val due = dues[CardDueSource.key(facility.primary)] ?: return@map facility
        if (due.amount.currency != facility.currency) return@map facility
        fun money(value: java.math.BigDecimal) = com.baraa.masroof.core.money.Money(value.setScale(com.baraa.masroof.core.money.Money.SCALE), due.amount.currency)
        val owed = due.amount.amount.max(java.math.BigDecimal.ZERO)
        val statement = facility.facilityDue?.takeIf { it.amount.currency == due.amount.currency && it.dueDate?.isBefore(today) == false }
        val paid = facility.allCards.fold(java.math.BigDecimal.ZERO) { sum, card -> sum + card.paymentsSinceStatement.amount }
        val left = statement?.amount?.amount?.subtract(paid)?.max(java.math.BigDecimal.ZERO)
        if (left != null && owed > left) return@map facility.copy(currentOwed = due.amount, companionDue = due, statementLeft = money(left),
            beforeClose = StatementDueSnapshot(money(owed - left), now, due.closeOn))
        facility.copy(facilityDue = StatementDueSnapshot(money(owed), now, due.payBy), currentOwed = due.amount, companionDue = due)
    })
}
