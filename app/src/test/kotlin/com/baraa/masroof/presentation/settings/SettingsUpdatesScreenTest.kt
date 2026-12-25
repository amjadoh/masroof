package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.R
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class SettingsUpdatesScreenTest {
    @get:Rule val rule = createComposeRule()

    /** Regression: with no app that brings his files, the page named a place it had no button for and did not say where it is. */
    @Test fun withoutAnAppThatBringsTheFilesThePageSaysWhereTheVersionIs() {
        rule.setContent { SettingsUpdatesScreen(onBack = {}, appVersion = "0.0.0") }
        val words = ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.settings_updates_source_unknown)
        assertTrue(words, listOf("«التسليمات»", "افتحه من جوالك", "اضغط على الملف").all { it in words })
        rule.onNodeWithText(words).assertIsDisplayed()
    }
}
