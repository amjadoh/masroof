package com.baraa.masroof.presentation.dashboard

import com.baraa.masroof.application.locale.AppDigits
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.application.dashboard.CompanionPosition
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.covers
import com.baraa.masroof.application.dashboard.statementDueFor
import com.baraa.masroof.ui.glance.GlanceCardFace
import com.baraa.masroof.ui.glance.GlanceCardStat
import com.baraa.masroof.presentation.common.MasroofDetailRow
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.locale.formatLocalizedMoney
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofThemeExtras
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The one face of a credit card. The home page and the card's own page both draw this, from the same figures in the same
 * order, so opening a card never changes what it says. Nothing on it changes by a tap.
 */
@Composable
internal fun CreditCardFace(
    row: CreditCardDashboardRow,
    facility: CreditFacilityOverview?,
    modifier: Modifier = Modifier,
    /** What the owner called the card ([ownNameOf]). */
    ownName: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val bankName = AppDigits.display(com.baraa.masroof.presentation.settings.settingsBankLabel(row.bank))
    // A supplementary card shows only a due of its own: the shared one on two cards would read as two debts.
    val own = facility?.takeIf { it.primaryLast4 == row.last4 }
    // Its own statement stands on it only while it is recent and not paid: nothing takes a paid one off it.
    val statement = if (facility != null && own == null) row.statementDueFor(null)?.takeIf {
        it.dueDate?.isBefore(LocalDate.now().minusDays(STATEMENT_ON_FACE_DAYS)) == false && !row.paymentsSinceStatement.covers(it.amount)
    } else row.statementDueFor(own)
    val due = own?.nextDueShown?.let { formatLocalizedMoney(it) } ?: statement?.amount?.let { formatLocalizedMoney(it) }
    val estimate = statement != null && statement === own?.beforeClose
    // A day stands only beside an amount that is still asked for, never beside a zero or a credit.
    val dueDay = if (own != null) own.nextDueDate else statement?.takeIf { it.amount.amount.signum() > 0 }?.dueDate
    val dueHint = listOfNotNull(dueDay?.let { com.baraa.masroof.presentation.locale.formatLocalizedTransactionDate(it) },
        stringResource(R.string.home_card_estimate).takeIf { estimate }).joinToString(" · ").takeIf { it.isNotEmpty() }
    val available = row.snapshot?.negativeAvailableBalance?.let { "−${formatLocalizedMoney(it)}" }
        ?: row.snapshot?.availableBalance?.let { formatLocalizedMoney(it) }
    GlanceCardFace(
        bankId = row.bank.id,
        initial = bankInitial(bankName),
        bankName = bankName,
        cardNumber = "•• " + com.baraa.masroof.presentation.common.formatCardLast4(row.last4),
        headlineLabel = stringResource(R.string.home_card_spent_cycle),
        headline = AppDigits.display(formatLocalizedMoney(row.statementSpendingNet)),
        stats = listOf(
            GlanceCardStat(stringResource(R.string.home_card_available), AppDigits.display(available ?: unavailable)),
            GlanceCardStat(stringResource(R.string.home_card_amount_due), AppDigits.display(due ?: unavailable), dueHint?.let(AppDigits::display)),
        ),
        modifier = modifier.testTag("credit-card-face"),
        footnote = when {
            facility != null && facility.primaryLast4 != row.last4 ->
                AppDigits.display(stringResource(R.string.reference_linked_primary_caption, facility.primaryLast4))
            row.snapshot == null -> stringResource(R.string.home_card_no_data)
            else -> null
        },
        ownName = ownName,
        onClick = onClick,
    )
}

/** As long as a late statement stands on a primary card. */
private const val STATEMENT_ON_FACE_DAYS = 31L

/** The name the owner gave the card; null when he gave none, and the bank's name stands there. */
internal fun DashboardUiState.ownNameOf(card: CreditCardDashboardRow): String? =
    DashboardRegistryLabels.customName(ownedCards.firstOrNull { it.bank == card.bank && it.last4 == card.last4 }?.displayName)?.let(AppDigits::display)

@Composable
fun CreditCardDetailSummaryCard(
    row: CreditCardDashboardRow,
    zoneId: ZoneId,
    ownedCards: List<OwnedCardUi> = emptyList(),
    modifier: Modifier = Modifier,
    facility: CreditFacilityOverview? = null,
    position: CompanionPosition? = null,
    /** [CardDueCard] on the same page already says everything owed; said again here it would read as another debt. */
    owedSaidAbove: Boolean = false,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date = DateTimeFormatter.ofPattern("d MMM", locale)
    val unavailable = stringResource(R.string.dashboard_value_unavailable)
    val statement = row.statementDueFor(facility)
    val due = statement?.amount
    val settled = due != null && due.amount.signum() == 0
    MasroofCard(modifier) {
        MasroofText(stringResource(R.string.reference_card_data), style = MaterialTheme.typography.titleMedium)
        val shared = facility != null && facility.primaryLast4 != row.last4
        // The face counts from the statement; what was spent with it since the salary has no other place.
        MasroofDetailRow(stringResource(R.string.reference_salary_spending), formatLocalizedMoney(row.salaryPeriodSpendingNet))
        MasroofDetailRow(stringResource(if (shared) R.string.reference_shared_due_amount else R.string.approved_due_amount),
            facility?.nextDueShown?.let { formatLocalizedMoney(it) } ?: due?.let { formatLocalizedMoney(it) } ?: unavailable,
            guidance = if (facility != null && facility.primaryLast4 != row.last4) stringResource(R.string.approved_shared_due) else null,
            valueColor = MasroofThemeExtras.extendedColors.liability)
        if (!settled) MasroofDetailRow(stringResource(R.string.approved_due_date), statement?.dueDate?.let(date::format) ?: unavailable)
        facility?.currentOwed?.takeIf { it.amount.signum() > 0 && !owedSaidAbove }?.let {
            MasroofDetailRow(stringResource(R.string.credit_current_owed), formatLocalizedMoney(it),
                guidance = if (shared) stringResource(R.string.approved_shared_due) else null)
        }
        val used = position?.used
        val limit = position?.limit
        if (used != null && limit != null) {
            val estimated = if (position.availableEstimated) " • " + stringResource(R.string.cc_estimated) else ""
            MasroofDetailRow(AppDigits.display(stringResource(R.string.cc_used_of, money(limit)) + estimated), AppDigits.display(money(used)))
            // The face shows what the bank last said. When movements after it changed that, the used and the left are both said here, so they add up.
            val left = position.available
            val byBank = row.snapshot?.let { it.negativeAvailableBalance?.amount?.negate() ?: it.availableBalance?.amount }
            if (left != null && (byBank == null || byBank.compareTo(java.math.BigDecimal.valueOf(left, 2)) != 0)) {
                MasroofDetailRow(AppDigits.display(stringResource(R.string.cc_available_of, money(limit)) + estimated), AppDigits.display(money(left)))
            }
            CompanionParts(position, date, LocalDate.now(zoneId))
        }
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
        if (used != null && limit != null) MasroofText(
            stringResource(if (position.verified) R.string.cc_explain_verified else R.string.cc_explain_estimate),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = MasroofReference.rowVertical),
        )
    }
}

/** What the used part of the limit is made of, each only when there is some of it. */
@Composable
private fun CompanionParts(position: CompanionPosition, date: DateTimeFormatter, today: LocalDate) {
    val installment = position.installmentDue ?: 0
    if (position.unbilled > 0) MasroofDetailRow(stringResource(R.string.cc_explain_unbilled), AppDigits.display(money(position.unbilled)))
    if (installment > 0) {
        val by = position.installmentBy?.let { " · " + if (it.isBefore(today)) stringResource(R.string.card_due_late) else date.format(it) }.orEmpty()
        MasroofDetailRow(AppDigits.display(stringResource(R.string.cc_installment_due) + by), AppDigits.display(money(installment)))
        // Without an installment this is the whole amount due, which the card already says.
        position.purchasesDue?.takeIf { it > 0 }?.let { MasroofDetailRow(stringResource(R.string.cc_purchases), AppDigits.display(money(it))) }
    }
    position.credit?.takeIf { it > 0 }?.let {
        MasroofDetailRow(stringResource(R.string.cc_credit), AppDigits.display(money(it)), valueColor = MasroofThemeExtras.extendedColors.inflow)
    }
}
