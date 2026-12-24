package com.baraa.masroof.ui.glance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.theme.MasroofCardShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing

/** A small labelled figure on a card face. [hint] is a short qualifier such as "estimate". */
data class GlanceCardStat(val label: String, val value: String, val hint: String? = null)

/** What a face says: whose it is, one headline figure, and up to three small ones under a hairline. */
data class GlanceFaceText(
    val initial: String,
    val name: String,
    val number: String,
    val headlineLabel: String,
    val headline: String,
    val stats: List<GlanceCardStat>,
    val footnote: String? = null,
)

/** A credit card as a card: its own colour as the face ([MasroofGlance.creditFace]). */
@Composable
fun GlanceCardFace(
    bankId: String,
    initial: String,
    bankName: String,
    cardNumber: String,
    headlineLabel: String,
    headline: String,
    stats: List<GlanceCardStat>,
    modifier: Modifier = Modifier,
    footnote: String? = null,
    onClick: (() -> Unit)? = null,
) = GlanceFace(MasroofGlance.creditFace(bankId), bankId,
    GlanceFaceText(initial, if (glanceMarkSaysName(bankId)) "" else bankName, cardNumber, headlineLabel, headline, stats, footnote), modifier, onClick)

/**
 * One size and one order for everything the owner has at a bank, an account, a card or a loan: the bank's short written
 * mark instead of a logo, the name and the last digits, the headline figure, then the small figures. Only the colour and
 * the words change, so a page of them is a stack of equal cards. Text is checked 4.5:1 on every face.
 *
 * [action] is a small button at the end of the head (a loan's menu), drawn in the ink it is given.
 */
@Composable
fun GlanceFace(
    colours: MasroofGlance.CardColours,
    bankId: String,
    text: GlanceFaceText,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    action: (@Composable (Color) -> Unit)? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val face = colours.face
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().drawBehind {
            val center = Offset(if (rtl) 0f else size.width, 0f)
            // The plastic with the word on it is plain.
            if (!colours.noon) repeat(MasroofGlance.vaultRippleCount) { index ->
                drawCircle(colours.ink.copy(alpha = MasroofGlance.faceRippleAlpha),
                    radius = MasroofGlance.vaultRippleStep.toPx() * (index + 1), center = center,
                    style = Stroke(MasroofGlance.vaultRippleStroke.toPx()))
            }
        }) {
            Column(Modifier.fillMaxWidth().padding(MasroofGlance.cardFacePadding),
                verticalArrangement = Arrangement.spacedBy(MasroofGlance.faceGap)) {
                FaceHead(colours, bankId, text, action)
                Column {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        Text(text.headlineLabel, Modifier.weight(1f), style = MasroofGlance.caption, color = colours.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // Beside the label, not under the figures: a face with something to add is no taller than the others.
                        text.footnote?.let { Text(it, style = MasroofGlance.caption, color = colours.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    MasroofFitText(glanceMoney(text.headline, MasroofGlance.caption, colours.inkMuted), MasroofGlance.figureLarge, Modifier.fillMaxWidth(), colours.ink)
                }
                if (text.stats.isNotEmpty()) FaceStats(colours, text.stats)
            }
            // The word stands over the head's empty end, so the card that carries it is of the same size.
            if (colours.noon) GlanceNoonWord(colours.ink, Modifier.align(Alignment.TopEnd).padding(MasroofGlance.cardFacePadding))
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = MasroofCardShape, color = face,
            contentColor = colours.ink, border = MasroofGlance.faceEdge(face), content = content)
    } else {
        Surface(modifier = modifier, shape = MasroofCardShape, color = face, contentColor = colours.ink,
            border = MasroofGlance.faceEdge(face), content = content)
    }
}

@Composable
private fun FaceHead(colours: MasroofGlance.CardColours, bankId: String, text: GlanceFaceText, action: (@Composable (Color) -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
        GlanceBankMark(bankId, text.initial, ink = colours.pillInk)
        Text(text.number, style = MasroofGlance.figureSmall, color = colours.ink, maxLines = 1)
        Text(if (colours.noon) "" else text.name, Modifier.weight(1f), style = MasroofGlance.tileTitle, color = colours.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        action?.invoke(colours.ink)
    }
}

@Composable
private fun FaceStats(colours: MasroofGlance.CardColours, stats: List<GlanceCardStat>) {
    // With a large font the hint gets a line of its own, there even when it says nothing, so all faces stay of one height.
    val under = LocalDensity.current.fontScale >= HINT_UNDER_FROM
    Box(Modifier.fillMaxWidth().height(MasroofSpacing.borderWidth)
        .background(colours.ink.copy(alpha = MasroofGlance.faceDividerAlpha)))
    Row(Modifier.fillMaxWidth().drawBehind {
        // Drawn, not laid out: fitted text cannot be asked for its height in advance.
        if (stats.size == 2) drawLine(colours.ink.copy(alpha = MasroofGlance.faceDividerAlpha), Offset(size.width / 2, 0f),
            Offset(size.width / 2, size.height), MasroofSpacing.borderWidth.toPx())
    }, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        stats.forEach { stat ->
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                    Text(stat.label, Modifier.weight(1f), style = MasroofGlance.caption, color = colours.inkMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!under) stat.hint?.let { Text(it, style = MasroofGlance.captionStrong, color = colours.accent, maxLines = 1) }
                }
                MasroofFitText(glanceMoney(stat.value, MasroofGlance.caption, colours.inkMuted), MasroofGlance.figure, Modifier.fillMaxWidth(), colours.ink)
                if (under) Text(stat.hint ?: "\u00A0", style = MasroofGlance.captionStrong, color = colours.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private const val HINT_UNDER_FROM = 1.3f
