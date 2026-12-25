package com.baraa.masroof.presentation.dashboard

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CardDuePart
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.DueCertainty
import com.baraa.masroof.application.dashboard.DueState
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.glance.GlanceDue
import com.baraa.masroof.ui.glance.GlanceDueParts
import com.baraa.masroof.ui.glance.GlanceTone
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * What is owed on a card, right under its face: each amount beside the day it is asked for, and what they add up to.
 * These are the figures the face, the home page and the reminder say ([CreditFacilityOverview.dueParts]); nothing here is
 * summed again, and nothing waits for a tap.
 */
@Composable
internal fun CardDueCard(facility: CreditFacilityOverview, modifier: Modifier = Modifier) {
    val parts = facility.dueParts
    val owed = facility.currentOwed
    val sentence = when {
        parts.isNotEmpty() -> null
        facility.facilityDue == null && facility.companionDue == null -> {
            // The bank's balance is here and only the card's limit is missing: the card under this one asks for it.
            if (facility.primary.snapshot?.let { it.availableBalance ?: it.negativeAvailableBalance } != null) return
            stringResource(R.string.cc_waiting_balance)
        }
        owed != null && owed.isNegative -> stringResource(R.string.card_due_credit, formatLocalizedMoney(SignedMoneyAmount(owed.amount.negate(), owed.currency)))
        owed == null || owed.amount.signum() == 0 -> stringResource(R.string.card_due_nothing)
        else -> null
    }
    // Bought after the statement on a card with no limit saved: an amount, and no day to put beside it. It is in the total all the same.
    val partial = !facility.everythingOwedHasADay
    val estimate = if (parts.isEmpty() || partial) " · " + stringResource(R.string.home_card_estimate) else ""
    val total = owed?.takeIf { (parts.size != 1 || partial) && it.amount.signum() > 0 }?.let {
        stringResource(R.string.card_due_now) + estimate to AppDigits.display(formatLocalizedMoney(it))
    }
    MasroofCard(modifier.testTag("card-due")) {
        if (sentence != null) MasroofText(AppDigits.display(sentence), style = MaterialTheme.typography.titleSmall)
        else GlanceDueParts(parts.map { dueShape(it, LocalDate.now(ZoneId.systemDefault())) }, total = total)
    }
}

/** The row of «مواعيد السداد», named for what the amount is: the day of the bank's statement stands out, and one past its date is red. */
@Composable
private fun dueShape(part: CardDuePart, today: LocalDate): GlanceDue {
    val days = part.payBy?.let { ChronoUnit.DAYS.between(today, it) }
    val late = days != null && days < 0
    val name = stringResource(when (part.kind) {
        CardDuePart.Kind.STATEMENT -> R.string.card_due_statement
        CardDuePart.Kind.AFTER_STATEMENT -> R.string.card_due_after
        CardDuePart.Kind.WHOLE -> R.string.card_due_now
    })
    val row = dueShape(CommitmentDue(key = "card-${part.kind.name.lowercase()}", name = name, source = CommitmentDashboardSource.CREDIT_CARD, amount = part.amount,
        dueDate = part.payBy, daysUntil = days, state = if (late) DueState.OVERDUE else DueState.UPCOMING, certainty = DueCertainty.CONFIRMED))
    return row.copy(
        state = "",
        meta = if (late) stringResource(R.string.card_due_late) else row.meta,
        badgeTone = if (part.kind == CardDuePart.Kind.STATEMENT) maxOf(row.tone, GlanceTone.Soon) else row.tone,
    )
}
