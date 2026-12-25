package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.baraa.masroof.domain.model.Bank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression: a bank that sends no messages could only be added from a page Settings has no way to. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class SettingsSilentBankTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theBanksPageAddsAnAccountInABankThatSendsNoMessages() {
        val added = mutableListOf<String>()
        rule.setContent { SettingsBanksScreen(SettingsUiState(), onBack = {}, onOpenBank = {}, onAddBank = {}, onAddSilentBank = { added += it }) }
        rule.onNodeWithText("أضف حساب في بنك ما يرسل رسايل").performScrollTo().performClick()
        rule.onNodeWithText("بنك D360").performScrollTo().performClick()
        assertEquals(listOf("BANK_D360"), added)
    }

    @Test fun thePageOfSuchABankAsksForItsStatementFirst() {
        var uploads = 0
        rule.setContent { SettingsBankScreen(bank = Bank("BANK_D360"), summary = SettingsBankSummaryUi(Bank("BANK_D360"), 1, 0, 0, 0, 0, 0, 0),
            onBack = {}, onOpenAccounts = {}, onOpenCards = {}, onOpenLoans = {}, onOpenPatterns = {}, onStatement = { uploads++ }) }
        val statement = rule.onNodeWithText("ارفع كشف حساب")
        assertTrue(statement.getUnclippedBoundsInRoot().bottom <= rule.onNodeWithText("تعريف رسائل هذا البنك").getUnclippedBoundsInRoot().top)
        statement.performScrollTo().performClick()
        assertEquals(1, uploads)
    }
}
