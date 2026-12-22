package com.baraa.masroof.application.export

import com.baraa.masroof.application.dashboard.CardGlance
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.application.dashboard.DashboardOverview
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.model.Bank
import java.math.BigDecimal

/** The export's cards, loans and installments, taken from a loaded dashboard so both show the same figures. */
object FinanceExportExtras {
    fun from(overview: DashboardOverview, limitOf: (Bank, String) -> Long?): FinanceExport.Extras {
        val facilities = overview.creditFacilities.facilities.associateBy { it.bank.id to it.primaryLast4 }
        val cards = MoneyAtAGlance.cards(overview.creditFacilities).map { card ->
            card(card, limitOf(card.bank, card.last4), facilities[card.bank.id to card.last4]?.companionDue?.payBy)
        }
        val loans = overview.loansOverview?.loans.orEmpty().map { loan ->
            FinanceExport.Loan(
                bankId = loan.bank.id, type = loan.loanType.name, label = loan.displayLabel,
                remaining = loan.remainingBalance?.takeIf { it.currency == Currency.SAR }?.amount?.let(::halalas),
                installment = loan.latestInstallmentAmount?.takeIf { it.currency == Currency.SAR }?.amount?.let(::halalas),
                asOf = loan.remainingBalanceAsOf ?: loan.latestInstallmentAsOf,
            )
        }
        // The unpaid copy of a row wins over a paid copy of it from the next period.
        val installments = (overview.commitmentsOverview.rows + overview.nextPeriodCommitmentRows)
            .filter { it.source == CommitmentDashboardSource.LOAN || it.source == CommitmentDashboardSource.SCHEDULE }
            // One with no sign either way is not claimed as unpaid.
            .filter { it.amount.currency == Currency.SAR && it.status != CommitmentPaymentStatus.UNSEEN }
            .sortedBy { it.status != CommitmentPaymentStatus.UNPAID }.distinctBy { it.key }
            .sortedWith(compareBy<CommitmentDashboardRow>({ it.expectedDate == null }, { it.expectedDate }, { it.key }))
            .map { row ->
                FinanceExport.Installment(
                    id = row.key, source = if (row.source == CommitmentDashboardSource.LOAN) "loan" else "schedule",
                    name = row.displayName, amount = halalas(row.amount.amount), dueDate = row.expectedDate,
                    number = row.installmentNumber, count = row.installmentCount,
                    remaining = row.scheduleRemaining?.amount?.let(::halalas),
                    paid = row.status == CommitmentPaymentStatus.PAID,
                )
            }
        return FinanceExport.Extras(cards, loans, installments)
    }

    /** What is due is a statement's own figure; before one, the glance shows all that is owed, which is not due yet. */
    internal fun card(card: CardGlance, limit: Long?, payBy: java.time.LocalDate?) = FinanceExport.Card(
        bankId = card.bank.id, last4 = card.last4, limit = limit,
        due = card.dueAmount?.takeIf { card.dueConfirmed && it.currency == Currency.SAR }?.amount?.let(::halalas),
        dueDate = card.dueDate ?: payBy,
    )

    private fun halalas(amount: BigDecimal): Long = amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact()
}
