package com.baraa.masroof.application.analytics

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.credit.CommitmentPaymentAlerts
import com.baraa.masroof.application.dashboard.CommitmentDashboardRow
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentPaymentStatus
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.analytics.AnalysisPreferencesRow
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The owner's switch and number of days are what the payment reminders read, and nothing takes a reminder away but them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReminderDaysTest {
    private val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "reminder-days")

    private fun settings(body: suspend (AnalyticsWorkflow) -> Unit) = runBlocking {
        val container = AppContainer(context)
        val workflow = AnalyticsWorkflow(container, context)
        try {
            body(workflow)
        } finally {
            workflow.close()
            container.close()
        }
    }

    @Test
    fun hisSettingDecidesAndTheDefaultStandsWhereThereIsNone() = settings { workflow ->
        assertEquals("nothing saved yet", 3, workflow.reminderDays())
        workflow.updatePreferences(AnalysisPreferencesRow(reminderDays = 7))
        assertEquals(7, workflow.reminderDays())
        workflow.updatePreferences(AnalysisPreferencesRow(dueAlerts = false, reminderDays = 7))
        assertNull("he turned reminders off", workflow.reminderDays())
        workflow.close()
        assertEquals("a setting that cannot be read loses no reminder", 3, workflow.reminderDays())
    }

    @Test
    fun turningThemOffTakesTheOneOnTheScreenAwayAtOnce() = settings { workflow ->
        val today = LocalDate.parse("2026-12-27")
        CommitmentPaymentAlerts.publish(context, emptyList(), listOf(CommitmentDashboardRow("one", CommitmentDashboardSource.USER, "النادي",
            Money.of("250", Currency.SAR), today, CommitmentPaymentStatus.UNPAID)), emptyList(), today, daysBefore = 3)
        fun onScreen() = context.getSystemService(NotificationManager::class.java).activeNotifications.size
        assertEquals(1, onScreen())
        workflow.updatePreferences(AnalysisPreferencesRow(reminderDays = 7))
        assertEquals("another number of days changes nothing on the screen", 1, onScreen())
        workflow.updatePreferences(AnalysisPreferencesRow(dueAlerts = false))
        assertEquals(0, onScreen())
    }
}
