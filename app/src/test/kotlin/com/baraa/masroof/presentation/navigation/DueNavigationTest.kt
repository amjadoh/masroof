package com.baraa.masroof.presentation.navigation

import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a tap on a payment opens, from the home and from the page of them all. Invented accounts. */
class DueNavigationTest {
    private fun opened(source: CommitmentDashboardSource, change: CommitmentDashboardRow.() -> CommitmentDashboardRow = { this }): List<Any?> {
        val opened = mutableListOf<Any?>()
        openWhatIsDue(CommitmentDashboardRow("key", source, "name", Money.of("100", Currency.SAR), null, CommitmentPaymentStatus.UNPAID).change(),
            openCard = { opened += "card" to it }, openLoan = { opened += "loan" to it }, openBank = { opened += "bank" to it }, openCommitments = { opened += it })
        return opened
    }

    @Test fun anOverdrawnAccountOpensItsBank() =
        assertEquals(listOf("bank" to "BANK_TEST"), opened(CommitmentDashboardSource.ACCOUNT_OVERDRAFT) { copy(accountKey = "BANK_TEST:1234") })

    @Test fun everyOtherPaymentOpensWhatItIsOf() {
        assertEquals(listOf("card" to "BANK_TEST:8888"), opened(CommitmentDashboardSource.CREDIT_CARD) { copy(creditFacilityKey = "BANK_TEST:8888") })
        assertEquals(listOf("loan" to "loan-1"), opened(CommitmentDashboardSource.LOAN) { copy(loanKey = "loan-1") })
        assertEquals(listOf(SettingsDestination.MyCommitments), opened(CommitmentDashboardSource.SCHEDULE))
        assertEquals(listOf(SettingsDestination.CommitmentDetail("mine")), opened(CommitmentDashboardSource.USER) { copy(userCommitmentId = "mine") })
        assertEquals(emptyList<Any?>(), opened(CommitmentDashboardSource.USER))
    }
}
