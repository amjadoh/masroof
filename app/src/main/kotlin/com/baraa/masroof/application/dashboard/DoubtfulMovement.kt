package com.baraa.masroof.application.dashboard

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Money a bank message named that the app could not read completely ("مشكوك"). It is counted so the totals stay
 * close to the bank's: left out, every unread purchase made spending look smaller and the balance larger.
 * It is not a posted transaction; once its message reads completely the real transaction replaces it.
 */
data class DoubtfulMovement(
    val id: String,
    val amount: Money,
    /** Money in (deposit, incoming transfer, refund); otherwise money out. */
    val incoming: Boolean,
    val occurredAt: Instant,
    val bankId: String?,
    /** Account digits the message named, when it named any. */
    val accountLast4: String? = null,
    /**
     * A move between the owner's own account and card (a deposit from his credit card), or a debt the bank named
     * being settled (a card repayment, a financing installment): it moves the account's balance but is neither
     * income nor spending, so the month's totals leave it out.
     */
    val ownMove: Boolean = false,
    /** Bought with a credit or a prepaid card, or returned to it: it is spending, but no account's money moved. */
    val offAccount: Boolean = false,
    /** Given back to him: it lowers the month's spending, as a refund that was read does, and is no income. */
    val returned: Boolean = false,
)

/** Read-only source of the doubtful movements still standing; the dashboard never writes it. */
fun interface DoubtfulMovementSource {
    suspend fun standing(): List<DoubtfulMovement>

    companion object {
        val NONE = DoubtfulMovementSource { emptyList() }
    }
}

object DoubtfulMovements {
    /** Total SAR whose reading is doubtful, in and out together; null when there is none. */
    fun total(movements: List<DoubtfulMovement>): Money? = movements.filter { it.amount.currency == Currency.SAR }
        .takeIf { it.isNotEmpty() }?.fold(Money.zero(Currency.SAR)) { total, it -> total + it.amount }

    /** Adds the period's doubtful SAR movements to its in and out totals. */
    fun addTo(month: MonthFlow, movements: List<DoubtfulMovement>, start: LocalDate, endExclusive: LocalDate, zoneId: ZoneId): MonthFlow {
        val mine = movements.filter {
            val day = it.occurredAt.atZone(zoneId).toLocalDate()
            !it.ownMove && it.amount.currency == Currency.SAR && !day.isBefore(start) && day.isBefore(endExclusive)
        }
        if (mine.isEmpty()) return month
        fun sum(which: (DoubtfulMovement) -> Boolean) = mine.filter(which).fold(BigDecimal.ZERO) { total, it -> total + it.amount.amount }
        return month.plusIncome(MonthItem.DOUBTFUL to sum { it.incoming && !it.returned })
            .plusSpending(MonthItem.DOUBTFUL to sum { !it.incoming }, MonthItem.RETURNED to sum { it.incoming && it.returned }.negate())
    }

    /**
     * Moves each balance by the doubtful movements of its account since its reference instant. The account is the
     * one the message named, or the bank's only account with a balance; a movement that fits no single account
     * moves none (it still counts in the month's totals), and neither does what a credit or a prepaid card paid.
     */
    fun applyTo(balances: List<AccountBalance>, movementStart: Map<String, Instant>, movements: List<DoubtfulMovement>,
        zoneId: ZoneId = ZoneId.systemDefault()): List<AccountBalance> {
        if (movements.isEmpty() || balances.isEmpty()) return balances
        val delta = hashMapOf<String, BigDecimal>()
        val latest = hashMapOf<String, LocalDate>()
        for (movement in movements) {
            if (movement.offAccount) continue
            val inBank = balances.filter { it.bank.id == movement.bankId && it.balance.currency == movement.amount.currency }
            val named = movement.accountLast4?.let { digits -> inBank.filter { sameAccount(it.maskedNumber, digits) } }.orEmpty()
            val target = named.singleOrNull() ?: inBank.singleOrNull()?.takeIf { movement.accountLast4 == null } ?: continue
            val key = "${target.bank.id}:${target.maskedNumber}"
            if (movementStart[key]?.let { movement.occurredAt.isBefore(it) } != false) continue
            delta.merge(key, if (movement.incoming) movement.amount.amount else movement.amount.amount.negate(), BigDecimal::add)
            latest.merge(key, movement.occurredAt.atZone(zoneId).toLocalDate(), ::maxOf)
        }
        return balances.map { balance ->
            val change = delta["${balance.bank.id}:${balance.maskedNumber}"] ?: return@map balance
            balance.copy(
                movementSinceOpening = SignedMoneyAmount(balance.movementSinceOpening.amount.add(change), balance.movementSinceOpening.currency),
                includesDoubtful = true,
                lastMovement = listOfNotNull(balance.lastMovement, latest["${balance.bank.id}:${balance.maskedNumber}"]).maxOrNull(),
            )
        }
    }

    private fun sameAccount(masked: String, digits: String): Boolean {
        val a = masked.filter(Char::isDigit)
        val b = digits.filter(Char::isDigit)
        return a.isNotEmpty() && b.isNotEmpty() && (a.endsWith(b) || b.endsWith(a))
    }
}
