package com.baraa.masroof.ui.glance

import androidx.compose.animation.core.spring
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.snapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.theme.MasroofAdaptiveTokens
import kotlin.math.abs

/** Where each item of a strip starts, written by its layout and read when a fling ends; never read while composing. */
class GlanceStripStarts { internal var pixels: IntArray = IntArray(0) }

/** The start a strip should rest on: the nearest one, or the next one the fling was going to. */
internal fun stripRest(now: Int, max: Int, starts: IntArray, velocity: Float): Int {
    val stops = (starts.toList() + 0 + max).map { it.coerceIn(0, max) }.distinct().sorted()
    return when {
        velocity > 0f -> stops.firstOrNull { it >= now } ?: max
        velocity < 0f -> stops.lastOrNull { it <= now } ?: 0
        else -> stops.minBy { abs(it - now) }
    }
}

@Composable
private fun rememberStripSnap(state: ScrollState, starts: GlanceStripStarts): FlingBehavior {
    val decay = rememberSplineBasedDecay<Float>()
    return remember(state, starts, decay) {
        snapFlingBehavior(object : SnapLayoutInfoProvider {
            override fun calculateApproachOffset(velocity: Float, decayOffset: Float) = decayOffset
            override fun calculateSnapOffset(velocity: Float) =
                (stripRest(state.value, state.maxValue, starts.pixels, velocity) - state.value).toFloat()
        }, decay, spring())
    }
}

/**
 * A sideways strip that rests on the start of an item. On a phone it runs from one edge of the screen to the other
 * ([edge] is the page margin it takes back), so an item leaves at the edge of the glass. Inside a wide page, where it
 * ends in the middle, its ends fade instead ([fade]).
 */
@Composable
fun GlanceStrip(starts: GlanceStripStarts, edge: Dp, modifier: Modifier = Modifier, fade: Boolean = false, content: @Composable () -> Unit) {
    val state = rememberScrollState()
    Box(Modifier.takeBackMargin(edge).then(if (fade) Modifier.fadeEnds(state) else Modifier)
        .then(modifier).horizontalScroll(state, flingBehavior = rememberStripSnap(state, starts)).padding(horizontal = edge)) { content() }
}

private fun Modifier.takeBackMargin(edge: Dp) = layout { measurable, constraints ->
    val extra = edge.roundToPx()
    val placed = measurable.measure(Constraints.fixedWidth(constraints.maxWidth + extra * 2))
    layout(constraints.maxWidth, placed.height) { placed.place(-extra, 0) }
}

private fun Modifier.fadeEnds(state: ScrollState) = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
    val soft = MasroofAdaptiveTokens.stripFade.toPx() / size.width.coerceAtLeast(1f)
    val left = Brush.horizontalGradient(0f to Color.Transparent, soft to Color.Black)
    val right = Brush.horizontalGradient(1f - soft to Color.Black, 1f to Color.Transparent)
    onDrawWithContent {
        drawContent()
        // Only the end that has more behind it is soft.
        val before = state.value > 0
        val after = state.value < state.maxValue
        val rtl = layoutDirection == LayoutDirection.Rtl
        if (if (rtl) after else before) drawRect(left, blendMode = BlendMode.DstIn)
        if (if (rtl) before else after) drawRect(right, blendMode = BlendMode.DstIn)
    }
}

/**
 * Items of one height whatever each of them holds, the height of the tallest: in a row at their own widths, or (when
 * [columnMin] is given) in as many equal columns as fit.
 */
@Composable
internal fun GlanceEvenTiles(gap: Dp, starts: GlanceStripStarts, modifier: Modifier = Modifier, columnMin: Dp? = null, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val space = gap.roundToPx()
        if (columnMin == null || !constraints.hasBoundedWidth) {
            val widths = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
            val height = measurables.indices.maxOfOrNull { measurables[it].maxIntrinsicHeight(widths[it]) } ?: 0
            val placed = measurables.mapIndexed { index, item -> item.measure(Constraints.fixed(widths[index], height)) }
            val at = IntArray(placed.size)
            for (index in 1 until placed.size) at[index] = at[index - 1] + placed[index - 1].width + space
            starts.pixels = at
            layout(placed.sumOf { it.width } + space * (placed.size - 1).coerceAtLeast(0), height) {
                placed.forEachIndexed { index, item -> item.placeRelative(at[index], 0) }
            }
        } else {
            val columns = ((constraints.maxWidth + space) / (columnMin.toPx() * fontScale.coerceAtLeast(1f) + space)).toInt().coerceIn(1, measurables.size.coerceAtLeast(1))
            val width = (constraints.maxWidth - space * (columns - 1)) / columns
            val height = measurables.maxOfOrNull { it.maxIntrinsicHeight(width) } ?: 0
            val placed = measurables.map { it.measure(Constraints.fixed(width, height)) }
            val rows = (placed.size + columns - 1) / columns
            layout(constraints.maxWidth, rows * height + space * (rows - 1).coerceAtLeast(0)) {
                placed.forEachIndexed { index, item -> item.placeRelative((index % columns) * (width + space), (index / columns) * (height + space)) }
            }
        }
    }
}
