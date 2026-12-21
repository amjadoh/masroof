package com.baraa.masroof.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

data class MasroofNavigationItem(val label: String, val icon: ImageVector,
    val selected: Boolean, val description: String = label, val tourId: String? = null,
    /** Count of things waiting on the user; 0 shows nothing. */
    val badge: Int = 0)

@Composable
fun MasroofBottomNavigation(items: List<MasroofNavigationItem>, onSelect: (Int) -> Unit, enabled: Boolean = true, displayText: (String) -> String = { it }) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = MasroofThemeExtras.extendedColors.cardBorder)
            Row(Modifier.fillMaxWidth().padding(start = MasroofReference.navigationHorizontal,
                end = MasroofReference.navigationHorizontal, top = MasroofReference.navigationTop,
                bottom = MasroofReference.navigationBottom),
                horizontalArrangement = Arrangement.spacedBy(MasroofReference.navigationGap)) {
                items.forEachIndexed { index, item ->
                    val color = if (item.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Surface(modifier = Modifier.weight(1f).then(item.tourId?.let { Modifier.coachMarkTarget(it) } ?: Modifier).semantics {
                        contentDescription = item.description; if (item.badge > 0) stateDescription = displayText(item.badge.toString()); selected = item.selected
                    }, color = if (item.selected) MasroofReference.selectedNavigationColor() else Color.Transparent,
                        shape = MasroofShapes.small) {
                        Column(Modifier.clickable(enabled = enabled) { onSelect(index) }.padding(vertical = MasroofReference.navigationItemPadding),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(MasroofReference.navigationGap)) {
                            Box {
                                Icon(item.icon, null, Modifier.size(MasroofReference.icon), tint = color)
                                if (item.badge > 0) {
                                    val extended = MasroofThemeExtras.extendedColors
                                    Surface(Modifier.align(Alignment.TopEnd).offset(x = MasroofReference.notificationOffsetX * 3, y = MasroofReference.notificationOffsetY),
                                        color = extended.badge, shape = androidx.compose.foundation.shape.CircleShape) {
                                        Text(displayText(if (item.badge > 99) "99+" else item.badge.toString()),
                                            Modifier.padding(horizontal = MasroofReference.notificationOffsetX + MasroofSpacing.hairlineGap),
                                            style = MasroofReference.notificationCount, color = extended.onBadge)
                                    }
                                }
                            }
                            Text(displayText(item.label), style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (item.selected) com.baraa.masroof.ui.theme.MasroofFontWeights.semiBold else com.baraa.masroof.ui.theme.MasroofFontWeights.normal), color = color)
                        }
                    }
                }
            }
        }
    }
}
