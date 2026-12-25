
package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.baraa.masroof.presentation.locale.formatLocalizedMoney

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.dashboard.OwedGroup
import com.baraa.masroof.application.dashboard.OwedStand
import com.baraa.masroof.application.dashboard.paidInPeriod
import java.time.LocalDate
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.ui.glance.GlanceDueTimeline
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.application.dashboard.aggregateDebitSalaryPeriodSpending
import androidx.compose.foundation.layout.Row
import com.baraa.masroof.application.dashboard.aggregateCreditSalaryPeriodSpending
import com.baraa.masroof.application.dashboard.aggregateCreditStatementSpending

@Composable
fun CardsSummaryRoute(
    viewModel: DashboardViewModel,
    initialSelectedCardKey: String? = null,
    initialSelectedDebitKey: String? = null,
    detailBackExitsSummary: Boolean = false,
    onInitialSelectionConsumed: () -> Unit = {},
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    onManageCard: (com.baraa.masroof.domain.model.Bank) -> Unit = {},
    showBack: Boolean = true,
    onUploadStatement: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsState()
    CardsSummaryPages(state, initialSelectedCardKey, initialSelectedDebitKey, detailBackExitsSummary, onInitialSelectionConsumed,
        onBack, onOpenTransaction, onManageCard, showBack, onUploadStatement)
}

@Composable
internal fun CardsSummaryPages(
    state: DashboardUiState,
    initialSelectedCardKey: String?,
    initialSelectedDebitKey: String?,
    detailBackExitsSummary: Boolean,
    onInitialSelectionConsumed: () -> Unit,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    onManageCard: (com.baraa.masroof.domain.model.Bank) -> Unit,
    showBack: Boolean = true,
    onUploadStatement: (() -> Unit)? = null,
) {
    // The card that was tapped is chosen from the first frame: choosing it in an effect showed the list for a moment first.
    var selectedCardKey by rememberSaveable { mutableStateOf(initialSelectedCardKey) }
    var selectedDebitKey by rememberSaveable { mutableStateOf(initialSelectedDebitKey) }
    // Only the card this visit was opened for backs out to where it was tapped; one picked on this page returns to the page.
    var openedForOne by rememberSaveable { mutableStateOf(initialSelectedCardKey != null || initialSelectedDebitKey != null) }
    val followedFacilities = state.followedCreditFacilities()
    val cardNetworks = state.ownedCards.associate { CardOwnershipKey.of(it) to it.cardNetwork }

    androidx.compose.runtime.LaunchedEffect(initialSelectedCardKey, initialSelectedDebitKey) {
        when {
            initialSelectedCardKey != null -> {
                selectedCardKey = initialSelectedCardKey
                openedForOne = true
                onInitialSelectionConsumed()
            }
            initialSelectedDebitKey != null -> {
                selectedDebitKey = initialSelectedDebitKey
                openedForOne = true
                onInitialSelectionConsumed()
            }
        }
    }

    val selectedCard = selectedCardKey?.let { key ->
        followedFacilities?.facilities
            ?.flatMap { it.allCards }
            ?.find { CardOwnershipKey.of(it) == key }
    }
    val selectedDebit = selectedDebitKey?.let { key ->
        followedFacilities?.debitCards?.find { CardOwnershipKey.of(it) == key }
    }

    fun clearDetailSelection() {
        if (detailBackExitsSummary && openedForOne) {
            onBack()
        } else {
            selectedDebitKey = null
            selectedCardKey = null
        }
    }

    BackHandler {
        when {
            selectedDebit != null || selectedCard != null -> clearDetailSelection()
            else -> onBack()
        }
    }

    when {
        selectedDebit != null -> {
            DebitCardDetailScreen(
                debit = selectedDebit,
                state = state,
                cardNetwork = cardNetworks[CardOwnershipKey.of(selectedDebit)] ?: selectedDebit.network,
                onBack = { clearDetailSelection() },
                onOpenTransaction = onOpenTransaction,
                onManageCard = { onManageCard(selectedDebit.bank) },
            )
        }

        selectedCard != null -> {
            CardDetailScreen(
                row = selectedCard,
                state = state,
                onBack = { clearDetailSelection() },
                onOpenTransaction = onOpenTransaction,
                onManageCard = { onManageCard(selectedCard.bank) },
                onUploadStatement = onUploadStatement,
            )
        }

        else -> {
            CardsSummaryScreen(
                state = state,
                onBack = onBack,
                onOpenCard = { row -> selectedCardKey = CardOwnershipKey.of(row) },
                onOpenDebit = { debit -> selectedDebitKey = CardOwnershipKey.of(debit) },
                cardNetworksByLast4 = cardNetworks,
                showBack = showBack,
            )
        }
    }
}

@Composable
fun CardsSummaryScreen(
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenCard: (CreditCardDashboardRow) -> Unit,
    onOpenDebit: (DebitCardOverview) -> Unit,
    cardNetworksByLast4: Map<String, com.baraa.masroof.domain.model.CardNetwork?>,
    /** False on the page the bar at the bottom opens. */
    showBack: Boolean = true,
) {
    val followedFacilities = state.followedCreditFacilities()
    var selectedTab by rememberSaveable { mutableStateOf(when {
        followedFacilities?.facilities?.isNotEmpty() == true -> "credit"
        followedFacilities?.debitCards?.isNotEmpty() == true -> "debit"
        else -> "prepaid"
    }) }
    androidx.compose.runtime.LaunchedEffect(followedFacilities) {
        val available = buildList {
            if (followedFacilities?.facilities?.isNotEmpty() == true) add("credit")
            if (followedFacilities?.debitCards?.isNotEmpty() == true) add("debit")
            if (followedFacilities?.prepaidCards?.isNotEmpty() == true) add("prepaid")
        }
        if (available.isNotEmpty() && selectedTab !in available) selectedTab = available.first()
    }
    val extended = com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors
    DashboardSummaryScaffold(
        title = stringResource(R.string.nav_visa),
        state = state,
        onBack = onBack.takeIf { showBack },
        showPeriod = !state.isCurrentPeriod,
        columns = true,
    ) {
        if (followedFacilities == null || !followedFacilities.hasContent) {
            Text(
                stringResource(R.string.dashboard_cards_summary_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
            val kinds = buildList {
                if (followedFacilities.facilities.isNotEmpty()) add("credit" to R.string.reference_credit_tab)
                if (followedFacilities.debitCards.isNotEmpty()) add("debit" to R.string.reference_mada_tab)
                if (followedFacilities.prepaidCards.isNotEmpty()) add("prepaid" to R.string.prepaid_cards_title)
            }
            if (kinds.size > 1) androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap),
                verticalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap)) {
                kinds.forEach { (kind, name) ->
                    com.baraa.masroof.presentation.common.MasroofChoice(stringResource(name), selectedTab == kind, { selectedTab = kind })
                }
            }
            when (selectedTab) {
                "credit" -> {
                    val facilities = followedFacilities.facilities
                    val glance = state.glance
                    fun openCardOf(key: String) { facilities.firstOrNull { key == it.dueKey() || key.startsWith(it.dueKey() + "#") }?.let { onOpenCard(it.primary) } }
                    // What the cards ask for by that day, and each payment of it beside its own.
                    if (glance?.owedUntil != null) {
                        OwedHeader(OwedGroup.VISA, glance)
                        CardPayments(glance) { openCardOf(it.key) }
                    }
                    facilities.forEach { facility ->
                        facility.allCards.forEach { card -> CreditCardFace(card, facility, Modifier.fillMaxWidth(), state.ownNameOf(card)) { onOpenCard(card) } }
                    }
                    PaidSection(paidInPeriod(state.commitmentsOverview.rows.filter { it.source == CommitmentDashboardSource.CREDIT_CARD }), startExpanded = false,
                        onOpenCommitment = { openCardOf(it.key) }, onOpenPayment = null)
                }
                "debit" -> followedFacilities.debitCards.forEach { debit ->
                    DebitFace(debit, state.spendingTrends?.byCard?.get(CardOwnershipKey.of(debit)), state.ownedCards, { onOpenDebit(debit) }, Modifier.fillMaxWidth())
                }
                else -> followedFacilities.prepaidCards.forEach { card ->
                    // It has no page of its own: a tap opens everything known about it under its face.
                    var open by rememberSaveable(card.key) { mutableStateOf(false) }
                    PrepaidFace(card, { open = !open }, Modifier.fillMaxWidth())
                    if (open) PrepaidCardSection(card)
                }
            }
        }
        // How the cards were used comes after what they ask for.
        if (selectedTab != "prepaid") com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
            com.baraa.masroof.presentation.common.MasroofPeriodDisplay(state.period?.let {
                FinancialPeriodUiFormatter.formatRange(androidx.compose.ui.platform.LocalContext.current, it) } ?: state.periodLabel, guidance = state.periodAdjustmentHint)
            // One card's own face already says what these would say again.
            if (selectedTab == "credit" && followedFacilities.facilities.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.metricGap)) {
                    com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_salary_spending),
                        formatLocalizedMoney(followedFacilities.aggregateCreditSalaryPeriodSpending()), extended.card, Modifier.weight(1f))
                    if (followedFacilities.facilities.sumOf { it.allCards.size } > 1) com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_statement_spending),
                        formatLocalizedMoney(followedFacilities.aggregateCreditStatementSpending()), MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                }
                SpendingTrendSection(state.spendingTrends?.creditCards, stringResource(R.string.approved_credit_daily), role = com.baraa.masroof.ui.theme.MasroofHeroRole.Card,
                    showAverage = true, chartKey = "credit")
            } else if (selectedTab == "debit" && followedFacilities.debitCards.size > 1) {
                com.baraa.masroof.presentation.common.MasroofHeroCard(
                    stringResource(R.string.approved_total_expenses),
                    formatLocalizedMoney(followedFacilities.aggregateDebitSalaryPeriodSpending()),
                    role = com.baraa.masroof.ui.theme.MasroofHeroRole.Account,
                )
                state.spendingTrends?.debitCards?.let { trend ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.metricGap)) {
                        com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.dashboard_expenses_before_refunds), formatLocalizedMoney(trend.totalBeforeRefunds),
                            extended.outflow, Modifier.weight(1f))
                        com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_refunds), formatLocalizedMoney(trend.totalRefunds),
                            extended.inflow, Modifier.weight(1f))
                    }
                }
            }
        }
        }
        }
    }
}

/**
 * Every payment the figure over them adds up, beside its day, then each kind it leaves out under a line that says why ([OwedStand]), the rows
 * of «مواعيد السداد» on the home page. One payment alone in the figure is already that figure, and its day is on the card's own face.
 */
@Composable
private fun CardPayments(glance: MoneyAtAGlance, onOpen: (CommitmentDue) -> Unit) {
    val today = LocalDate.now()
    val dues = glance.upcoming.filter { OwedGroup.of(it.source) == OwedGroup.VISA }
    val stands = dues.groupBy { glance.standOf(it, today) ?: OwedStand.ASKED }
    if (dues.size < 2 && stands.keys.all { it == OwedStand.ASKED }) return
    MasroofCard(Modifier.testTag("visa-payments")) {
        OwedStand.entries.forEach { stand ->
            val here = stands[stand] ?: return@forEach
            owedStandLine(stand, glance.owedUntil)?.let { Text(it, style = MasroofGlance.eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            GlanceDueTimeline(here.map { dueShape(it) }, Modifier.testTag(if (stand == OwedStand.ASKED) "visa-payments-now" else "visa-payments-" + stand.name.lowercase()),
                onOpen = { row -> here.firstOrNull { it.key == row.key }?.let(onOpen) })
        }
    }
}
