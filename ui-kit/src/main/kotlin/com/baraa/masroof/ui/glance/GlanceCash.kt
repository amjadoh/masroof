package com.baraa.masroof.ui.glance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.theme.MasroofCardShape
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/** Digits carry the figure; the currency mark and sign sit beside them smaller and lighter. Typography only. */
fun glanceMoney(value: String, unit: TextStyle, unitColor: Color = Color.Unspecified): AnnotatedString {
    val amount = Regex("[+\\-\u2212]?[0-9][0-9,.]*").find(value) ?: return AnnotatedString(value)
    val small = SpanStyle(fontSize = unit.fontSize, fontWeight = unit.fontWeight, color = unitColor)
    return buildAnnotatedString {
        withStyle(small) { append(value.substring(0, amount.range.first)) }
        append(amount.value)
        withStyle(small) { append(value.substring(amount.range.last + 1)) }
    }
}

/** A round mark with one letter in the bank's colour: tells banks apart without using anyone's logo. */
@Composable
fun GlanceBankAvatar(bankId: String, initial: String, modifier: Modifier = Modifier, small: Boolean = false) {
    val dark = MasroofGlance.isDark()
    val background = if (dark) MasroofGlance.bankMark(bankId, true) else MasroofGlance.bankFace(bankId)
    val content = if (dark) MasroofGlance.faceInk else MasroofGlance.onFace
    Box(modifier.size(if (small) MasroofGlance.avatarSmall else MasroofGlance.avatar).background(background, CircleShape),
        contentAlignment = Alignment.Center) {
        Text(initial, style = MasroofGlance.avatarLetter, color = content, maxLines = 1)
    }
}

/**
 * The cash figure in its emerald vault: one label, one big number, and (only when something is owed) one saffron line
 * under it. The owed amount is shown beside the cash, never subtracted from it.
 */
@Composable
fun GlanceVault(
    label: String,
    amount: String?,
    emptyText: String,
    modifier: Modifier = Modifier,
    owedLabel: String? = null,
    owedAmount: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val content: @Composable () -> Unit = {
        Box(Modifier.fillMaxWidth().drawBehind {
            // Sand ripples from the far corner, away from the text.
            val center = Offset(if (rtl) 0f else size.width, size.height)
            repeat(MasroofGlance.vaultRippleCount) { index ->
                drawCircle(MasroofGlance.onVault.copy(alpha = MasroofGlance.vaultRippleAlpha),
                    radius = MasroofGlance.vaultRippleStep.toPx() * (index + 1), center = center,
                    style = Stroke(MasroofGlance.vaultRippleStroke.toPx()))
            }
        }) {
            Column(Modifier.fillMaxWidth().padding(MasroofGlance.vaultPadding)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                    Text(label, Modifier.weight(1f), style = MasroofGlance.eyebrow, color = MasroofGlance.onVaultMuted)
                    if (onClick != null) Icon(if (rtl) MasroofOutlineIcons.ChevronLeft else MasroofOutlineIcons.ChevronRight, null,
                        Modifier.size(MasroofGlance.searchIcon), tint = MasroofGlance.onVaultMuted)
                }
                Spacer(Modifier.height(MasroofGlance.tightGap))
                if (amount == null) {
                    Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MasroofGlance.onVault)
                } else {
                    MasroofFitText(glanceMoney(amount, MasroofGlance.vaultUnit, MasroofGlance.onVaultMuted),
                        MasroofGlance.vaultNumber, Modifier.fillMaxWidth().testTag("home-cash-total"), MasroofGlance.onVault)
                }
                if (owedLabel != null && owedAmount != null) {
                    Spacer(Modifier.height(MasroofGlance.innerGap))
                    Box(Modifier.fillMaxWidth().height(MasroofSpacing.borderWidth)
                        .background(MasroofGlance.onVault.copy(alpha = MasroofGlance.vaultDividerAlpha)))
                    Spacer(Modifier.height(MasroofGlance.innerGap))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        Box(Modifier.size(MasroofGlance.tightGap).background(MasroofGlance.vaultAccent, CircleShape))
                        Text(owedLabel, Modifier.weight(1f), style = MasroofGlance.eyebrow, color = MasroofGlance.onVaultMuted)
                        Text(glanceMoney(owedAmount, MasroofGlance.caption), style = MasroofGlance.figure,
                            color = MasroofGlance.vaultAccent, maxLines = 1)
                    }
                }
            }
        }
    }
    val tagged = modifier.fillMaxWidth().testTag("home-cash-card")
    if (onClick != null) {
        Surface(onClick = onClick, modifier = tagged, shape = MasroofCardShape, color = MasroofGlance.vault(),
            contentColor = MasroofGlance.onVault, content = content)
    } else {
        Surface(modifier = tagged, shape = MasroofCardShape, color = MasroofGlance.vault(),
            contentColor = MasroofGlance.onVault, content = content)
    }
}

/** One bank in the strip under the vault. [share] is its part of the cash (0 when it holds none). */
data class GlanceBank(
    val bankId: String,
    val initial: String,
    val name: String,
    val amount: String?,
    val note: String?,
    val share: Float,
    val doubtful: Boolean = false,
)

/**
 * Where the cash sits: a bar split by bank, then one tile per bank in the same order and colour. A bank whose figure
 * is not certain carries a small saffron mark that opens only the doubtful items.
 */
@Composable
fun GlanceBankStrip(
    banks: List<GlanceBank>,
    unknownAmount: String,
    doubtfulDescription: String,
    onOpen: () -> Unit,
    onOpenDoubtful: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (banks.isEmpty()) return
    val dark = MasroofGlance.isDark()
    val colors = MasroofThemeExtras.extendedColors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        val holding = banks.filter { it.share > 0f }
        if (holding.size > 1) {
            Row(Modifier.fillMaxWidth().height(MasroofGlance.splitBarHeight),
                horizontalArrangement = Arrangement.spacedBy(MasroofGlance.hairGap)) {
                holding.forEach { bank ->
                    Box(Modifier.weight(bank.share).height(MasroofGlance.splitBarHeight)
                        .background(MasroofGlance.bankMark(bank.bankId, dark), RoundedCornerShape(MasroofGlance.splitBarRadius)))
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("home-bank-strip"),
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.carouselGap)) {
            banks.forEach { bank ->
                Surface(onClick = onOpen, shape = MasroofShapes.large, color = colors.cardSurface,
                    border = BorderStroke(MasroofSpacing.borderWidth, colors.cardBorder),
                    modifier = Modifier.widthIn(min = MasroofGlance.bankTileWidth).heightIn(min = MasroofGlance.touchTarget)) {
                    Column(Modifier.padding(MasroofGlance.innerGap), verticalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                            GlanceBankAvatar(bank.bankId, bank.initial, small = true)
                            Text(bank.name, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(bank.amount?.let { glanceMoney(it, MasroofGlance.caption, MaterialTheme.colorScheme.onSurfaceVariant) }
                                ?: AnnotatedString(unknownAmount),
                                style = if (bank.amount != null) MasroofGlance.figure else MasroofGlance.caption,
                                color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                            if (bank.doubtful) {
                                IconButton(onClick = onOpenDoubtful, modifier = Modifier.size(MasroofGlance.touchTarget)
                                    .testTag("home-doubt-mark").semantics { contentDescription = doubtfulDescription }) {
                                    Icon(MasroofOutlineIcons.CircleAlert, null, Modifier.size(MasroofGlance.searchIcon),
                                        tint = colors.highlightText)
                                }
                            }
                        }
                        bank.note?.let {
                            Text(it, style = MasroofGlance.caption, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A quiet line for money whose reading is not certain. It exists only when there is such money, and one tap opens
 * exactly those items. Saffron text on the page, no box: a note, not an alarm.
 */
@Composable
fun GlanceDoubtLine(text: String, action: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MasroofThemeExtras.extendedColors
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = MasroofGlance.touchTarget).testTag("home-doubt-line"),
        shape = MasroofShapes.small, color = Color.Transparent, contentColor = colors.highlightText) {
        Row(Modifier.padding(horizontal = MasroofGlance.tightGap), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
            Icon(MasroofOutlineIcons.CircleAlert, null, Modifier.size(MasroofGlance.searchIcon))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(action, style = MasroofGlance.captionStrong, textAlign = TextAlign.End)
        }
    }
}

/** The period as one slim line: previous, the range, next, and room for one action. Replaces the tall period card on home. */
@Composable
fun GlancePeriodBar(
    label: String,
    previousDescription: String,
    nextDescription: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onPrevious, modifier = Modifier.size(MasroofGlance.touchTarget).testTag("period-previous")) {
            Icon(if (rtl) MasroofOutlineIcons.ChevronRight else MasroofOutlineIcons.ChevronLeft, previousDescription,
                Modifier.size(MasroofGlance.searchIcon), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(label, Modifier.weight(1f).testTag("period-range"), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
        IconButton(onClick = onNext, modifier = Modifier.size(MasroofGlance.touchTarget).testTag("period-next")) {
            Icon(if (rtl) MasroofOutlineIcons.ChevronLeft else MasroofOutlineIcons.ChevronRight, nextDescription,
                Modifier.size(MasroofGlance.searchIcon), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(MasroofGlance.tightGap))
            trailing()
        }
    }
}
