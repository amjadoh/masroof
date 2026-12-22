package com.baraa.masroof.instrumentation

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.LoanMark
import com.baraa.masroof.application.dashboard.LoanMarkStore
import com.baraa.masroof.presentation.common.UndoBarHost
import com.baraa.masroof.presentation.dashboard.LoansSummaryScreen
import com.baraa.masroof.ui.theme.MasroofTheme
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The three dots: big enough to touch, named for a screen reader, applied at once, and taken back from the bar below. */
@RunWith(AndroidJUnit4::class)
class OwedItemMenuTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aChoiceAppliesAtOnceAndTheBarTakesItBack() {
        val marks = mutableListOf<LoanMark>()
        val store = object : LoanMarkStore {
            override fun load() = marks.toList()
            override fun add(mark: LoanMark) { marks += mark }
            override fun remove(mark: LoanMark) { marks -= mark }
        }
        val state = FidelityFixtures.financial().copy(loansOverview = FidelityFixtures.loansFor("loanMenu"))
        compose.setContent {
            MasroofTheme { UndoBarHost { LoansSummaryScreen(state, {}, {}, OwedItemActions(store, null, null, ZoneId.of("Asia/Riyadh"))) } }
        }
        val dots = compose.onNodeWithTag("item-menu")
        dots.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        dots.assert(hasContentDescription("القرض الشخصي", substring = true))
        dots.performClick()
        compose.onNodeWithTag("menu-paid-off").performClick()
        compose.waitForIdle()
        assertEquals(LoanMark.Kind.PAID_OFF, marks.single().kind)
        compose.onNodeWithText(compose.activity.getString(R.string.undo_action)).performClick()
        compose.waitForIdle()
        assertTrue(marks.isEmpty())
    }
}
