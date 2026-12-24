package com.baraa.masroof.presentation.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the analysis page was asked to show: an alert's id, or "settings". The page is a visit like any other, so Back returns to whoever asked. */
object AnalyticsNavigation {
    private val mutable = MutableStateFlow<String?>(null)
    val target = mutable.asStateFlow()
    fun open(alert: String = "") { mutable.value = alert }
    /** The page took the target; nothing else may open on it. */
    fun clear() { mutable.value = null }
}
