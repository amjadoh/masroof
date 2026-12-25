package com.baraa.masroof.presentation.adaptive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.baraa.masroof.presentation.dashboard.AccountDetailScreen
import com.baraa.masroof.presentation.dashboard.BalanceCheckActions
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An account with no balance offers the button that sets it, on its own page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h792dp-port-xxhdpi")
class AccountWithoutBalanceTest {
    @get:Rule val compose = createComposeRule()

    private fun open(balance: Boolean) {
        val state = InventedHome.full()
        val account = state.ownedAccounts.first { it.balance != null }.let { if (balance) it else it.copy(balance = null) }
        compose.setContent {
            CompositionLocalProvider(LocalSettingsBankNames provides InventedHome.names) {
                MasroofTheme { AccountDetailScreen(account, state, {}, {}, balanceCheck = BalanceCheckActions(null, {}, {}, {})) }
            }
        }
        compose.onNodeWithTag("account-balance-check").assertExists()
    }

    @Test fun withoutABalanceTheButtonSetsIt() {
        open(balance = false)
        compose.onNodeWithText("حط رصيد الحساب").assertExists()
    }

    @Test fun withABalanceItChecksIt() {
        open(balance = true)
        compose.onNodeWithText("تحقق من الرصيد").assertExists()
    }
}
