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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.theme.MasroofCardFace
import com.baraa.masroof.ui.theme.MasroofCardShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofSpacing

/** A small labelled figure on a card face. [hint] is a short qualifier such as "estimate". */
data class GlanceCardStat(val label: String, val value: String, val hint: String? = null)

/**
 * A credit card as a card: the bank's colour as the face, the bank's short written mark instead of a logo, the last four digits, one
 * headline figure, and up to three small figures under a hairline. Text is sand on every bank colour (checked 4.5:1).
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
    /** Share of the card limit in use, 0..1: a darker band from the trailing edge, so the card is its own chart. */
    usedShare: Float? = null,
    onClick: (() -> Unit)? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val face = MasroofGlance.bankFace(bankId)
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().drawBehind {
            usedShare?.takeIf { it > 0f }?.coerceAtMost(1f)?.let { share ->
                val band = size.width * share
                val left = if (rtl) 0f else size.width - band
                drawRect(MasroofCardFace.usedShade, Offset(left, 0f), Size(band, size.height))
                // A dark bank colour hides the shade; the hairline still shows where the used share ends.
                if (share < 1f) {
                    val edge = if (rtl) band else left
                    drawLine(MasroofCardFace.usedEdge, Offset(edge, 0f), Offset(edge, size.height), MasroofSpacing.borderWidth.toPx())
                }
            }
            val center = Offset(if (rtl) 0f else size.width, 0f)
            repeat(MasroofGlance.vaultRippleCount) { index ->
                drawCircle(MasroofGlance.onFace.copy(alpha = MasroofGlance.faceRippleAlpha),
                    radius = MasroofGlance.vaultRippleStep.toPx() * (index + 1), center = center,
                    style = Stroke(MasroofGlance.vaultRippleStroke.toPx()))
            }
        }) {
            Column(Modifier.fillMaxWidth().padding(MasroofGlance.cardFacePadding),
                verticalArrangement = Arrangement.spacedBy(MasroofGlance.innerGap)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                    GlanceBankMark(bankId, initial)
                    Text(if (glanceMarkSaysName(bankId)) "" else bankName, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall, color = MasroofGlance.onFace,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(cardNumber, style = MasroofGlance.figureSmall, color = MasroofGlance.onFaceMuted, maxLines = 1)
                }
                Column {
                    Text(headlineLabel, style = MasroofGlance.caption, color = MasroofGlance.onFaceMuted)
                    MasroofFitText(glanceMoney(headline, MasroofGlance.caption, MasroofGlance.onFaceMuted), MasroofGlance.figureLarge,
                        Modifier.fillMaxWidth(), MasroofGlance.onFace)
                }
                if (stats.isNotEmpty()) {
                    Box(Modifier.fillMaxWidth().height(MasroofSpacing.borderWidth)
                        .background(MasroofGlance.onFace.copy(alpha = MasroofGlance.faceDividerAlpha)))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
                        stats.forEach { stat ->
                            Column(Modifier.weight(1f)) {
                                Text(stat.label, style = MasroofGlance.caption, color = MasroofGlance.onFaceMuted, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                MasroofFitText(glanceMoney(stat.value, MasroofGlance.caption, MasroofGlance.onFaceMuted),
                                    MasroofGlance.figureSmall, Modifier.fillMaxWidth(), MasroofGlance.onFace)
                                stat.hint?.let {
                                    Text(it, style = MasroofGlance.caption, color = MasroofGlance.vaultAccent, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                footnote?.let { Text(it, style = MasroofGlance.caption, color = MasroofGlance.onFaceMuted) }
            }
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier, shape = MasroofCardShape, color = face,
            contentColor = MasroofGlance.onFace, content = content)
    } else {
        Surface(modifier = modifier, shape = MasroofCardShape, color = face, contentColor = MasroofGlance.onFace, content = content)
    }
}
