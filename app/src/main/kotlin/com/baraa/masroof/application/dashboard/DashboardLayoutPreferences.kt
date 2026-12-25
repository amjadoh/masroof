package com.baraa.masroof.application.dashboard

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

interface DashboardLayoutPreferencesRepository {
    fun load(): DashboardLayoutSnapshot
    fun save(snapshot: DashboardLayoutSnapshot)
}

@Serializable
enum class DashboardSectionId {
    @SerialName("hero")
    HERO,

    @SerialName("quick")
    QUICK,

    @SerialName("accounts")
    ACCOUNTS,

    @SerialName("cards")
    CARDS,

    @SerialName("loans")
    LOANS,

    @SerialName("commitments")
    COMMITMENTS,

    @SerialName("merchants")
    MERCHANTS,

    @SerialName("transactions")
    TRANSACTIONS,
}

@Serializable
enum class DashboardSectionSize {
    @SerialName("sm")
    SMALL,

    @SerialName("md")
    MEDIUM,

    @SerialName("lg")
    LARGE,
}

@Serializable
data class DashboardSectionEntry(
    val id: DashboardSectionId,
    val visible: Boolean = true,
    val size: DashboardSectionSize = DashboardSectionSize.MEDIUM,
)

@Serializable
data class DashboardLayoutSnapshot(
    val sections: List<DashboardSectionEntry>,
    /** Which home the choices were made on; a layout stored before this was kept has none and reads as the first. */
    val home: Int = FIRST_HOME,
) {
    fun orderedVisibleSections(): List<DashboardSectionEntry> =
        sections.filter { it.visible }

    fun entry(id: DashboardSectionId): DashboardSectionEntry? =
        sections.firstOrNull { it.id == id }

    /**
     * Appends sections introduced after a saved layout was stored (e.g. LOANS). A layout from before the home became a
     * summary also gives up, once, the parts that got a page of their own; turned on again they stay on. What was the row of
     * shortcuts is now what he owes and when, so a layout that hid the shortcuts does not hide that.
     */
    fun withMergedSections(): DashboardLayoutSnapshot {
        val complete = withMissingSections()
        if (complete.home >= SUMMARY_HOME) return complete
        return complete.copy(home = SUMMARY_HOME, sections = complete.sections.map {
            when (it.id) {
                in OWN_PAGE -> it.copy(visible = false)
                DashboardSectionId.ACCOUNTS -> it.copy(visible = true)
                else -> it
            }
        })
    }

    private fun withMissingSections(): DashboardLayoutSnapshot {
        val defaults = default()
        val existingIds = sections.map { it.id }.toSet()
        val legacyOrder = listOf(DashboardSectionId.HERO, DashboardSectionId.QUICK,
            DashboardSectionId.ACCOUNTS, DashboardSectionId.CARDS, DashboardSectionId.LOANS,
            DashboardSectionId.COMMITMENTS, DashboardSectionId.MERCHANTS, DashboardSectionId.TRANSACTIONS)
        if (sections.map { it.id } == legacyOrder.filter { it in existingIds }) {
            val stored = sections.associateBy { it.id }
            return copy(sections = defaults.sections.map { stored[it.id] ?: it })
        }
        val missing = defaults.sections.filter { it.id !in existingIds }
        if (missing.isEmpty()) return this

        val merged = sections.toMutableList()
        val knownIds = existingIds.toMutableSet()
        missing.forEach { newEntry ->
            val defaultIndex = defaults.sections.indexOfFirst { it.id == newEntry.id }
            val anchorAfter = defaults.sections
                .drop(defaultIndex + 1)
                .firstOrNull { it.id in knownIds }
            val insertAt = when {
                anchorAfter != null -> merged.indexOfFirst { it.id == anchorAfter.id }
                else -> {
                    val anchorBefore = defaults.sections
                        .take(defaultIndex)
                        .lastOrNull { it.id in knownIds }
                    if (anchorBefore != null) {
                        merged.indexOfFirst { it.id == anchorBefore.id } + 1
                    } else {
                        merged.size
                    }
                }
            }
            merged.add(insertAt.coerceIn(0, merged.size), newEntry)
            knownIds += newEntry.id
        }
        return copy(sections = merged)
    }

    companion object {
        private const val FIRST_HOME = 1
        /** The home as a summary: the cash, the banks and the nearest payments (decision 2026-12-24). */
        const val SUMMARY_HOME = 2
        /** The daily chart is on the analysis page and the movements have their own. */
        private val OWN_PAGE = setOf(DashboardSectionId.MERCHANTS, DashboardSectionId.TRANSACTIONS)

        /** The sections the home draws. The others are kept in a stored layout only so that it still reads. */
        val HOME_SECTIONS = setOf(DashboardSectionId.HERO, DashboardSectionId.ACCOUNTS, DashboardSectionId.MERCHANTS, DashboardSectionId.TRANSACTIONS)

        fun default(): DashboardLayoutSnapshot =
            DashboardLayoutSnapshot(
                home = SUMMARY_HOME,
                sections = listOf(
                    DashboardSectionEntry(DashboardSectionId.HERO, size = DashboardSectionSize.LARGE),
                    DashboardSectionEntry(DashboardSectionId.ACCOUNTS, size = DashboardSectionSize.MEDIUM),
                    DashboardSectionEntry(DashboardSectionId.COMMITMENTS, size = DashboardSectionSize.MEDIUM),
                    DashboardSectionEntry(DashboardSectionId.QUICK, size = DashboardSectionSize.MEDIUM),
                    DashboardSectionEntry(DashboardSectionId.CARDS, size = DashboardSectionSize.LARGE),
                    DashboardSectionEntry(DashboardSectionId.LOANS, size = DashboardSectionSize.MEDIUM),
                    DashboardSectionEntry(DashboardSectionId.MERCHANTS, visible = false, size = DashboardSectionSize.MEDIUM),
                    DashboardSectionEntry(DashboardSectionId.TRANSACTIONS, visible = false, size = DashboardSectionSize.MEDIUM),
                ),
            )
    }
}
