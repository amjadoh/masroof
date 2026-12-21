package com.baraa.masroof.presentation.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.baraa.masroof.ui.theme.MasroofBadgeShape
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/** One half of a [MasroofSegmentedSwitch]; [count] above zero shows an amber counter next to the label. */
data class MasroofSegment(val label: String, val count: Int = 0)

/** Two or three equal segments that switch between views of one subject (for example: all, needs fixing). */
@Composable
fun MasroofSegmentedSwitch(segments: List<MasroofSegment>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), shape = MasroofShapes.medium, color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(MasroofSpacing.borderWidth, MasroofThemeExtras.extendedColors.cardBorder)) {
        Row(Modifier.padding(MasroofReference.scopeTabInset), horizontalArrangement = Arrangement.spacedBy(MasroofReference.scopeTabInset)) {
            segments.forEachIndexed { index, segment ->
                val on = index == selectedIndex
                Surface(onClick = { onSelect(index) }, modifier = Modifier.weight(1f).semantics { selected = on; role = Role.Tab },
                    shape = MasroofShapes.small,
                    color = if (on) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) {
                    Row(Modifier.padding(vertical = MasroofReference.rowGap), horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically) {
                        MasroofText(segment.label, style = MaterialTheme.typography.titleSmall)
                        if (segment.count > 0) {
                            val extended = MasroofThemeExtras.extendedColors
                            Surface(Modifier.padding(start = MasroofReference.shortcutGap), shape = MasroofBadgeShape, color = extended.badge) {
                                MasroofText(segment.count.toString(), Modifier.padding(horizontal = MasroofReference.shortcutGap),
                                    style = MasroofReference.notificationCount, color = extended.onBadge)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A single sideways-scrolling line of chips, so filters never wrap into a tall block. */
@Composable
fun MasroofChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(MasroofReference.shortcutGap), verticalAlignment = Alignment.CenterVertically) { content() }
}

/** A chip that opens a small menu. It reads as selected once something other than the first ("all") choice is picked. */
@Composable
fun MasroofMenuChoice(label: String, choices: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        MasroofChoice(label = choices.getOrElse(selectedIndex) { label }, selected = selectedIndex > 0, onClick = { open = true },
            icon = androidx.compose.material.icons.Icons.Filled.KeyboardArrowDown)
        DropdownMenu(open, { open = false }) {
            choices.forEachIndexed { index, text ->
                DropdownMenuItem(text = { MasroofText(text) }, onClick = { open = false; onSelect(index) })
            }
        }
    }
}
