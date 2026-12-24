package com.baraa.masroof.ui.glance

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import com.baraa.masroof.ui.components.MasroofFitText
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.theme.MasroofBadgeShape
import com.baraa.masroof.ui.theme.MasroofCardShape
import kotlinx.coroutines.launch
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
    /** One small line under the figure: how many accounts it adds up and how fresh it is. */
    detail: String? = null,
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
        }, propagateMinConstraints = true) {
            Column(Modifier.fillMaxWidth().padding(MasroofGlance.vaultPadding), verticalArrangement = Arrangement.SpaceBetween) {
              // Three bands share whatever height the page behind gives: the label, the figure, what is owed.
              Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                  Text(label, Modifier.weight(1f), style = MasroofGlance.eyebrow, color = MasroofGlance.onVaultMuted)
                  if (onClick != null) Icon(if (rtl) MasroofOutlineIcons.ChevronLeft else MasroofOutlineIcons.ChevronRight, null,
                      Modifier.size(MasroofGlance.searchIcon), tint = MasroofGlance.onVaultMuted)
              }
              Column(Modifier.fillMaxWidth().padding(vertical = MasroofGlance.tightGap)) {
                if (amount == null) {
                    Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MasroofGlance.onVault)
                } else {
                    MasroofFitText(glanceMoney(amount, MasroofGlance.vaultUnit, MasroofGlance.onVaultMuted),
                        MasroofGlance.vaultNumber, Modifier.fillMaxWidth().testTag("home-cash-total"), MasroofGlance.onVault)
                    if (detail != null) Text(detail, Modifier.testTag("home-cash-detail"), style = MasroofGlance.caption,
                        color = MasroofGlance.onVaultMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
              }
              Column(Modifier.fillMaxWidth()) {
                if (owedLabel != null && owedAmount != null) {
                    Box(Modifier.fillMaxWidth().height(MasroofSpacing.borderWidth)
                        .background(MasroofGlance.onVault.copy(alpha = MasroofGlance.vaultDividerAlpha)))
                    Spacer(Modifier.height(MasroofGlance.innerGap))
                    BesideOrUnder(secondWidest = 0, firstMin = MasroofGlance.dueTextMin, Modifier.fillMaxWidth(), first = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
                            Box(Modifier.size(MasroofGlance.tightGap).background(MasroofGlance.vaultAccent, CircleShape))
                            Text(owedLabel, style = MasroofGlance.eyebrow, color = MasroofGlance.onVaultMuted)
                        }
                    }, second = {
                        Text(glanceMoney(owedAmount, MasroofGlance.caption), style = MasroofGlance.figure,
                            color = MasroofGlance.vaultAccent, maxLines = 1)
                    })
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

/** One bank on the home page. [amount] is null when nothing is known yet. [doubtful] marks a figure that needs a look. */
data class GlanceBank(
    val bankId: String,
    val name: String,
    val amount: AnnotatedString?,
    val note: String,
    val doubtful: Boolean,
)

/** Every bank as a small card of the board, all in view: the colour and the mark say whose the money is. */
@Composable
fun GlanceBankBoard(
    banks: List<GlanceBank>,
    unknownAmount: String,
    doubtfulDescription: String,
    onOpen: (GlanceBank) -> Unit,
    onWhyDoubtful: (GlanceBank) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (banks.isEmpty()) return
    GlanceBoard(modifier.testTag("home-bank-board")) {
        banks.forEach { bank ->
            val colours = glanceBankColours(bank.bankId)
            GlanceTile(
                mark = MasroofGlance.bankShortMark(bank.bankId) ?: bank.name,
                amount = bank.amount ?: AnnotatedString(unknownAmount),
                note = bank.note,
                colours = colours,
                modifier = Modifier.testTag("home-bank-tile").semantics { contentDescription = bank.name },
                onClick = { onOpen(bank) },
                corner = if (!bank.doubtful) null else ({
                    // Drawn over the last line's end, so its touch area never makes a tile taller than its neighbours.
                    IconButton(onClick = { onWhyDoubtful(bank) }, modifier = Modifier.align(Alignment.BottomEnd).size(MasroofGlance.touchTarget)
                        .testTag("home-doubt-mark").semantics { contentDescription = doubtfulDescription }) {
                        Icon(MasroofOutlineIcons.CircleAlert, null, Modifier.size(MasroofGlance.searchIcon), tint = MasroofGlance.colours(bank.bankId).accent)
                    }
                }),
            )
        }
    }
}

/** The bank's own short written name on a sand pill, in the bank's colour. [fallback] is used for banks without one. */
@Composable
fun GlanceBankMark(bankId: String, fallback: String, modifier: Modifier = Modifier, ink: Color = MasroofGlance.colours(bankId).pillInk) {
    Box(modifier.background(MasroofGlance.onFace, MasroofBadgeShape)
        .padding(horizontal = MasroofGlance.markHorizontal, vertical = MasroofGlance.markVertical), contentAlignment = Alignment.Center) {
        Text(MasroofGlance.bankShortMark(bankId) ?: fallback, style = MasroofGlance.bankMarkText,
            color = ink, maxLines = 1)
    }
}

/** True when the mark already spells the bank's name in Arabic, so the name need not be repeated beside it. */
fun glanceMarkSaysName(bankId: String): Boolean =
    MasroofGlance.bankShortMark(bankId)?.any { it in '\u0600'..'\u06FF' } == true

/**
 * Two pages in one place: the first sets the height, the second is drawn to the same size, and a sideways drag (or a
 * tap on the dots) moves between them. Used for the cash vault and the month's in-and-out behind it.
 */
@Composable
fun GlanceSwipePages(
    firstDescription: String,
    secondDescription: String,
    modifier: Modifier = Modifier,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableIntStateOf(0) }
    // 0 is the first page, 1 the second: a share of the width, so a fold or a turn keeps the page whatever the new width.
    val offset = remember { Animatable(page.toFloat()) }
    val measured = remember { IntArray(1) }
    fun settle(to: Int) { page = to; scope.launch { offset.animateTo(to.toFloat(), tween(MasroofGlance.motionMillis / 2)) } }
    // Composes again only when the nearer page changes, not on every frame of the drag.
    val onSecond by remember { derivedStateOf { offset.value > 0.5f } }
    Column(modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Layout(content = { Box(propagateMinConstraints = true) { first() }; Box(propagateMinConstraints = true) { second() } },
            modifier = Modifier.fillMaxWidth().clipToBounds().testTag("home-vault-pages").draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { delta ->
                    scope.launch { offset.snapTo((offset.value + (if (rtl) delta else -delta) / measured[0].coerceAtLeast(1)).coerceIn(0f, 1f)) }
                },
                onDragStopped = { velocity ->
                    val forward = if (rtl) velocity else -velocity
                    settle(when {
                        forward > MasroofGlance.swipeVelocity -> 1
                        forward < -MasroofGlance.swipeVelocity -> 0
                        offset.value > 0.5f -> 1
                        else -> 0
                    })
                })) { measurables, constraints ->
            val pageWidth = constraints.maxWidth
            measured[0] = pageWidth
            // The second page has no text that refits itself, so its natural height can be asked for up front.
            val floor = measurables[1].minIntrinsicHeight(pageWidth)
            val front = measurables[0].measure(Constraints(pageWidth, pageWidth, floor))
            val back = measurables[1].measure(Constraints.fixed(pageWidth, front.height))
            layout(pageWidth, front.height) {
                val shift = (offset.value * pageWidth).toInt()
                front.placeRelative(-shift, 0)
                back.placeRelative(pageWidth - shift, 0)
            }
        }
        // Low on purpose: Compose already gives a small target the full touch size around it without moving anything.
        Row(Modifier.height(MasroofGlance.pageDotsHeight).testTag("home-vault-dots")
            .clickable(onClickLabel = if (onSecond) firstDescription else secondDescription) { settle(if (onSecond) 0 else 1) }
            .padding(horizontal = MasroofSpacing.sectionGap)
            .semantics { contentDescription = if (onSecond) secondDescription else firstDescription },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofGlance.tightGap)) {
            listOf(!onSecond, onSecond).forEach { active ->
                Box(Modifier.size(if (active) MasroofGlance.pageDotActive else MasroofGlance.pageDot, MasroofGlance.pageDot)
                    .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape))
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
