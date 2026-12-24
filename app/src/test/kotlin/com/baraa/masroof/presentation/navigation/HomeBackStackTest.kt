package com.baraa.masroof.presentation.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HomeBackStackTest {
    private fun destinations(stack: HomeBackStack?) = stack?.entries?.map { it.destination }

    @Test
    fun pushThenPop_returnsToPreviousScreen() {
        val settings = pushHome(homeRootStack(), HomeDestination.Settings)
        val notifications = pushHome(settings, HomeDestination.NotificationCenter)

        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.Settings, HomeDestination.NotificationCenter), destinations(notifications))
        assertEquals(settings.entries, popHome(notifications)?.entries)
        assertEquals(homeRootStack().entries, popHome(settings)?.entries)
    }

    @Test
    fun pushSameScreenTwice_changesNothing() {
        val notifications = pushHome(homeRootStack(), HomeDestination.NotificationCenter)
        assertSame(notifications, pushHome(notifications, HomeDestination.NotificationCenter))
    }

    @Test
    fun popAtRoot_isConsumed() {
        assertNull(popHome(homeRootStack()))
    }

    @Test
    fun idsStayUniqueAcrossRevisits() {
        var stack = homeRootStack()
        repeat(3) {
            stack = pushHome(stack, HomeDestination.Settings)
            stack = pushHome(stack, HomeDestination.NotificationCenter)
        }
        val ids = stack.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun popThenPush_neverReusesThePoppedVisitId() {
        val settings = pushHome(homeRootStack(), HomeDestination.Settings)
        val again = pushHome(requireNotNull(popHome(settings)), HomeDestination.Settings)

        assertEquals(settings.top().id + 1, again.top().id)
        // The counter survives a save, so a restore cannot hand the id out again either.
        val restored = HomeBackStackSaver.restore(save(requireNotNull(popHome(settings))))!!
        assertEquals(again.top().id, pushHome(restored, HomeDestination.Settings).top().id)
    }

    @Test
    fun otherTab_isPushedAndBackReturnsToPreviousScreen() {
        val settings = pushHome(homeRootStack(), HomeDestination.Settings)
        val review = switchHomeTab(settings, HomeDestination.Review)

        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.Settings, HomeDestination.Review), destinations(review))
        assertEquals(settings.entries, popHome(review)?.entries)
    }

    @Test
    fun currentTabAgain_restartsWithFreshVisit() {
        val settings = pushHome(homeRootStack(), HomeDestination.Settings)
        val again = switchHomeTab(settings, HomeDestination.Settings)

        assertEquals(destinations(settings), destinations(again))
        assertEquals(settings.top().id + 1, again.top().id)
    }

    @Test
    fun homeTab_clearsHistoryAndOpensFreshDashboard() {
        val deep = switchHomeTab(pushHome(pushHome(homeRootStack(), HomeDestination.Settings), HomeDestination.NotificationCenter), HomeDestination.Review)
        val home = switchHomeTab(deep, HomeDestination.Dashboard)

        assertEquals(listOf(HomeDestination.Dashboard), destinations(home))
        // A new visit id drops the old dashboard's saved sub-pages (analytics, flow detail).
        assertEquals(deep.top().id + 1, home.top().id)
        assertEquals(1, switchHomeTab(homeRootStack(), HomeDestination.Dashboard).top().id)
    }

    @Test
    fun longTabSwitching_keepsRootAndNewestVisitsOnly() {
        var stack = homeRootStack()
        repeat(100) { stack = switchHomeTab(stack, if (it % 2 == 0) HomeDestination.Settings else HomeDestination.Review) }

        assertEquals(MAX_HOME_VISITS, stack.entries.size)
        assertEquals(homeRootStack().top(), stack.entries.first())
        assertEquals(HomeDestination.Review, stack.top().destination)
        assertEquals(100, stack.top().id)
    }

    @Test
    fun savedStackRoundTripsAndDropsRemovedScreens() {
        val stack = pushHome(pushHome(homeRootStack(), HomeDestination.Settings), HomeDestination.NotificationCenter)

        assertEquals(stack, HomeBackStackSaver.restore(save(stack)))
        assertEquals(HomeBackStack(homeRootStack().entries, 8), HomeBackStackSaver.restore(listOf(8, "0:Dashboard", "7:RemovedScreen", "junk")))
        assertEquals(homeRootStack(), HomeBackStackSaver.restore(listOf(3, "junk")))
    }

    private fun save(stack: HomeBackStack) = with(HomeBackStackSaver) { androidx.compose.runtime.saveable.SaverScope { true }.save(stack) }!!

    @Test
    fun reviewInsideTransactionsTab_tabTapReplacesIt_andSegmentSwitchDoesNotGrowTheStack() {
        val transactions = switchHomeTab(homeRootStack(), HomeDestination.AllTransactions)
        val review = replaceTopHome(transactions, HomeDestination.Review)
        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.Review), destinations(review))
        assertEquals(HomeDestination.AllTransactions, review.top().destination.tab())

        val again = switchHomeTab(review, HomeDestination.AllTransactions)
        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.AllTransactions), destinations(again))
        assertSame(again, replaceTopHome(again, HomeDestination.AllTransactions))
    }

    /** An alert opened from the notification centre comes back to the centre, and one opened from Settings to Settings. */
    @Test
    fun analysisIsAVisitLikeAnyOther_backReturnsToWhoeverAskedForIt() {
        for (from in listOf(HomeDestination.NotificationCenter, HomeDestination.Settings, HomeDestination.Dashboard)) {
            val asked = pushHome(homeRootStack(), from)
            val analysis = pushHome(asked, HomeDestination.Analysis)
            assertEquals(HomeDestination.Analysis, analysis.top().destination)
            assertEquals(asked.entries, popHome(analysis)?.entries)
        }
    }

    @Test
    fun everyScreenLightsTheTabItBelongsTo() {
        assertEquals(HomeDestination.CommitmentsSummary, HomeDestination.LoansSummary.tab())
        assertEquals(HomeDestination.Dashboard, HomeDestination.AccountsSummary.tab())
        assertEquals(HomeDestination.Analysis, HomeDestination.DailyExpenses.tab())
        assertEquals(HomeDestination.CardsSummary, HomeDestination.CardsSummary.tab())
        assertEquals(HomeDestination.Settings, HomeDestination.Settings.tab())
    }

    /** A loan opened from its tab goes away with the tab's restart, instead of leaving the old page under the new one. */
    @Test
    fun tabTapFromALoan_startsTheTabOver() {
        val owed = switchHomeTab(homeRootStack(), HomeDestination.CommitmentsSummary)
        val loan = pushHome(owed, HomeDestination.LoansSummary)

        val again = switchHomeTab(loan, HomeDestination.CommitmentsSummary)
        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.CommitmentsSummary), destinations(again))
        assertEquals(loan.top().id + 1, again.top().id)
        // A page of another tab under it stays: Back still unwinds to it.
        val fromVisa = pushHome(switchHomeTab(homeRootStack(), HomeDestination.CardsSummary), HomeDestination.LoansSummary)
        assertEquals(listOf(HomeDestination.Dashboard, HomeDestination.CardsSummary, HomeDestination.CommitmentsSummary),
            destinations(switchHomeTab(fromVisa, HomeDestination.CommitmentsSummary)))
    }
}
