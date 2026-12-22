package com.baraa.masroof.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import com.baraa.masroof.ui.theme.MasroofAdaptiveTokens
import com.baraa.masroof.ui.theme.MasroofSpacing

/** Whether the app window is wide enough for tabs at the side: an unfolded phone, a tablet, a wide split screen. */
@Composable
fun masroofWideWindow(): Boolean {
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { width.toDp() } >= MasroofAdaptiveTokens.railFrom
}

/** How many columns of at least [MasroofAdaptiveTokens.columnMin] fit in [width] pixels: one or two. */
internal fun Density.masroofColumnCount(width: Int): Int {
    val min = MasroofAdaptiveTokens.columnMin.toPx() * fontScale.coerceAtLeast(1f)
    return if (width >= min * 2 + MasroofAdaptiveTokens.columnGap.toPx()) 2 else 1
}

private data class SecondColumn(val second: Boolean) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?) = this@SecondColumn
}

/** Puts a child of [MasroofColumns] in the second column when there is one. */
fun Modifier.inSecondColumn(second: Boolean = true): Modifier = this then SecondColumn(second)

/**
 * Children under each other on a phone; in two columns when both have room. The children are the same ones in the same
 * order either way, so what they remember (a scroll, a chosen page) survives folding and unfolding.
 */
@Composable
fun MasroofColumns(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val columns = masroofColumnCount(constraints.maxWidth)
        val between = MasroofAdaptiveTokens.columnGap.roundToPx()
        val under = MasroofSpacing.sectionGap.roundToPx()
        val width = (constraints.maxWidth - between * (columns - 1)) / columns
        val placed = measurables.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
        val column = measurables.map { if (columns == 2 && (it.parentData as? SecondColumn)?.second == true) 1 else 0 }
        // An empty child takes no gap: a hidden section leaves no hole.
        val bottom = IntArray(2)
        val top = placed.mapIndexed { index, child ->
            if (child.height == 0) return@mapIndexed bottom[column[index]]
            val at = bottom[column[index]].let { if (it == 0) 0 else it + under }
            bottom[column[index]] = at + child.height
            at
        }
        layout(constraints.maxWidth, maxOf(bottom[0], bottom[1])) {
            placed.forEachIndexed { index, child -> child.placeRelative(column[index] * (width + between), top[index]) }
        }
    }
}
