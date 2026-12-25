package com.baraa.masroof.ui.glance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import com.baraa.masroof.ui.components.MASROOF_FIT_MIN_SCALE
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.components.fitScale
import com.baraa.masroof.ui.components.scaledBy
import com.baraa.masroof.ui.theme.MasroofBadgeShape
import com.baraa.masroof.ui.theme.MasroofCardShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/*
 * The board (decision 2026-12-24): whatever the owner has or owes is a card of one size, read in one order: whose it is, then
 * how much. A wide card is a whole row that also says when, with three more lines on the same baselines, and a card's face
 * ([GlanceFace]) is the big one. Only the colour and the words change.
 */

/** How a card of the board is painted. [figure] is the amount's own colour; [pill] holds whose it is. */
class GlanceTileColours(val face: Color, val ink: Color, val inkMuted: Color, val figure: Color, val pill: Color, val pillInk: Color,
    val edge: BorderStroke? = null)

/** In the bank's own colour, as everywhere else the bank is drawn. */
@Composable
fun glanceBankColours(bankId: String): GlanceTileColours = MasroofGlance.colours(bankId).let {
    GlanceTileColours(it.face, it.ink, it.inkMuted, it.ink, MasroofGlance.onFace, it.pillInk, MasroofGlance.faceEdge(it.face))
}

/** On the page's own card colour: something that belongs to no bank. */
@Composable
fun glancePlainColours(figure: Color = MaterialTheme.colorScheme.onSurface): GlanceTileColours = GlanceTileColours(
    MasroofThemeExtras.extendedColors.cardSurface, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurfaceVariant, figure,
    MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onSurface,
    BorderStroke(MasroofSpacing.borderWidth, MasroofThemeExtras.extendedColors.cardBorder))

/** A tinted card for a sum of what is owed: [face] behind, [strong] for the amount. */
@Composable
fun glanceTintColours(face: Color, strong: Color): GlanceTileColours = GlanceTileColours(face, MaterialTheme.colorScheme.onSurface,
    MaterialTheme.colorScheme.onSurfaceVariant, strong, MasroofThemeExtras.extendedColors.cardSurface, strong)

/** Digits big, what follows the point small and nothing for a whole number: a small card has room for the figure only. */
fun glanceNumber(value: String): AnnotatedString {
    val point = value.lastIndexOf('.')
    if (point < 0 || value.drop(point + 1).any { !it.isDigit() }) return AnnotatedString(value)
    if (value.drop(point + 1).all { it == '0' }) return AnnotatedString(value.take(point))
    val small = SpanStyle(fontSize = MasroofGlance.caption.fontSize, fontWeight = MasroofGlance.captionStrong.fontWeight)
    return buildAnnotatedString { append(value.take(point)); withStyle(small) { append(value.drop(point)) } }
}

/**
 * Equal columns, as many as fit (three on a phone, two and then one as the font grows). Every card on it has the same
 * lines, so they come out of one height; the tallest sets the row all the same.
 */
@Composable
fun GlanceBoard(modifier: Modifier = Modifier, columnMin: Dp = MasroofGlance.tileMin, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val gap = MasroofGlance.boardGap.roundToPx()
        val least = columnMin.toPx() * fontScale.coerceAtLeast(1f)
        val columns = ((constraints.maxWidth + gap) / (least + gap)).toInt().coerceIn(1, measurables.size.coerceAtLeast(1))
        val width = (constraints.maxWidth - gap * (columns - 1)) / columns
        val placed = measurables.map { it.measure(Constraints.fixedWidth(width)) }
        val rows = placed.chunked(columns)
        val heights = rows.map { row -> row.maxOf { it.height } }
        layout(constraints.maxWidth, heights.sum() + gap * (rows.size - 1).coerceAtLeast(0)) {
            var y = 0
            rows.forEachIndexed { index, row ->
                row.forEachIndexed { column, card -> card.placeRelative(column * (width + gap), y) }
                y += heights[index] + gap
            }
        }
    }
}

/** The small card: whose it is on a pill, and how much. [corner] is a small mark drawn over the end of the amount's line. */
@Composable
fun GlanceTile(mark: String, amount: AnnotatedString, colours: GlanceTileColours, modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null, corner: (@Composable BoxScope.() -> Unit)? = null) {
    BoardCard(colours, modifier, onClick) {
        Box {
            TileLines(mark, amount, null, colours, colours.inkMuted, Modifier.fillMaxWidth(), room = if (corner != null) MasroofGlance.doubtMarkRoom else MasroofSpacing.none)
            corner?.invoke(this)
        }
    }
}

/** A mark for the corner of a small card that only tells: [description] is what a screen reader says for it. */
@Composable
fun BoxScope.GlanceTileMark(description: String, tint: Color) {
    Box(Modifier.align(Alignment.BottomEnd).size(MasroofGlance.touchTarget), contentAlignment = Alignment.Center) {
        Icon(MasroofOutlineIcons.CircleAlert, description, Modifier.size(MasroofGlance.searchIcon), tint = tint)
    }
}

/**
 * The same card with a row to itself: its three lines at the start, and beside them what it is about. [title] and [side]
 * stand on the first line, [middle] on the second, [start] and [end] on the third. [action] is a small button in the
 * corner, drawn in the ink it is given. With a large font the two halves stand under each other.
 */
@Composable
fun GlanceWideTile(mark: String, amount: AnnotatedString, note: String, title: String, colours: GlanceTileColours, modifier: Modifier = Modifier,
    noteColor: Color = colours.inkMuted, side: String? = null, start: String? = null, end: AnnotatedString? = null,
    onClick: (() -> Unit)? = null, action: (@Composable (Color) -> Unit)? = null, middle: (@Composable () -> Unit)? = null) {
    val stacked = LocalDensity.current.fontScale >= STACKED_FROM
    BoardCard(colours, modifier.fillMaxWidth(), onClick) {
        Box {
            val more: @Composable (Modifier) -> Unit = { place ->
                Column(place.padding(MasroofGlance.tilePadding), verticalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
                    Row(Modifier.fillMaxWidth().padding(end = if (action != null) MasroofGlance.tileActionRoom else MasroofSpacing.none)
                        .then(if (stacked) Modifier.heightIn(min = lineOf(MasroofGlance.tilePill)) else Modifier.oneLine(MasroofGlance.tilePill)), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        if (stacked) Text(title, Modifier.weight(1f), style = MasroofGlance.tileTitle, color = colours.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        else TileTitle(title, colours.ink, Modifier.weight(1f))
                        side?.let { Text(it, style = MasroofGlance.caption, color = colours.inkMuted, maxLines = 1) }
                    }
                    Box(Modifier.fillMaxWidth().then(if (stacked) Modifier.heightIn(min = lineOf(MasroofGlance.figure)) else Modifier.oneLine(MasroofGlance.figure)),
                        contentAlignment = Alignment.CenterStart) { middle?.invoke() }
                    if (start != null || end != null) BesideOrUnder(secondWidest = 0, firstMin = MasroofGlance.tileTextMin, Modifier.fillMaxWidth(), first = {
                        start?.let { Text(it, style = MasroofGlance.caption, color = colours.inkMuted) }
                    }, second = {
                        end?.let { Text(it, style = MasroofGlance.captionStrong, color = colours.ink) }
                    })
                }
            }
            if (stacked) Column(Modifier.fillMaxWidth()) {
                TileLines(mark, amount, note, colours, noteColor, Modifier.fillMaxWidth())
                more(Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) {
                TileLines(mark, amount, note, colours, noteColor, Modifier.weight(1f))
                more(Modifier.weight(2f))
            }
            action?.let { Box(Modifier.align(Alignment.TopEnd).offset(y = -MasroofGlance.hairGap)) { it(colours.ink) } }
        }
    }
}

/** One line that gets smaller before it is cut: the number at the end of a name is what tells two accounts apart. */
@Composable
private fun TileTitle(title: String, ink: Color, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val style = MasroofGlance.tileTitle
        val scale = remember(title, style, constraints.maxWidth, LocalDensity.current) { measurer.fitScale(AnnotatedString(title), style, constraints.maxWidth) } ?: MASROOF_FIT_MIN_SCALE
        Text(title, style = style.scaledBy(scale), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** How much of it is behind the owner, as a line in the card's own ink. */
@Composable
fun GlanceShareBar(share: Float, ink: Color, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(MasroofGlance.meterHeight).background(ink.copy(alpha = MasroofGlance.shareTrackAlpha), MasroofBadgeShape)) {
        if (share > 0f) Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(MasroofGlance.meterHeight).background(ink, MasroofBadgeShape))
    }
}

/** A heading of the board, with the sum of the cards under it at its end. */
@Composable
fun GlanceSumLine(title: String, modifier: Modifier = Modifier, label: String? = null, amount: AnnotatedString? = null,
    amountColor: Color = MaterialTheme.colorScheme.onSurface) {
    BesideOrUnder(secondWidest = 0, firstMin = MasroofGlance.dueTextMin, modifier.fillMaxWidth(), first = {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }, second = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
            label?.let { Text(it, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
            amount?.let { Text(it, style = MasroofGlance.figure, color = amountColor, maxLines = 1) }
        }
    })
}

private const val STACKED_FROM = 1.5f

/** The height of one line of [style] at the owner's font size. */
@Composable
private fun lineOf(style: TextStyle): Dp = with(LocalDensity.current) { style.lineHeight.toDp() }

/** Exactly one line of [style] high, whatever the text in it does to fit: a shrunk figure or an empty note never changes a card's size. */
@Composable
private fun Modifier.oneLine(style: TextStyle): Modifier = height(lineOf(style)).wrapContentHeight(unbounded = true)

@Composable
private fun BoardCard(colours: GlanceTileColours, modifier: Modifier, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    if (onClick != null) Surface(onClick = onClick, modifier = modifier, shape = MasroofCardShape, color = colours.face, contentColor = colours.ink,
        border = colours.edge, content = content)
    else Surface(modifier = modifier, shape = MasroofCardShape, color = colours.face, contentColor = colours.ink, border = colours.edge, content = content)
}

@Composable
private fun TileLines(mark: String, amount: AnnotatedString, note: String?, colours: GlanceTileColours, noteColor: Color, modifier: Modifier, room: Dp = MasroofSpacing.none) {
    Column(modifier.padding(MasroofGlance.tilePadding), verticalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
        Box(Modifier.oneLine(MasroofGlance.tilePill).background(colours.pill, MasroofBadgeShape).padding(horizontal = MasroofGlance.tilePillSide)) {
            Text(mark, style = MasroofGlance.tilePill, color = colours.pillInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().padding(end = room).oneLine(MasroofGlance.figure)) { MasroofFitText(amount, MasroofGlance.figure, Modifier.fillMaxWidth(), colours.figure) }
        if (note != null) Box(Modifier.fillMaxWidth().oneLine(MasroofGlance.caption)) { MasroofFitText(note, MasroofGlance.caption, Modifier.fillMaxWidth(), noteColor) }
    }
}
