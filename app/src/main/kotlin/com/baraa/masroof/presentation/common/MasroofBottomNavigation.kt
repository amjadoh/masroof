package com.baraa.masroof.presentation.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.ui.components.masroofWideWindow

typealias MasroofNavigationItem = com.baraa.masroof.ui.components.MasroofNavigationItem

@Composable
fun MasroofBottomNavigation(items: List<MasroofNavigationItem>, onSelect: (Int) -> Unit) =
    com.baraa.masroof.ui.components.MasroofBottomNavigation(items, onSelect, displayText = AppDigits::display)

/**
 * The frame around every screen: the header, the tabs, and the page. In a narrow window the tabs are along the bottom;
 * in a wide one they are a rail at the side. The page is composed in the same place either way, so its scroll and what
 * is open survive folding.
 *
 * It draws from edge to edge. The header, the tabs and the page each colour the glass under the system bars and the
 * camera beside them, and each keeps only its content clear of them. [tabs] is empty before the app is set up.
 */
@Composable
fun MasroofFrame(tabs: List<MasroofNavigationItem>, onSelectTab: (Int) -> Unit, header: @Composable (WindowInsets) -> Unit, page: @Composable () -> Unit) {
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val rail = tabs.isNotEmpty() && masroofWideWindow()
    val besideRail = if (rail) WindowInsetsSides.End else WindowInsetsSides.Horizontal
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (rail) com.baraa.masroof.ui.components.MasroofNavigationRail(tabs, onSelectTab,
            insets = safe.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start), displayText = AppDigits::display)
        Column(Modifier.weight(1f)) {
            header(safe.only(WindowInsetsSides.Top + besideRail))
            Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(safe.only(when {
                rail -> WindowInsetsSides.Top + WindowInsetsSides.Start
                // Only the bar below takes the bottom; without tabs the page itself keeps clear of it.
                tabs.isNotEmpty() -> WindowInsetsSides.Top + WindowInsetsSides.Bottom
                else -> WindowInsetsSides.Top
            }))
                .windowInsetsPadding(safe.only(if (rail || tabs.isEmpty()) besideRail + WindowInsetsSides.Bottom else besideRail))) { page() }
            if (!rail && tabs.isNotEmpty()) com.baraa.masroof.ui.components.MasroofBottomNavigation(tabs, onSelectTab,
                insets = safe.only(WindowInsetsSides.Horizontal), displayText = AppDigits::display)
        }
    }
}
