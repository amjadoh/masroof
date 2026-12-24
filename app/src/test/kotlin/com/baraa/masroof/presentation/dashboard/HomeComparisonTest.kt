package com.baraa.masroof.presentation.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.baraa.masroof.R
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.adaptive.InventedHome
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression: on the third day of a month the home said «less than last month», as a few days beside a whole month always are. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h800dp-port-xxhdpi")
class HomeComparisonTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun lastMonthIsComparedOnceThePeriodHasAWeekBehindIt() {
        val period = InventedHome.period
        val state = InventedHome.state().copy(previousTotals = PeriodTotals(period, Money.of("12400", Currency.SAR), Money.of("9100", Currency.SAR)))
        var today by mutableStateOf(period.startDate)
        compose.setContent { MasroofTheme { HomeInOutCard(state, {}, {}, today = today) } }
        val less = compose.activity.getString(R.string.home_vs_last_less, "").trim()
        fun shownOn(day: Long): Int {
            today = period.startDate.plusDays(day - 1)
            compose.waitForIdle()
            return compose.onAllNodesWithText(less, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
        }
        assertEquals(listOf(0, 0, 1, 1), listOf(shownOn(3), shownOn(7), shownOn(8), shownOn(20)))
        // A month that is over is compared whole.
        assertEquals(1, shownOn(60))
    }
}
