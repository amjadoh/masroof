package com.baraa.masroof.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import com.baraa.masroof.ui.theme.MasroofAdaptiveTokens
import com.baraa.masroof.ui.theme.MasroofFontWeights
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

data class MasroofNavigationItem(val label: String, val icon: ImageVector,
    val selected: Boolean, val description: String = label, val tourId: String? = null,
    /** Count of things waiting on the user; 0 shows nothing. */
    val badge: Int = 0)

/** The tabs along the bottom, for a window as narrow as a phone. The surface runs under the system bars; its items do not. */
@Composable
fun MasroofBottomNavigation(items: List<MasroofNavigationItem>, onSelect: (Int) -> Unit, enabled: Boolean = true,
    insets: WindowInsets = WindowInsets(0, 0, 0, 0), displayText: (String) -> String = { it }) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding().windowInsetsPadding(insets)) {
            HorizontalDivider(color = MasroofThemeExtras.extendedColors.cardBorder)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(start = MasroofReference.navigationHorizontal,
                end = MasroofReference.navigationHorizontal, top = MasroofReference.navigationTop,
                bottom = MasroofReference.navigationBottom)) {
                val gaps = with(LocalDensity.current) { MasroofReference.navigationGap.roundToPx() } * (items.size - 1)
                val scale = labelScale(items, (constraints.maxWidth - gaps) / items.size.coerceAtLeast(1), displayText)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofReference.navigationGap)) {
                    items.forEachIndexed { index, item -> NavigationTab(item, enabled, displayText, scale, Modifier.weight(1f)) { onSelect(index) } }
                }
            }
        }
    }
}

/** The same tabs down the side, for a wide window: an unfolded phone or a tablet. It starts where the text starts. */
@Composable
fun MasroofNavigationRail(items: List<MasroofNavigationItem>, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    insets: WindowInsets = WindowInsets(0, 0, 0, 0), displayText: (String) -> String = { it }) {
    Surface(modifier.fillMaxHeight().testTag("navigation-rail"), color = MaterialTheme.colorScheme.surface) {
        val scale = labelScale(items, with(LocalDensity.current) { (MasroofAdaptiveTokens.railWidth - MasroofReference.navigationHorizontal * 2).roundToPx() }, displayText)
        Column(Modifier.windowInsetsPadding(insets).width(MasroofAdaptiveTokens.railWidth).verticalScroll(rememberScrollState())
            .padding(horizontal = MasroofReference.navigationHorizontal, vertical = MasroofSpacing.screenVertical),
            verticalArrangement = Arrangement.spacedBy(MasroofAdaptiveTokens.railItemGap)) {
            items.forEachIndexed { index, item -> NavigationTab(item, enabled, displayText, scale, Modifier.fillMaxWidth()) { onSelect(index) } }
        }
    }
}

@Composable
private fun labelStyle(selected: Boolean): TextStyle =
    MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) MasroofFontWeights.semiBold else MasroofFontWeights.normal)

/** One size for every name: the largest at which the longest of them, drawn as the chosen one, fits [width] px. No name is cut and none is smaller than its neighbour. */
@Composable
private fun labelScale(items: List<MasroofNavigationItem>, width: Int, displayText: (String) -> String): Float {
    val measurer = rememberTextMeasurer()
    val style = labelStyle(selected = true)
    val labels = items.map { displayText(it.label) }
    return remember(labels, width, style, measurer) { labels.minOfOrNull { measurer.fitScale(AnnotatedString(it), style, width) ?: MASROOF_FIT_MIN_SCALE } ?: 1f }
}

@Composable
private fun NavigationTab(item: MasroofNavigationItem, enabled: Boolean, displayText: (String) -> String, scale: Float, modifier: Modifier, onSelect: () -> Unit) {
    val color = if (item.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(modifier = modifier.then(item.tourId?.let { Modifier.coachMarkTarget(it) } ?: Modifier).semantics {
        contentDescription = item.description; if (item.badge > 0) stateDescription = displayText(item.badge.toString()); selected = item.selected
    }, color = if (item.selected) MasroofReference.selectedNavigationColor() else Color.Transparent,
        shape = MasroofShapes.small) {
        Column(Modifier.clickable(enabled = enabled, onClick = onSelect).padding(vertical = MasroofReference.navigationItemPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MasroofReference.navigationGap)) {
            IconWithCount(item, color, displayText)
            Text(displayText(item.label), style = labelStyle(item.selected).scaledBy(scale), color = color, maxLines = 1, softWrap = false)
        }
    }
}

/** The count stands beside the icon, never over it, and does not move the icon from the middle of its tab. */
@Composable
private fun IconWithCount(item: MasroofNavigationItem, color: Color, displayText: (String) -> String) {
    Layout(content = {
        Icon(item.icon, null, Modifier.size(MasroofReference.icon).testTag("tab-icon"), tint = color)
        if (item.badge > 0) Surface(Modifier.testTag("tab-count"), color = MasroofThemeExtras.extendedColors.badge, shape = CircleShape) {
            Text(displayText(if (item.badge > 99) "99+" else item.badge.toString()),
                Modifier.padding(horizontal = MasroofReference.notificationOffsetX + MasroofSpacing.hairlineGap),
                style = MasroofReference.notificationCount, color = MasroofThemeExtras.extendedColors.onBadge)
        }
    }) { measurables, _ ->
        val icon = measurables[0].measure(Constraints())
        val count = measurables.getOrNull(1)?.measure(Constraints())
        layout(icon.width, icon.height) {
            icon.placeRelative(0, 0)
            count?.placeRelative(icon.width + MasroofReference.navigationBadgeGap.roundToPx(), MasroofReference.notificationOffsetY.roundToPx())
        }
    }
}
