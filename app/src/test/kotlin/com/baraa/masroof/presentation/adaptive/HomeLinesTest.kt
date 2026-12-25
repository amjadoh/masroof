package com.baraa.masroof.presentation.adaptive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.baraa.masroof.presentation.dashboard.DashboardScreen
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The lines the home says about itself, on invented data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h792dp-port-xxhdpi")
class HomeLinesTest {
    @get:Rule val compose = createComposeRule()

    private fun home(state: DashboardUiState) = compose.setContent {
        CompositionLocalProvider(LocalSettingsBankNames provides InventedHome.names) {
            MasroofTheme {
                DashboardScreen(state = state, onPrevious = {}, onNext = {}, onCurrent = {}, onRetry = {}, onOpenAllTransactions = {},
                    onOpenTransaction = {}, onOpenCommitments = {}, onManageCardsInSettings = {}, onOpenAccountsSummary = {}, onOpenBankAccounts = {}, onOpenCardsSummary = {},
                    onOpenLoansSummary = {}, onOpenMerchantsSummary = {}, onOpenLoanDetail = {}, onOpenCardDetail = {}, onOpenDebitDetail = {},
                    onRequestSmsPermission = {}, onOpenAppSettings = {}, onOpenCustomize = {}, onDismissCustomize = {}, onSaveCustomize = {},
                    onToggleCustomizeSection = {}, onMoveCustomizeSection = { _, _ -> })
            }
        }
    }

    /** Figures that were not refreshed are said to be so before they are read, not under them. */
    @Test
    fun aFailedRefreshIsSaidAboveTheFigures() {
        home(InventedHome.state().copy(error = com.baraa.masroof.presentation.dashboard.DashboardError.entries.first()))
        val line = compose.onNodeWithText("تعذر تحميل الملخص المالي").getUnclippedBoundsInRoot()
        val figures = compose.onNodeWithTag("home-owed").getUnclippedBoundsInRoot()
        assertTrue("the failure at ${line.top}, the figures at ${figures.top}", line.bottom <= figures.top)
    }

    /** The first day of a period is not a fault to repair: a line, and no button to import everything again. */
    @Test
    fun aPeriodThatHasJustBegunSaysSoAndAsksNothing() {
        home(InventedHome.state())
        compose.onNodeWithText("ما فيه حركات للحين").assertExists()
        compose.onNodeWithText("إعادة استيراد الرسائل").assertDoesNotExist()
    }
}
