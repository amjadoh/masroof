package com.baraa.masroof.testsupport

import com.baraa.masroof.application.dashboard.CardDueSource
import com.baraa.masroof.application.dashboard.CompanionDue
import com.baraa.masroof.application.dashboard.CreditCardBalanceSnapshot
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.dashboard.estimateCurrentOwed
import com.baraa.masroof.application.dashboard.resolveLatestStatementDue
import com.baraa.masroof.application.dashboard.withCompanionDues
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * One invented card in every state its due can be in, put together the way the dashboard does it. The bank's date, the
 * companion's own date and the day the running statement closes are three different days, so an amount that lands on the
 * wrong one is seen.
 */
internal class CardDueCases(val today: LocalDate) {
    val statementDate: LocalDate = today.plusDays(8)
    val companionDate: LocalDate = today.plusDays(12)
    val closingDay: LocalDate = today.plusDays(15)
    val lateDate: LocalDate = today.minusDays(5)
    val now: Instant = today.atTime(9, 0).toInstant(ZoneOffset.UTC)
    val bank = Bank("BANK_SAB")

    /** [parts] is what stands on a day, in order; [owed] is everything owed on the card, or a credit when negative. */
    data class Case(val name: String, val cards: CreditFacilitiesOverview, val parts: List<Pair<LocalDate, Money>>, val owed: BigDecimal) {
        val card: CreditFacilityOverview get() = cards.facilities.single()
    }

    /** [owed] is what the card's limit and balance say; null when no limit is saved for it. */
    fun cards(statement: String?, dated: LocalDate? = statementDate, boughtAfter: String = "0", paidSince: String = "0", owed: String?): CreditFacilitiesOverview {
        val issued = today.minusDays(20).atTime(9, 0).toInstant(ZoneOffset.UTC)
        val row = CreditCardDashboardRow(
            bank = bank, last4 = LAST4, statementSpendingNet = signed(boughtAfter), salaryPeriodSpendingNet = signed(boughtAfter), statementPeriodLabel = null,
            // What is left of the limit, as the bank last said it: it agrees with [owed].
            snapshot = CreditCardBalanceSnapshot(availableBalance = owed?.let { Money.of(LIMIT - BigDecimal(it), Currency.SAR) }, dueAmount = statement?.let(::money),
                dueDate = dated.takeIf { statement != null }, statementIssuedAt = issued.takeIf { statement != null }, updatedAt = issued, availableUpdatedAt = now),
            paymentsSinceStatement = money(paidSince),
        )
        val due = resolveLatestStatementDue(listOf(row))
        val facility = CreditFacilityOverview(
            bank = bank, primary = row, supplementaries = emptyList(), facilityDue = due, facilitySalaryPeriodSpending = signed(boughtAfter),
            facilityStatementSpending = signed(boughtAfter), aggregateStatementPeriodLabel = null, salaryPeriodLabel = null, currency = Currency.SAR,
            currentOwed = estimateCurrentOwed(due, listOf(row)),
        )
        val companion = owed?.let { mapOf(CardDueSource.key(row) to CompanionDue(signed(it), companionDate, closingDay)) }.orEmpty()
        return CreditFacilitiesOverview(listOf(facility), emptyList(), Currency.SAR).withCompanionDues(companion, now, today)
    }

    val all: List<Case> = listOf(
        Case("statement, and purchases after it", cards("700", boughtAfter = "200", owed = "900"),
            listOf(statementDate to money("700"), closingDay to money("200")), BigDecimal("900")),
        Case("statement, nothing bought after it", cards("700", owed = "700"), listOf(statementDate to money("700")), BigDecimal("700")),
        Case("statement partly paid, and purchases after it", cards("700", boughtAfter = "200", paidSince = "300", owed = "600"),
            listOf(statementDate to money("400"), closingDay to money("200")), BigDecimal("600")),
        Case("statement partly paid, nothing bought after it", cards("700", paidSince = "300", owed = "400"), listOf(statementDate to money("400")), BigDecimal("400")),
        Case("statement paid whole, and purchases after it", cards("700", boughtAfter = "200", paidSince = "700", owed = "200"),
            listOf(closingDay to money("200")), BigDecimal("200")),
        Case("statement paid whole", cards("700", paidSince = "700", owed = "0"), emptyList(), BigDecimal("0")),
        Case("statement past its date, and purchases after it", cards("700", dated = lateDate, boughtAfter = "200", owed = "900"),
            listOf(lateDate to money("700"), closingDay to money("200")), BigDecimal("900")),
        Case("statement past its date, nothing bought after it", cards("700", dated = lateDate, owed = "700"), listOf(lateDate to money("700")), BigDecimal("700")),
        Case("no statement", cards(null, owed = "900"), listOf(companionDate to money("900")), BigDecimal("900")),
        Case("a credit", cards("700", paidSince = "750", owed = "-50"), emptyList(), BigDecimal("-50")),
        Case("no limit, statement partly paid", cards("700", paidSince = "300", owed = null), listOf(statementDate to money("400")), BigDecimal("400")),
        Case("no limit, statement paid whole", cards("700", paidSince = "700", owed = null), emptyList(), BigDecimal("0")),
        // Money that came back after the statement lowers what is asked for, with no limit saved as with one.
        Case("no limit, money back after the statement", cards("700", boughtAfter = "-200", owed = null), listOf(statementDate to money("500")), BigDecimal("500")),
        Case("no limit, statement past its date", cards("700", dated = lateDate, paidSince = "300", owed = null), listOf(lateDate to money("400")), BigDecimal("400")),
    )

    companion object {
        const val LAST4 = "4321"
        val LIMIT: BigDecimal = BigDecimal("20000")
        fun money(value: String): Money = Money.of(value, Currency.SAR)
        fun signed(value: String) = SignedMoneyAmount(BigDecimal(value), Currency.SAR)

        /** One line a person can read, so a failure lists every case that went wrong at once. */
        fun text(parts: List<Pair<LocalDate?, Money>>): String =
            parts.joinToString(" + ") { (day, amount) -> "${amount.amount.toPlainString()} on ${day ?: "no day"}" }.ifEmpty { "nothing" }
    }
}
