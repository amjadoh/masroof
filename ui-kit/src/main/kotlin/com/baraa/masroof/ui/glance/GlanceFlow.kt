package com.baraa.masroof.ui.glance

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofCard
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.theme.MasroofBadgeShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/**
 * One side of the month. [fraction] and [previousFraction] are shares of the same scale (the largest of the four
 * figures), so the two bars and both "last month" ticks can be compared by eye.
 */
data class GlanceFlowSide(
    val label: String,
    val amount: String,
    val fraction: Float,
    val previousFraction: Float?,
    val openLabel: String,
    val onOpen: () -> Unit,
)

/**
 * Money in against money out as two bars on one scale, each named and valued beside it. A thin tick marks where the
 * same figure stood last month. Under them: the net, and one plain sentence comparing spending with last month.
 */
@Composable
fun GlanceFlowCard(
    income: GlanceFlowSide,
    outflow: GlanceFlowSide,
    netLabel: String,
    netAmount: String,
    modifier: Modifier = Modifier,
    previousLegend: String? = null,
    comparison: String? = null,
    comparisonDown: Boolean? = null,
    compact: Boolean = false,
    title: String? = null,
) {
    MasroofCard(modifier.testTag("home-inout-card")) {
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) MasroofGlance.hairGap else MasroofGlance.tightGap)) {
            val legend: (@Composable () -> Unit)? =
                if (previousLegend != null && (income.previousFraction != null || outflow.previousFraction != null)) ({
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        Box(Modifier.size(MasroofGlance.flowTickWidth, MasroofGlance.legendTickHeight)
                            .background(MaterialTheme.colorScheme.onSurface))
                        Text(previousLegend, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }) else null
            // With a title, the "last month" key sits on the title's line, so the card is one line shorter.
            if (title != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MasroofGlance.eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    legend?.invoke()
                }
            }
            FlowRow(income, MasroofGlance.flowIn(), compact)
            FlowRow(outflow, MasroofGlance.flowOut(), compact)
            if (title == null) legend?.invoke()
        }
        HorizontalDivider(Modifier.padding(vertical = if (compact) MasroofGlance.tightGap else MasroofGlance.innerGap), color = MasroofThemeExtras.extendedColors.cardBorder)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
            Text(netLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(glanceMoney(netAmount, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant), Modifier.weight(1f),
                style = MasroofGlance.figure, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
        if (comparison != null && compact) {
            Text(comparison, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (comparison != null) {
            Surface(Modifier.padding(top = MasroofSpacing.sectionHeaderGap), shape = MasroofBadgeShape,
                color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                Row(Modifier.padding(horizontal = MasroofSpacing.sectionGap, vertical = MasroofGlance.tightGap),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                    if (comparisonDown != null) Icon(
                        if (comparisonDown) MasroofOutlineIcons.TrendingDown else MasroofOutlineIcons.TrendingUp, null,
                        Modifier.size(MasroofGlance.searchIcon))
                    Text(comparison, style = MasroofGlance.caption)
                }
            }
        }
    }
}

@Composable
private fun FlowRow(side: GlanceFlowSide, color: Color, compact: Boolean) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val progress by animateFloatAsState(if (shown) side.fraction.coerceIn(0f, 1f) else 0f,
        tween(MasroofGlance.motionMillis), label = "flow")
    val track = MaterialTheme.colorScheme.surfaceContainer
    val tick = MaterialTheme.colorScheme.onSurface
    val ring = MasroofThemeExtras.extendedColors.cardSurface
    Column(Modifier.fillMaxWidth().heightIn(min = MasroofGlance.touchTarget)
        .clickable(onClickLabel = side.openLabel, onClick = side.onOpen).padding(vertical = MasroofGlance.tightGap),
        verticalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
            Box(Modifier.size(MasroofSpacing.sectionHeaderGap).background(color, CircleShape))
            Text(side.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(glanceMoney(side.amount, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant),
                style = if (compact) MasroofGlance.figure else MasroofGlance.figureLarge, color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1)
        }
        Canvas(Modifier.fillMaxWidth().height(MasroofGlance.flowBarHeight + MasroofGlance.flowTickOverhang * 2)) {
            val top = MasroofGlance.flowTickOverhang.toPx()
            val barHeight = MasroofGlance.flowBarHeight.toPx()
            val radius = CornerRadius(MasroofGlance.flowBarRadius.toPx())
            drawRoundRect(track, Offset(0f, top), Size(size.width, barHeight), radius)
            val width = size.width * progress
            if (width > 0f) drawRoundRect(color, Offset(if (rtl) size.width - width else 0f, top), Size(width, barHeight), radius)
            side.previousFraction?.let { previous ->
                val distance = size.width * previous.coerceIn(0f, 1f)
                val x = if (rtl) size.width - distance else distance
                val stroke = MasroofGlance.flowTickWidth.toPx()
                drawLine(ring, Offset(x, 0f), Offset(x, size.height), stroke * 3)
                drawLine(tick, Offset(x, 0f), Offset(x, size.height), stroke)
            }
        }
    }
}
