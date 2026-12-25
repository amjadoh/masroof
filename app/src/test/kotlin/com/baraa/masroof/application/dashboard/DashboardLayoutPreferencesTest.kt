package com.baraa.masroof.application.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardLayoutPreferencesTest {
    @Test
    fun withMergedSections_preservesCustomOrderWhenComplete() {
        val custom = DashboardLayoutSnapshot(
            home = DashboardLayoutSnapshot.SUMMARY_HOME,
            sections = listOf(
                entry(DashboardSectionId.TRANSACTIONS),
                entry(DashboardSectionId.HERO),
                entry(DashboardSectionId.CARDS),
                entry(DashboardSectionId.LOANS),
                entry(DashboardSectionId.COMMITMENTS),
                entry(DashboardSectionId.MERCHANTS),
                entry(DashboardSectionId.ACCOUNTS),
                entry(DashboardSectionId.QUICK),
            ),
        )

        val merged = custom.withMergedSections()

        assertEquals(custom, merged)
        assertEquals(
            listOf(
                DashboardSectionId.TRANSACTIONS,
                DashboardSectionId.HERO,
                DashboardSectionId.CARDS,
                DashboardSectionId.LOANS,
                DashboardSectionId.COMMITMENTS,
                DashboardSectionId.MERCHANTS,
                DashboardSectionId.ACCOUNTS,
                DashboardSectionId.QUICK,
            ),
            merged.sections.map { it.id },
        )
    }

    /** Regression: what was the row of shortcuts is now what he owes, so a layout that hid the shortcuts hid that too. */
    @Test
    fun aLayoutThatHidTheShortcutsStillShowsWhatIsOwed_once() {
        val old = DashboardLayoutSnapshot(sections = listOf(entry(DashboardSectionId.HERO), entry(DashboardSectionId.ACCOUNTS).copy(visible = false)))
        val merged = old.withMergedSections()
        assertTrue(merged.entry(DashboardSectionId.ACCOUNTS)!!.visible)
        val hiddenAgain = merged.copy(sections = merged.sections.map { if (it.id == DashboardSectionId.ACCOUNTS) it.copy(visible = false) else it })
        assertEquals(hiddenAgain, hiddenAgain.withMergedSections())
    }

    @Test
    fun withMergedSections_insertsLoansWithoutReorderingExistingSections() {
        val legacy = DashboardLayoutSnapshot(
            sections = listOf(
                entry(DashboardSectionId.HERO),
                entry(DashboardSectionId.TRANSACTIONS),
                entry(DashboardSectionId.CARDS),
                entry(DashboardSectionId.ACCOUNTS),
                entry(DashboardSectionId.QUICK),
            ),
        )

        val merged = legacy.withMergedSections()

        val previousIds = legacy.sections.map { it.id }
        assertEquals(previousIds, merged.sections.filter { it.id in previousIds }.map { it.id })
        assertTrue(merged.sections.map { it.id }.containsAll(DashboardLayoutSnapshot.default().sections.map { it.id }))
        assertTrue(merged.sections.indexOfFirst { it.id == DashboardSectionId.LOANS } < merged.sections.indexOfFirst { it.id == DashboardSectionId.TRANSACTIONS })

    }

    @Test
    fun withMergedSections_insertsLoansBeforeTransactionsInDefaultLayout() {
        val preLoansDefaultOrder = DashboardLayoutSnapshot(
            sections = listOf(
                entry(DashboardSectionId.HERO, DashboardSectionSize.LARGE),
                entry(DashboardSectionId.QUICK),
                entry(DashboardSectionId.ACCOUNTS),
                entry(DashboardSectionId.CARDS, DashboardSectionSize.LARGE),
                entry(DashboardSectionId.TRANSACTIONS),
            ),
        )

        val merged = preLoansDefaultOrder.withMergedSections()

        assertEquals(DashboardLayoutSnapshot.default().sections.map { it.id }, merged.sections.map { it.id })
        assertEquals(DashboardSectionSize.MEDIUM, merged.entry(DashboardSectionId.LOANS)!!.size)
        assertTrue(merged.entry(DashboardSectionId.LOANS)!!.visible)
    }

    /** The home became a summary: what got a page of its own leaves it once, and an owner who puts it back keeps it. */
    @Test
    fun aLayoutFromBeforeTheSummaryGivesUpOnceWhatHasItsOwnPage() {
        val stored = DashboardLayoutSnapshot(DashboardLayoutSnapshot.default().sections.map { it.copy(visible = true) }, home = 1)

        val merged = stored.withMergedSections()

        val own = setOf(DashboardSectionId.MERCHANTS, DashboardSectionId.TRANSACTIONS)
        assertEquals(own, merged.sections.filterNot { it.visible }.map { it.id }.toSet())
        val again = merged.copy(sections = merged.sections.map { it.copy(visible = true) })
        assertEquals(again, again.withMergedSections())
    }

    @Test
    fun defaultLayout_placesShortcutsAndCommitmentsBeforeMetrics() {
        val defaults = DashboardLayoutSnapshot.default()

        val ids = defaults.sections.map { it.id }
        assertTrue(DashboardSectionId.LOANS in ids)
        assertTrue(DashboardSectionId.COMMITMENTS in ids)
        assertTrue(DashboardSectionId.MERCHANTS in ids)
        assertTrue(ids.indexOf(DashboardSectionId.LOANS) > ids.indexOf(DashboardSectionId.CARDS))
        assertTrue(ids.indexOf(DashboardSectionId.ACCOUNTS) < ids.indexOf(DashboardSectionId.COMMITMENTS))
        assertTrue(ids.indexOf(DashboardSectionId.COMMITMENTS) < ids.indexOf(DashboardSectionId.QUICK))
        assertTrue(ids.indexOf(DashboardSectionId.MERCHANTS) > ids.indexOf(DashboardSectionId.COMMITMENTS))
        assertTrue(ids.indexOf(DashboardSectionId.MERCHANTS) < ids.indexOf(DashboardSectionId.TRANSACTIONS))
    }

    private fun entry(
        id: DashboardSectionId,
        size: DashboardSectionSize = DashboardSectionSize.MEDIUM,
    ): DashboardSectionEntry =
        DashboardSectionEntry(id = id, visible = true, size = size)
}
