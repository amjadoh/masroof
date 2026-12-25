package com.baraa.masroof.presentation.notification

import com.baraa.masroof.presentation.dashboard.DashboardUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationCenterStateMapperTest {
    @Test
    fun theHomesPeriodIsTheOneTheNotificationsName() {
        val state = notificationCenterExternalState(DashboardUiState(periodLabel = "Aug 2026"))
        assertEquals("Aug 2026", state.periodLabel)
        assertEquals(0, state.excludedForeignCurrencyCount)
    }
}
