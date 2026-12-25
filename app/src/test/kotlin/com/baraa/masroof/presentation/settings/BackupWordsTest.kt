package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The backup says when it is done, why the button waits, and what forgetting the password costs. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class BackupWordsTest {
    @get:Rule val compose = createComposeRule()

    private fun open(state: SettingsUiState) = compose.setContent {
        MasroofTheme {
            SettingsDataBackupScreen(state, onBack = {}, onReparseStored = {}, onExportPassphraseChange = {}, onImportPassphraseChange = {},
                onRequestExport = {}, onRequestImport = {}, onConfirmPendingImport = {}, onCancelPendingImport = {}, onClearBackupMessage = {},
                onRequestFxRateCorrection = {}, onConfirmFxRateCorrection = {}, onDismissFxRateCorrection = {}, page = BackupPage.Export)
        }
    }

    @Test
    fun aFinishedBackupIsClosedNotCancelled() {
        open(SettingsUiState(loading = false, backupMessage = BackupMessage.EXPORT_SUCCESS))
        compose.onNodeWithText("تمام").assertExists()
        compose.onNodeWithText("إلغاء").assertDoesNotExist()
    }

    @Test
    fun twoDifferentPasswordsSaySoAndForgettingIsWarnedAbout() {
        open(SettingsUiState(loading = false, exportPassphrase = "invented-1"))
        compose.onNodeWithText("الكلمتين مو نفس بعض").assertDoesNotExist()
        compose.onNodeWithText("لو نسيتها ما تنفتح النسخة", substring = true).assertExists()
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("invented-2")
        compose.onNodeWithText("الكلمتين مو نفس بعض").assertExists()
    }
}
