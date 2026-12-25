package com.baraa.masroof.presentation.analytics

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.application.analytics.AnalysisUiState
import com.baraa.masroof.application.analytics.AnalyticsWorkflow
import com.baraa.masroof.presentation.common.UndoBarHost
import com.baraa.masroof.testsupport.TestStorageContext
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The analysis settings keep what he turned while he folds the phone, and say so when they are saved. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class AnalysisPreferencesPageTest {
    @get:Rule val compose = createComposeRule()
    private val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "analysis-preferences")
    private lateinit var container: AppContainer
    private lateinit var workflow: AnalyticsWorkflow

    @Before fun open() { container = AppContainer(context); workflow = AnalyticsWorkflow(container, context) }
    @After fun close() { workflow.close(); container.close() }

    @Test
    fun aSwitchHeTurnedIsStillTurnedAfterThePhoneIsFolded() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MasroofTheme { Preferences(workflow, AnalysisUiState(), {}) } }
        val payment = compose.onAllNodes(isToggleable())[2]
        payment.assertIsOn()
        payment.performScrollTo().performClick()
        payment.assertIsOff()
        restoration.emulateSavedInstanceStateRestore()
        compose.onAllNodes(isToggleable())[2].assertIsOff()
        compose.onAllNodes(isToggleable())[0].assertIsOn()
    }

    @Test
    fun savingSaysItIsSavedAndReturns() {
        var open by mutableStateOf(true)
        compose.setContent { MasroofTheme { UndoBarHost { if (open) Preferences(workflow, AnalysisUiState(), { open = false }) } } }
        compose.onNodeWithText("حفظ").performScrollTo().performClick()
        compose.waitUntil(10_000) { !open }
        compose.waitUntil(5_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("انحفظ")).fetchSemanticsNodes().isNotEmpty() }
    }
}
