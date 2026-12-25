package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An account he stopped following is under "stopped", not under accounts that are not his, and an empty section says so. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar-w411dp-h914dp")
class StoppedSectionTest {
    @get:Rule val compose = createComposeRule()
    private val bank = Bank("BANK_SNB")

    @Test
    fun aStoppedAccountIsUnderStopped() {
        val delete = RegistryDeleteActions({}, {}, {}, {})
        compose.setContent {
            MasroofTheme {
                SettingsBankAccountsScreen(bank, SettingsUiState(loading = false, stoppedAccounts = listOf(ManagedAccountUi("a", bank, "****4321", OwnershipStatus.EXTERNAL, "حساب البيت"))), onBack = {}, onConfirmOwned = {},
                    onMarkExternal = {}, onRequestStopTracking = {}, onResumeTracking = {}, onDismissStopConfirm = {}, onConfirmStopTracking = {},
                    onRenameAccount = {}, onDismissRenameAccount = {}, onSaveAccountName = {}, onPickAccountType = {}, onDismissAccountType = {},
                    onSelectAccountType = {}, deleteActions = delete)
            }
        }
        compose.onNodeWithText("ما فيه شي هنا").assertExists()
        compose.onNodeWithText("غير مملوكة", substring = true).assertDoesNotExist()
        compose.onNodeWithText("متوقفة").performClick()
        compose.onNodeWithText("حساب البيت", substring = true).assertExists()
        compose.onNodeWithText("ما فيه شي هنا").assertDoesNotExist()
    }
}
