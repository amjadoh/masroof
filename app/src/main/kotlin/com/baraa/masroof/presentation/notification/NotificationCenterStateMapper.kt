package com.baraa.masroof.presentation.notification

import com.baraa.masroof.presentation.dashboard.DashboardUiState

fun notificationCenterExternalState(dashboardState: DashboardUiState): NotificationCenterExternalState =
    NotificationCenterExternalState(
        periodLabel = dashboardState.periodLabel,
        excludedForeignCurrencyCount = dashboardState.summary?.excludedOtherCurrencyCount ?: 0,
    )
