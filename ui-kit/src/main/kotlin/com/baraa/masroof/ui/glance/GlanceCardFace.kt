package com.baraa.masroof.ui.glance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.theme.MasroofCardShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing

/** A small labelled figure on a card face. [hint] is a short qualifier such as "estimate". */
data class GlanceCardStat(val label: String, val value: String, val hint: String? = null)

/**
 * A credit card as a card: its own colour as the face ([MasroofGlance.creditFace]), the bank's short written mark instead of a logo, the last four digits, one
 * headline figure, and up to three small figures under a hairline. Text is checked 4.5:1 on every face.
 */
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
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val colours = MasroofGlance.creditFace(bankId)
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
                verticalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
                if (colours.noon) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        GlanceBankMark(bankId, initial, ink = colours.pillInk)
                        MasroofFitText(cardNumber, MasroofGlance.figureSmall, Modifier.fillMaxWidth(), colours.ink)
                    }
                    GlanceNoonWord(colours.ink)
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                    GlanceBankMark(bankId, initial, ink = colours.pillInk)
                    Text(if (glanceMarkSaysName(bankId)) "" else bankName, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall, color = colours.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(cardNumber, style = MasroofGlance.figureSmall, color = colours.inkMuted, maxLines = 1)
                }
                Column {
                    Text(headlineLabel, style = MasroofGlance.caption, color = colours.inkMuted)
                    MasroofFitText(glanceMoney(headline, MasroofGlance.caption, colours.inkMuted), if (colours.noon) MasroofGlance.figureCard else MasroofGlance.figureLarge,
                        Modifier.fillMaxWidth(), colours.ink)
                }
                if (stats.isNotEmpty()) {
                    Box(Modifier.fillMaxWidth().height(MasroofSpacing.borderWidth)
                        .background(colours.ink.copy(alpha = MasroofGlance.faceDividerAlpha)))
                    Row(Modifier.fillMaxWidth().drawBehind {
                        // Drawn, not laid out: fitted text cannot be asked for its height in advance.
                        if (colours.noon) drawLine(colours.ink.copy(alpha = MasroofGlance.faceDividerAlpha), Offset(size.width / 2, 0f),
                            Offset(size.width / 2, size.height), MasroofSpacing.borderWidth.toPx())
                    }, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
                        stats.forEach { stat ->
                            Column(Modifier.weight(1f)) {
                                Text(stat.label, style = MasroofGlance.caption, color = colours.inkMuted, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                MasroofFitText(glanceMoney(stat.value, MasroofGlance.caption, colours.inkMuted),
                                    if (colours.noon) MasroofGlance.figure else MasroofGlance.figureSmall, Modifier.fillMaxWidth(), colours.ink)
                                stat.hint?.let {
                                    Text(it, style = MasroofGlance.caption, color = colours.accent, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                footnote?.let { Text(it, style = MasroofGlance.caption, color = colours.inkMuted) }
            }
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
