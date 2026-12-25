package com.baraa.masroof.presentation.dashboard

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The movements page says which period it shows, and a filter that is on stays written while he searches. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar-w411dp-h914dp")
class TransactionListHeaderTest {
    @get:Rule val compose = createComposeRule()

    private fun open() {
        compose.setContent {
            MasroofTheme {
                TransactionListScreen(periodLabel = "27 نوفمبر - 26 ديسمبر", transactions = emptyList(),
                    projection = TransactionListProjectionUi(availableAccounts = listOf("account:snb:****4321")),
                    onFilterChanged = {}, onBack = {}, onOpenTransaction = {},
                    ownedAccounts = listOf(OwnedAccountUi(Bank("snb"), "****4321", "حساب البيت")))
            }
        }
    }

    @Test
    fun thePeriodIsWrittenBesideTheCount() {
        open()
        compose.onNodeWithText("27 نوفمبر - 26 ديسمبر", substring = true).assertExists()
    }

    @Test
    fun theChosenAccountStaysOnItsButtonWhileHeSearches() {
        open()
        compose.onNodeWithText("كل الشهور").assertIsEnabled()
        compose.onNodeWithText("كل الحسابات والبطاقات").performClick()
        compose.onNodeWithText("حساب البيت", substring = true).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("قهوة")
        compose.onNodeWithText("حساب البيت", substring = true).assertExists()
        compose.onNodeWithText("كل الشهور").assertIsNotEnabled()
    }
}
