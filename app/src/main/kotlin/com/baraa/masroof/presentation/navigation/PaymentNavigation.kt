package com.baraa.masroof.presentation.navigation

import com.baraa.masroof.application.credit.CommitmentPaymentAlerts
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
