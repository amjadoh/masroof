package com.baraa.masroof.presentation.dashboard

import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.application.dashboard.CompanionPosition
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.statementDueFor
import androidx.compose.foundation.layout.fillMaxWidth
import com.baraa.masroof.ui.glance.GlanceCardFace
import com.baraa.masroof.ui.glance.GlanceCardStat
import com.baraa.masroof.presentation.common.MasroofDetailRow
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The one face of a card on its own page, in the look it has on the home page. Tapping it swaps what is left for what is used. */
@Composable
internal fun CreditCardDetailFace(
    row: CreditCardDashboardRow,
    modifier: Modifier = Modifier,
    facility: CreditFacilityOverview? = null,
    position: CompanionPosition? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = DateTimeFormatter.ofPattern("d MMM", locale)
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val statement = row.statementDueFor(facility)
    val bankName = com.baraa.masroof.application.locale.AppDigits.display(com.baraa.masroof.presentation.settings.settingsBankLabel(row.bank))
    val shownDue = facility?.nextDueShown?.let { formatLocalizedMoney(it) } ?: statement?.amount?.let { formatLocalizedMoney(it) }
    var showUsed by rememberSaveable(row.bank.id, row.last4) { mutableStateOf(false) }
    val used = position?.used
    val limit = position?.limit?.let { money(it) }
    val swapped = showUsed && used != null && limit != null
    val label = when {
        limit == null || position.available == null -> stringResource(R.string.approved_available_balance)
        swapped -> stringResource(R.string.cc_used_of, limit)
        else -> stringResource(R.string.cc_available_of, limit)
    } + if (position?.availableEstimated == true) " • " + stringResource(R.string.cc_estimated) else ""
    val available = position?.available?.let { money(it) }
        ?: row.snapshot?.negativeAvailableBalance?.let { "−${formatLocalizedMoney(it)}" }
        ?: row.snapshot?.availableBalance?.let { formatLocalizedMoney(it) } ?: unavailable
    val shade by animateFloatAsState(position?.usedShare ?: 0f, label = "used-share")
    GlanceCardFace(
        bankId = row.bank.id,
        initial = bankInitial(bankName),
        bankName = bankName,
        cardNumber = "•• " + com.baraa.masroof.presentation.common.formatCardLast4(row.last4),
        headlineLabel = com.baraa.masroof.application.locale.AppDigits.display(label),
        headline = if (swapped) money(used) else available,
        stats = listOfNotNull(
            GlanceCardStat(stringResource(R.string.home_card_spent_cycle), formatLocalizedMoney(row.statementSpendingNet)),
            GlanceCardStat(stringResource(R.string.home_card_amount_due), shownDue ?: unavailable,
                statement?.dueDate?.let { com.baraa.masroof.application.locale.AppDigits.display(date.format(it)) }),
            facility?.currentOwed?.takeIf { it.amount.signum() > 0 }?.let {
                GlanceCardStat(stringResource(R.string.card_face_owed_now), formatLocalizedMoney(it), stringResource(R.string.home_card_estimate))
            },
        ),
        modifier = modifier.fillMaxWidth().testTag("companion-card-face"),
        footnote = if (facility != null && facility.primaryLast4 != row.last4) com.baraa.masroof.application.locale.AppDigits.display(stringResource(R.string.reference_linked_primary_caption, facility.primaryLast4)) else null,
        usedShare = shade,
        onClick = if (used != null) ({ showUsed = !showUsed }) else null,
    )
}

@Composable
fun CreditCardDetailSummaryCard(
    row: CreditCardDashboardRow,
    zoneId: ZoneId,
    ownedCards: List<OwnedCardUi> = emptyList(),
    modifier: Modifier = Modifier,
    facility: CreditFacilityOverview? = null,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = DateTimeFormatter.ofPattern("d MMM", locale)
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val statement = row.statementDueFor(facility)
    val due = statement?.amount
    val dueDate = statement?.dueDate
    MasroofCard(modifier) {
        com.baraa.masroof.presentation.common.MasroofText(stringResource(R.string.reference_card_data), style = MaterialTheme.typography.titleMedium)
        val shared = facility != null && facility.primaryLast4 != row.last4
        MasroofDetailRow(stringResource(if (shared) R.string.reference_shared_due_amount else R.string.approved_due_amount),
            facility?.nextDueShown?.let { formatLocalizedMoney(it) } ?: due?.let { formatLocalizedMoney(it) } ?: unavailable,
            guidance = if (facility != null && facility.primaryLast4 != row.last4) stringResource(R.string.approved_shared_due) else null,
            valueColor = com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors.liability)
        MasroofDetailRow(stringResource(R.string.approved_due_date), dueDate?.let(date::format) ?: unavailable)
        val registry = ownedCards.firstOrNull { it.bank == row.bank && it.last4 == row.last4 }
        val cardTypeLabel = when {
            registry?.cardRole == com.baraa.masroof.domain.model.CardRole.SUPPLEMENTARY ||
                (facility != null && facility.primaryLast4 != row.last4) -> R.string.reference_supplementary_credit_type
            registry?.cardRole == com.baraa.masroof.domain.model.CardRole.PRIMARY -> R.string.reference_primary_credit_type
            else -> R.string.reference_credit_type
        }
        MasroofDetailRow(stringResource(R.string.reference_card_type), stringResource(cardTypeLabel))
        row.snapshot?.updatedAt?.let { MasroofDetailRow(stringResource(R.string.approved_balance_date), date.format(it.atZone(zoneId))) }
        if (facility != null && facility.primaryLast4 != row.last4) {
            MasroofDetailRow(stringResource(R.string.approved_linked_primary), "•• " + com.baraa.masroof.presentation.common.formatCardLast4(facility.primaryLast4), divider = false)
        }
    }
}
