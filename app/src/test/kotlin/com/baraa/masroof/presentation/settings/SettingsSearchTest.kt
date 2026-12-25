package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import com.baraa.masroof.R
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Searching the settings finds what the app itself suggests, however it is spelled. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class SettingsSearchTest {
    @get:Rule val compose = createComposeRule()

    private fun open() = compose.setContent {
        MasroofTheme {
            SettingsHubScreen(SettingsUiState(loading = false), onBack = {}, onOpenBanks = {}, onOpenCommitments = {}, onOpenApp = {},
                onOpenDataBackup = {}, onOpenAbout = {})
        }
    }

    private fun search(text: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        compose.waitForIdle()
    }

    @Test
    fun everySuggestedWordAndTheWordsHeWouldTypeHaveAResult() {
        val suggested = listOf(R.string.settings_chip_lock, R.string.settings_chip_theme, R.string.settings_chip_backup,
            R.string.settings_chip_update, R.string.settings_chip_limit)
            .map { androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(it) }
        open()
        val nothing = (suggested + listOf("إخفاء", "المبالغ", "داكن", "رسايل", "تمارا", "لغه", "اخفاء المبالغ")).filter { word ->
            search(word)
            compose.onAllNodes(androidx.compose.ui.test.hasText("ما لقيت إعداد بهالاسم")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(emptyList<String>(), nothing)
        search("شي مو موجود")
        compose.onNodeWithText("ما لقيت إعداد بهالاسم").assertExists()
    }

    /** "بصمة" hid the very switch that was in front of him. */
    @Test
    fun theLockSwitchStaysWhileHeSearchesForIt() {
        open()
        search("بصمة")
        compose.onNodeWithTag("settings-tile-lock").assertExists()
        compose.onNodeWithText("القفل والمظهر واللغة").assertExists()
    }
}
