package com.baraa.masroof.application.analytics

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.data.analytics.AnalysisPreferencesRow
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The owner's switch and number of days are what the payment reminders read, and nothing takes a reminder away but them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReminderDaysTest {
    @Test
    fun hisSettingDecidesAndTheDefaultStandsWhereThereIsNone() = runBlocking {
        val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "reminder-days")
        val container = AppContainer(context)
        val workflow = AnalyticsWorkflow(container, context)
        try {
            assertEquals("nothing saved yet", 3, workflow.reminderDays())
            workflow.updatePreferences(AnalysisPreferencesRow(reminderDays = 7))
            assertEquals(7, workflow.reminderDays())
            workflow.updatePreferences(AnalysisPreferencesRow(dueAlerts = false, reminderDays = 7))
            assertNull("he turned reminders off", workflow.reminderDays())
            workflow.close()
            assertEquals("a setting that cannot be read loses no reminder", 3, workflow.reminderDays())
        } finally {
            workflow.close()
            container.close()
        }
    }
}
