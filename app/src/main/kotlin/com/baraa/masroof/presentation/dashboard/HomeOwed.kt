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
import com.baraa.masroof.ui.glance.GlanceTone
import com.baraa.masroof.ui.glance.GlanceWideTile
import com.baraa.masroof.ui.glance.glanceNumber
import com.baraa.masroof.ui.glance.glancePlainColours
import com.baraa.masroof.ui.glance.glanceTintColours
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.LocalDate

/*
 * What the owner owes, on the home page (decision 2026-12-24): the vault says how much by the end of the period, and
 * three small cards say of what. They add up to the vault's figure, and each opens the page that says the same number.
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

/** The vault's «المستحق» split by the page that shows it. */
@Composable
internal fun HomeOwed(glance: MoneyAtAGlance?, onOpenVisa: () -> Unit, onOpenCommitments: () -> Unit, modifier: Modifier = Modifier) {
    val until = glance?.owedUntil ?: return
    val today = LocalDate.now()
    if (glance.owedThisMonth.amount.signum() == 0) {
        MasroofText(AppDigits.display(stringResource(R.string.home_owed_none, formatLocalizedTransactionDate(until, "d MMMM").replace(' ', '\u00A0'))),
            modifier.fillMaxWidth().testTag("home-owed-none"), style = MasroofGlance.eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(modifier.fillMaxWidth().testTag("home-owed"), verticalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) {
        GlanceSumLine(owedUntilLabel(until))
        GlanceBoard {
            for ((group, name) in listOf(OwedGroup.VISA to R.string.nav_visa, OwedGroup.COMMITMENTS to R.string.approved_commitments,
                OwedGroup.LOANS to R.string.dashboard_loans_summary_screen_title)) {
                val dues = glance.owedIn(group, today)
                val late = dues.any { it.state == DueState.OVERDUE }
                val colours = owedColours(group)
                GlanceTile(stringResource(name), tileMoney(glance.owedTotal(group, today)),
                    when {
                        late -> stringResource(R.string.owed_has_late)
                        dues.isEmpty() -> stringResource(R.string.owed_nothing)
                        else -> AppDigits.display(pluralStringResource(R.plurals.owed_payments, dues.size, dues.size))
                    },
                    colours, Modifier.testTag("home-owed-${group.name.lowercase()}"),
                    noteColor = if (late) MasroofThemeExtras.extendedColors.outflow else colours.inkMuted,
                    onClick = if (group == OwedGroup.VISA) onOpenVisa else onOpenCommitments)
            }
        }
    }
}

private const val NEAREST_SHOWN = 3

/**
 * The nearest payment on a wide card, with every payment of the next 30 days as a dot on its line. A tap lists them all
 * under it; a wide page has room for the first ones from the start.
 */
@Composable
internal fun HomeUpcoming(glance: MoneyAtAGlance?, onOpenDue: (CommitmentDue) -> Unit, modifier: Modifier = Modifier, open: Boolean = false) {
    val coming = glance?.dueWithin().orEmpty()
    val nearest = coming.firstOrNull() ?: return
    var all by rememberSaveable { mutableStateOf(open) }
    val shapes = coming.map { dueShape(it) }
    val listed = if (all) coming.size else if (masroofWideWindow()) NEAREST_SHOWN else 0
    val shape = shapes.first()
    val colors = MasroofThemeExtras.extendedColors
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MasroofGlance.boardGap)) {
        GlanceWideTile(
            mark = stringResource(R.string.home_nearest_due),
            amount = tileMoney(nearest.amount),
            note = shape.meta,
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
            onClick = { all = !all },
            action = { ink -> Icon(if (all) MasroofOutlineIcons.ChevronUp else MasroofOutlineIcons.ChevronDown,
                stringResource(if (all) R.string.home_upcoming_hide else R.string.home_upcoming_all),
                Modifier.padding(MasroofGlance.tilePadding).size(MasroofGlance.searchIcon), tint = ink) },
            middle = { GlanceDueLine(shapes) },
        )
        if (listed > 0) MasroofCard(Modifier.testTag("home-upcoming-list")) {
            GlanceDueTimeline(shapes.take(listed), onOpen = { row -> coming.firstOrNull { it.key == row.key }?.let(onOpenDue) })
        }
    }
}
