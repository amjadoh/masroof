package com.baraa.masroof.ui.glance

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.layout.Layout
import androidx.compose.runtime.remember
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.theme.MasroofBadgeShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/** How loud a due is: coral when late, saffron when a few days away, quiet otherwise. */
enum class GlanceTone { Calm, Soon, Late }

/**
 * One payment still ahead. [position] places it on the 30-day ruler (0 = today, 1 = day 30; null = no date).
 * [confirmed] is false while the date or amount is the app's own estimate: drawn dashed and hollow.
 */
data class GlanceDue(
    val key: String,
    val day: String,
    val month: String,
    val title: String,
    val meta: String,
    /** How sure it is, on a small pill; empty for a row that has nothing to say about it. */
    val state: String,
    val confirmed: Boolean,
    val amount: String,
    val tone: GlanceTone = GlanceTone.Calm,
    val note: String? = null,
    val position: Float? = null,
    val stateNeedsLook: Boolean = false,
    /** False when the row has nowhere to lead; it is then plain text, not a button. */
    val canOpen: Boolean = true,
    /** Of the day's badge alone, where it stands out more than the rest of the row. */
    val badgeTone: GlanceTone = tone,
)

@Composable
private fun toneColor(tone: GlanceTone): Color = when (tone) {
    GlanceTone.Late -> MasroofThemeExtras.extendedColors.outflow
    GlanceTone.Soon -> MasroofThemeExtras.extendedColors.highlightText
    GlanceTone.Calm -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * The next 30 days as one line read from today: a tick per week and a dot per payment. Filled dots are confirmed,
 * hollow ones expected. The rows under it carry the names and amounts, so the ruler itself is decoration for
 * screen readers.
 */
@Composable
fun GlanceDueRuler(dues: List<GlanceDue>, startLabel: String, endLabel: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().clearAndSetSemantics { }) {
        DueLine(dues, MasroofThemeExtras.extendedColors.cardSurface, Modifier.fillMaxWidth().height(MasroofGlance.rulerHeight))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(startLabel, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(endLabel, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The ruler alone, as high as one line of a figure: the wide card it stands in, on [surface], names its ends itself. */
@Composable
fun GlanceDueLine(dues: List<GlanceDue>, modifier: Modifier = Modifier, surface: Color = MasroofThemeExtras.extendedColors.cardSurface) =
    DueLine(dues, surface, modifier.fillMaxWidth().height(MasroofGlance.lineRulerHeight).clearAndSetSemantics { })

@Composable
private fun DueLine(dues: List<GlanceDue>, surface: Color, modifier: Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val line = MaterialTheme.colorScheme.outline
    val marks = rulerMarks(dues)
    val colors = GlanceTone.entries.map { toneColor(it) }
    Canvas(modifier) {
        val inset = (MasroofGlance.rulerDot + MasroofGlance.rulerDotRing).toPx()
        val span = size.width - inset * 2
        val y = size.height / 2
        fun x(share: Float) = if (rtl) size.width - inset - span * share else inset + span * share
        drawLine(line, Offset(x(0f), y), Offset(x(1f), y), MasroofGlance.rulerLine.toPx())
        val tick = MasroofGlance.rulerTick.toPx()
        repeat(WEEK_TICKS) { week ->
            val at = x(week * WEEK_SHARE)
            drawLine(line, Offset(at, y - tick), Offset(at, y + tick), MasroofGlance.rulerLine.toPx())
        }
        val radius = MasroofGlance.rulerDot.toPx()
        val apart = (radius + MasroofGlance.rulerDotRing.toPx()) * 2 + MasroofGlance.rulerDotGap.toPx()
        spreadMarks(marks, if (span > 0f) apart / span else 1f).forEach { (share, tone, confirmed) ->
            val center = Offset(x(share), y)
            val color = colors[tone.ordinal]
            drawCircle(surface, radius + MasroofGlance.rulerDotRing.toPx(), center)
            if (confirmed) drawCircle(color, radius, center)
            else drawCircle(color, radius - MasroofGlance.rulerDotRing.toPx() / 2, center, style = Stroke(MasroofGlance.rulerDotRing.toPx()))
        }
    }
}

/** One dot: where it is on the ruler, how loud, and whether everything it stands for is confirmed. */
internal data class RulerMark(val share: Float, val tone: GlanceTone, val confirmed: Boolean) {
    operator fun plus(other: RulerMark) = RulerMark((share + other.share) / 2, maxOf(tone, other.tone), confirmed && other.confirmed)
}

/** Payments of the same day are one dot, as loud as the loudest of them. */
internal fun rulerMarks(dues: List<GlanceDue>): List<RulerMark> = dues.mapNotNull { due -> due.position?.let { RulerMark(it.coerceIn(0f, 1f), due.tone, due.confirmed) } }
    .groupBy { it.share }.map { (_, same) -> same.reduce(RulerMark::plus) }.sortedBy { it.share }

/**
 * Moves dots of neighbouring days apart until no two are nearer than [apart] (a share of the ruler), each as little as
 * possible and never past the ends. When there are more than fit, the nearest ones are drawn as one.
 */
internal fun spreadMarks(marks: List<RulerMark>, apart: Float): List<RulerMark> {
    val kept = marks.sortedBy { it.share }.toMutableList()
    while (kept.size > 1 && apart * (kept.size - 1) > 1f) {
        val nearest = (1 until kept.size).minBy { kept[it].share - kept[it - 1].share }
        kept[nearest - 1] = kept[nearest - 1] + kept.removeAt(nearest)
    }
    val at = FloatArray(kept.size) { kept[it].share }
    for (index in 1 until at.size) at[index] = maxOf(at[index], at[index - 1] + apart)
    if (at.isNotEmpty()) at[at.size - 1] = minOf(at.last(), 1f)
    for (index in at.size - 2 downTo 0) at[index] = minOf(at[index], at[index + 1] - apart)
    return kept.mapIndexed { index, mark -> mark.copy(share = at[index].coerceIn(0f, 1f)) }
}

private const val WEEK_TICKS = 5
private const val WEEK_SHARE = 7f / 30f

/** The dues as a timeline: a date badge on a rail, the name and when, and the amount at the end of the row. */
@Composable
fun GlanceDueTimeline(dues: List<GlanceDue>, modifier: Modifier = Modifier, onOpen: ((GlanceDue) -> Unit)? = null) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rail = MaterialTheme.colorScheme.outline
    val widest = widestAmount(dues.map { it.amount })
    Column(modifier.fillMaxWidth()) {
        dues.forEachIndexed { index, due ->
            val first = index == 0
            val last = index == dues.lastIndex
            DueRow(due, widest, (if (onOpen != null && due.canOpen) Modifier.clickable { onOpen(due) } else Modifier)
                .drawBehind {
                    val half = MasroofGlance.dateBadge.toPx() * fontScale.coerceAtLeast(1f) / 2
                    val x = if (rtl) size.width - half else half
                    val middle = MasroofGlance.timelineRowGap.toPx() + half
                    val from = if (first) middle else 0f
                    val to = if (last) middle else size.height
                    if (to > from) drawLine(rail, Offset(x, from), Offset(x, to), MasroofGlance.railWidth.toPx())
                })
        }
    }
}

/**
 * The parts one amount is made of, each beside its own day, and under them the line that adds them up: the rows of
 * [GlanceDueTimeline], parted by hairlines because they are a sum. [total] is a label and an amount; null when one part is all.
 */
@Composable
fun GlanceDueParts(parts: List<GlanceDue>, modifier: Modifier = Modifier, total: Pair<String, String>? = null) {
    val widest = widestAmount(parts.map { it.amount } + listOfNotNull(total?.second))
    Column(modifier.fillMaxWidth()) {
        parts.forEachIndexed { index, part ->
            if (index > 0) PartLine()
            DueRow(part, widest, Modifier.semantics(mergeDescendants = true) { })
        }
        total?.let { (label, amount) ->
            if (parts.isNotEmpty()) PartLine()
            BesideOrUnder(widest, MasroofGlance.dueTextMin, Modifier.fillMaxWidth().padding(vertical = MasroofGlance.timelineRowGap)
                .semantics(mergeDescendants = true) { }, first = {
                Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            }, second = {
                Text(glanceMoney(amount, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant),
                    style = MasroofGlance.sentence, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            })
        }
    }
}

@Composable
private fun PartLine() = HorizontalDivider(Modifier.padding(vertical = MasroofGlance.timelineRowGap), color = MaterialTheme.colorScheme.outlineVariant)

/** One choice for a whole list: when its widest amount leaves too little for a name, every amount goes under its name. */
@Composable
private fun widestAmount(amounts: List<String>): Int {
    val measurer = rememberTextMeasurer()
    return remember(amounts, measurer) {
        amounts.maxOfOrNull { measurer.measure(glanceMoney(it, MasroofGlance.caption), MasroofGlance.figure, softWrap = false, maxLines = 1).size.width } ?: 0
    }
}

/** A payment's line: its day on a badge, its name and when, and its amount at the end. */
@Composable
private fun DueRow(due: GlanceDue, widest: Int, modifier: Modifier) {
    Row(Modifier.fillMaxWidth().heightIn(min = MasroofGlance.touchTarget).then(modifier)
        .padding(vertical = MasroofGlance.timelineRowGap)
        .testTag("due-row-${due.key}"),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
        DateBadge(due)
        BesideOrUnder(widest, MasroofGlance.dueTextMin, Modifier.weight(1f).padding(top = MasroofGlance.hairGap), first = {
            Column(verticalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
                Text(due.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap),
                    verticalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
                    Text(due.meta, style = MasroofGlance.caption, color = toneColor(due.tone))
                    // Where the rows say where they come from, a word on how sure they are would only repeat it.
                    if (due.state.isNotEmpty()) StatePill(due.state, due.stateNeedsLook)
                }
                due.note?.let { Text(it, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }, second = {
            Text(glanceMoney(due.amount, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant),
                style = MasroofGlance.figure, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        })
    }
}

/**
 * [second] at the end of the line and [first] in what is left. When [secondWidest] would leave less than [firstMin]
 * (a narrow phone, a large font), [second] goes under [first], so neither is squeezed or cut.
 */
@Composable
internal fun BesideOrUnder(secondWidest: Int, firstMin: Dp, modifier: Modifier, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    Layout(content = { Box { first() }; Box { second() } }, modifier = modifier) { (text, figure), constraints ->
        val width = constraints.maxWidth
        val gap = MasroofGlance.innerGap.roundToPx()
        val end = figure.measure(Constraints(maxWidth = width))
        val left = width - maxOf(end.width, secondWidest) - gap
        if (left >= firstMin.toPx() * fontScale.coerceAtLeast(1f)) {
            val start = text.measure(Constraints(maxWidth = left))
            // One line beside one line shares its middle; a name of several lines keeps the amount beside its first.
            val height = maxOf(start.height, end.height)
            layout(width, height) {
                start.placeRelative(0, if (start.height < end.height) (height - start.height) / 2 else 0)
                end.placeRelative(width - end.width, 0)
            }
        } else {
            val start = text.measure(Constraints(maxWidth = width))
            layout(width, start.height + end.height) {
                start.placeRelative(0, 0)
                end.placeRelative(0, start.height)
            }
        }
    }
}

@Composable
private fun DateBadge(due: GlanceDue) {
    val colors = MasroofThemeExtras.extendedColors
    val tone = toneColor(due.badgeTone)
    val fill = when {
        !due.confirmed -> colors.cardSurface
        due.badgeTone == GlanceTone.Late -> colors.outflowSoft
        due.badgeTone == GlanceTone.Soon -> colors.highlight
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val ink = when (due.badgeTone) {
        GlanceTone.Late -> colors.outflow
        GlanceTone.Soon -> colors.highlightText
        GlanceTone.Calm -> MaterialTheme.colorScheme.onSurface
    }
    val shape = RoundedCornerShape(MasroofGlance.dateBadgeRadius)
    // Grows with the font, so the month is never cut.
    Box(Modifier.size(MasroofGlance.dateBadge * LocalDensity.current.fontScale.coerceAtLeast(1f)).background(fill, shape).drawBehind {
        if (!due.confirmed) {
            val stroke = MasroofGlance.railWidth.toPx()
            val dash = MasroofGlance.railDash.toPx()
            drawRoundRect(tone, Offset(stroke / 2, stroke / 2),
                androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                CornerRadius(MasroofGlance.dateBadgeRadius.toPx()),
                style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
        }
    }, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(due.day, style = MasroofGlance.dateDay, color = ink, maxLines = 1)
            if (due.month.isNotEmpty()) Text(due.month, style = MasroofGlance.dateMonth, color = ink, maxLines = 1)
        }
    }
}

@Composable
private fun StatePill(text: String, needsLook: Boolean) {
    val colors = MasroofThemeExtras.extendedColors
    Surface(shape = MasroofBadgeShape, color = if (needsLook) colors.highlight else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (needsLook) colors.highlightText else MaterialTheme.colorScheme.onSurfaceVariant) {
        Text(text, Modifier.padding(horizontal = MasroofGlance.statePillHorizontal, vertical = MasroofGlance.statePillVertical),
            style = MasroofGlance.caption, maxLines = 1)
    }
}

/** Two figures side by side under a small label each (the next 7 days, the next 30); under each other when one needs more than its half. */
@Composable
fun GlanceStatPair(firstLabel: String, firstValue: String, secondLabel: String, secondValue: String, modifier: Modifier = Modifier) {
    Layout(modifier = modifier.fillMaxWidth(), content = {
        listOf(firstLabel to firstValue, secondLabel to secondValue).forEach { (label, value) ->
            Column {
                Text(label, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(glanceMoney(value, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant),
                    style = MasroofGlance.figure, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
            }
        }
    }) { sides, constraints ->
        val gap = MasroofSpacing.sectionGap.roundToPx()
        val half = (constraints.maxWidth - gap) / 2
        val beside = sides.all { it.maxIntrinsicWidth(Constraints.Infinity) <= half }
        val placed = sides.map { it.measure(Constraints(maxWidth = if (beside) half else constraints.maxWidth)) }
        layout(constraints.maxWidth, if (beside) placed.maxOf { it.height } else placed.sumOf { it.height } + MasroofGlance.tightGap.roundToPx()) {
            placed[0].placeRelative(0, 0)
            if (beside) placed[1].placeRelative(half + gap, 0) else placed[1].placeRelative(0, placed[0].height + MasroofGlance.tightGap.roundToPx())
        }
    }
}
