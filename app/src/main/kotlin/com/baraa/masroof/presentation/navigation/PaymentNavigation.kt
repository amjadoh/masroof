package com.baraa.masroof.presentation.navigation

import com.baraa.masroof.application.credit.CommitmentPaymentAlerts
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The page a tap on the payment notification asked for. */
object PaymentNavigation {
    private val mutable = MutableStateFlow<HomeDestination?>(null)
    internal val target = mutable.asStateFlow()

    /** [page] is what the notification carries; anything else opens nothing. */
    fun open(page: String) {
        mutable.value = when (page) {
            CommitmentPaymentAlerts.PAGE_CARDS -> HomeDestination.CardsSummary
            CommitmentPaymentAlerts.PAGE_OWED -> HomeDestination.CommitmentsSummary
            else -> return
        }
    }

    internal fun clear() { mutable.value = null }
}

/** Opens what a payment is of: its card, its loan, the bank of the account that is overdrawn, or the commitment itself. */
internal fun openWhatIsDue(row: CommitmentDashboardRow, openCard: (String?) -> Unit, openLoan: (String?) -> Unit, openBank: (String?) -> Unit,
    openCommitments: (SettingsDestination) -> Unit) {
    when (row.source) {
        CommitmentDashboardSource.CREDIT_CARD -> openCard(row.creditFacilityKey)
        CommitmentDashboardSource.LOAN -> openLoan(row.loanKey)
        CommitmentDashboardSource.ACCOUNT_OVERDRAFT -> openBank(row.accountKey?.substringBefore(':'))
        CommitmentDashboardSource.SCHEDULE -> openCommitments(SettingsDestination.MyCommitments)
        CommitmentDashboardSource.USER -> row.userCommitmentId?.let { openCommitments(SettingsDestination.CommitmentDetail(it)) }
    }
}
