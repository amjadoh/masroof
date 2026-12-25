package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A log that could not be read is not an empty log. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class AutoDecisionsProblemTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun aLogThatWasNotReadSaysSo() {
        compose.setContent { MasroofTheme { AutoDecisionsScreen(emptyList(), {}, {}, DecisionsProblem.READ) } }
        compose.onNodeWithText("ما قدرت أقرا القرارات", substring = true).assertExists()
        compose.onNodeWithText("ما فيه قرارات للحين.").assertDoesNotExist()
    }

    @Test
    fun anEmptyLogIsStillEmpty() {
        compose.setContent { MasroofTheme { AutoDecisionsScreen(emptyList(), {}, {}) } }
        compose.onNodeWithText("ما فيه قرارات للحين.").assertExists()
    }
}
