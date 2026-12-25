package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.OwedGroup
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.components.masroofWideWindow
import com.baraa.masroof.ui.glance.GlanceBoard
import com.baraa.masroof.ui.glance.GlanceDueLine
import com.baraa.masroof.ui.glance.GlanceDueTimeline
import com.baraa.masroof.ui.glance.GlanceSumLine
import com.baraa.masroof.ui.glance.GlanceTile
import com.baraa.masroof.ui.glance.GlanceTileColours
import com.baraa.masroof.ui.glance.GlanceTileMark
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.glance.GlanceWideTile
import com.baraa.masroof.ui.glance.glanceNumber
import com.baraa.masroof.ui.glance.glancePlainColours
import com.baraa.masroof.ui.glance.glanceTintColours
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.LocalDate

/*
 * What the owner owes, on the home page (decision 2026-12-24): how much by the end of the period, over the three small
 * cards that add up to it. Each opens the page that says the same number. The vault above holds the cash and nothing else.
 */

/** A figure for a small card: digits alone, since everything on the board is in riyals; another currency still says so. */
@Composable
internal fun tileMoney(money: Money): AnnotatedString {
    val text = AppDigits.display(formatLocalizedMoney(money))
    return if (money.currency == Currency.SAR) glanceNumber(text.substringBeforeLast(' ')) else AnnotatedString(text)
}

/** «المستحق لين 20 يناير»: the same words wherever the same figure stands. The day and its month stay on one line. */
@Composable
internal fun owedUntilLabel(until: LocalDate): String =
    AppDigits.display(stringResource(R.string.home_owed_until, formatLocalizedTransactionDate(until, "d MMMM").replace(' ', '\u00A0')))

/** How [OwedGroup] is coloured wherever its sum stands. */
@Composable
internal fun owedColours(group: OwedGroup): GlanceTileColours = MasroofThemeExtras.extendedColors.let {
    when (group) {
        OwedGroup.VISA -> glanceTintColours(it.cardSoft, it.card)
        OwedGroup.LOANS -> glanceTintColours(it.accountSoft, it.account)
        OwedGroup.COMMITMENTS -> glanceTintColours(it.liabilitySoft, it.liability)
    }
}

/** What is asked for by the end of the period, over its parts, each the sum of the page that shows it. */
@Composable
internal fun HomeOwed(glance: MoneyAtAGlance?, onOpenVisa: () -> Unit, onOpenCommitments: (OwedGroup) -> Unit, modifier: Modifier = Modifier) {
    val until = glance?.owedUntil ?: return
    val today = LocalDate.now()
    if (glance.owedThisMonth.amount.signum() == 0) {
        MasroofText(AppDigits.display(stringResource(R.string.home_owed_none, formatLocalizedTransactionDate(until, "d MMMM").replace(' ', '\u00A0'))),
            modifier.fillMaxWidth().testTag("home-owed-none"), style = MasroofGlance.eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(modifier.fillMaxWidth().testTag("home-owed"), verticalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) {
        GlanceSumLine(owedUntilLabel(until), amount = tileMoney(glance.owedThisMonth))
        GlanceBoard {
            for (group in listOf(OwedGroup.VISA, OwedGroup.COMMITMENTS, OwedGroup.LOANS)) {
                val late = glance.owedIn(group, today).any { it.state == DueState.OVERDUE }
                GlanceTile(stringResource(group.title), tileMoney(glance.owedTotal(group, today)), owedColours(group),
                    Modifier.testTag("home-owed-${group.name.lowercase()}"),
                    onClick = { if (group == OwedGroup.VISA) onOpenVisa() else onOpenCommitments(group) },
                    corner = if (!late) null else ({ GlanceTileMark(stringResource(R.string.owed_has_late), MasroofThemeExtras.extendedColors.outflow) }))
            }
        }
    }
}

private val OwedGroup.title: Int get() = when (this) {
    OwedGroup.VISA -> R.string.nav_visa
    OwedGroup.COMMITMENTS -> R.string.approved_commitments
    OwedGroup.LOANS -> R.string.dashboard_loans_summary_screen_title
}

/** How many payments make up a group's sum, or that one of them is late, and whether it is. */
@Composable
private fun owedNote(dues: List<CommitmentDue>): Pair<String, Boolean> = when {
    dues.any { it.state == DueState.OVERDUE } -> stringResource(R.string.owed_has_late) to true
    dues.isEmpty() -> stringResource(R.string.owed_nothing) to false
    else -> AppDigits.display(pluralStringResource(R.plurals.owed_payments, dues.size, dues.size)) to false
}

/**
 * What a group's page opens with: its card on the home page, wide, saying the same name, figure and note, with the group's
 * own payments of the next 30 days on the line. A period that is over asks for nothing, so there it is only the name.
 */
@Composable
internal fun OwedHeader(group: OwedGroup, glance: MoneyAtAGlance?, modifier: Modifier = Modifier) {
    val tagged = modifier.testTag("owed-${group.name.lowercase()}")
    val until = glance?.owedUntil
    if (until == null) {
        GlanceSumLine(stringResource(group.title), tagged)
        return
    }
    val today = LocalDate.now()
    val (note, late) = owedNote(glance.owedIn(group, today))
    val colours = owedColours(group)
    GlanceWideTile(
        mark = stringResource(group.title),
        amount = tileMoney(glance.owedTotal(group, today)),
        note = note,
        title = owedUntilLabel(until),
        colours = colours,
        modifier = tagged,
        noteColor = if (late) MasroofThemeExtras.extendedColors.outflow else colours.inkMuted,
        start = stringResource(R.string.home_due_today),
        end = AnnotatedString(AppDigits.display(stringResource(R.string.home_upcoming_day30))),
        middle = { GlanceDueLine(glance.dueWithin().filter { OwedGroup.of(it.source) == group }.map { dueShape(it) }, surface = colours.face) },
    )
}

private const val NEAREST_SHOWN = 3

/**
 * The nearest payment on a wide card, with every payment of the next 30 days as a dot on its line. A tap lists them all
 * under it; a wide page has room for the first ones from the start.
 */
@Composable
internal fun HomeUpcoming(glance: MoneyAtAGlance?, onOpenDue: (CommitmentDue) -> Unit, modifier: Modifier = Modifier, open: Boolean = false) {
    val coming = glance?.dueWithin().orEmpty()
    val today = LocalDate.now()
    // A shortfall the figures above leave out is not the nearest payment while a real one stands.
    val nearest = coming.firstOrNull { !MoneyAtAGlance.isUnsure(it, today) } ?: coming.firstOrNull() ?: return
    var all by rememberSaveable { mutableStateOf(open) }
    val shapes = coming.map { dueShape(it) }
    val shape = shapes[coming.indexOf(nearest)]
    val others = shapes.filter { it.key != nearest.key }
    val beside = if (masroofWideWindow()) NEAREST_SHOWN else 0
    val listed = if (all) shapes else others.take(beside)
    // Nothing waits behind the card once the list under it says everything: a tap then opens the payment itself.
    val folds = all || others.size > beside
    val colors = MasroofThemeExtras.extendedColors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) {
        GlanceWideTile(
            mark = stringResource(R.string.home_nearest_due),
            amount = tileMoney(nearest.amount),
            note = if (shape.stateNeedsLook) shape.meta + " · " + shape.state else shape.meta,
            title = shape.title,
            colours = glancePlainColours(colors.liability),
            modifier = Modifier.testTag("home-upcoming-card"),
            noteColor = when (shape.tone) {
                GlanceTone.Late -> colors.outflow
                GlanceTone.Soon -> colors.liability
                GlanceTone.Calm -> glancePlainColours().inkMuted
            },
            start = stringResource(R.string.home_due_today),
            end = AnnotatedString(AppDigits.display(stringResource(R.string.home_upcoming_day30))),
            onClick = { if (folds) all = !all else onOpenDue(nearest) },
            action = if (!folds) null else (@Composable { ink: Color -> Icon(if (all) MasroofOutlineIcons.ChevronUp else MasroofOutlineIcons.ChevronDown,
                stringResource(if (all) R.string.home_upcoming_hide else R.string.home_upcoming_all),
                Modifier.padding(MasroofGlance.tilePadding).size(MasroofGlance.searchIcon), tint = ink) }),
            middle = { GlanceDueLine(shapes) },
        )
        if (listed.isNotEmpty()) MasroofCard(Modifier.testTag("home-upcoming-list")) {
            GlanceDueTimeline(listed, onOpen = { row -> coming.firstOrNull { it.key == row.key }?.let(onOpenDue) })
        }
    }
}
