
package com.baraa.masroof.presentation.dashboard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.baraa.masroof.presentation.common.MasroofSectionHeader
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.application.dashboard.aggregateDebitSalaryPeriodSpending
import java.time.ZoneId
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
) {
    val state by viewModel.uiState.collectAsState()
    CardsSummaryPages(state, initialSelectedCardKey, initialSelectedDebitKey, detailBackExitsSummary, onInitialSelectionConsumed,
        onBack, onOpenTransaction, onManageCard)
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
) {
    // The card that was tapped is chosen from the first frame: choosing it in an effect showed the list for a moment first.
    var selectedCardKey by rememberSaveable { mutableStateOf(initialSelectedCardKey) }
    var selectedDebitKey by rememberSaveable { mutableStateOf(initialSelectedDebitKey) }
    val followedFacilities = state.followedCreditFacilities()
    val cardNetworks = state.ownedCards.associate { CardOwnershipKey.of(it) to it.cardNetwork }

    androidx.compose.runtime.LaunchedEffect(initialSelectedCardKey, initialSelectedDebitKey) {
        when {
            initialSelectedCardKey != null -> {
                selectedCardKey = initialSelectedCardKey
                onInitialSelectionConsumed()
            }
            initialSelectedDebitKey != null -> {
                selectedDebitKey = initialSelectedDebitKey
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
        if (detailBackExitsSummary) {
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
            )
        }

        else -> {
            CardsSummaryScreen(
                state = state,
                onBack = onBack,
                onOpenCard = { row -> selectedCardKey = CardOwnershipKey.of(row) },
                onOpenDebit = { debit -> selectedDebitKey = CardOwnershipKey.of(debit) },
                cardNetworksByLast4 = cardNetworks,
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
    val locale = LocalConfiguration.current.locales[0]

    DashboardSummaryScaffold(
        title = stringResource(R.string.dashboard_cards_summary_screen_title),
        state = state,
        onBack = onBack,
        showPeriod = true,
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
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap), verticalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.shortcutGap)) {
                com.baraa.masroof.presentation.common.MasroofChoice(stringResource(R.string.reference_credit_tab), selectedTab == "credit", { selectedTab = "credit" })
                com.baraa.masroof.presentation.common.MasroofChoice(stringResource(R.string.reference_mada_tab), selectedTab == "debit", { selectedTab = "debit" })
                if (followedFacilities.prepaidCards.isNotEmpty()) com.baraa.masroof.presentation.common.MasroofChoice(
                    stringResource(R.string.prepaid_cards_title), selectedTab == "prepaid", { selectedTab = "prepaid" })
            }
            if (selectedTab == "credit" && followedFacilities.facilities.isNotEmpty()) {
                DashboardSummaryHeroCard(spec = creditFacilitiesSummaryHeroSpec(followedFacilities, locale))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.metricGap)) {
                    com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_salary_spending),
                        formatLocalizedMoney(followedFacilities.aggregateCreditSalaryPeriodSpending()), com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors.card, Modifier.weight(1f))
                    com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_statement_spending),
                        formatLocalizedMoney(followedFacilities.aggregateCreditStatementSpending()), MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                }
                SpendingTrendSection(state.spendingTrends?.creditCards, stringResource(R.string.approved_credit_daily), role = com.baraa.masroof.ui.theme.MasroofHeroRole.Card,
                    showAverage = true, chartKey = "credit")
            } else if (selectedTab == "debit") {
                com.baraa.masroof.presentation.common.MasroofHeroCard(
                    stringResource(R.string.approved_total_expenses),
                    formatLocalizedMoney(followedFacilities.aggregateDebitSalaryPeriodSpending()),
                    role = com.baraa.masroof.ui.theme.MasroofHeroRole.Account,
                )
                state.spendingTrends?.debitCards?.let { trend ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(com.baraa.masroof.ui.theme.MasroofReference.metricGap)) {
                        com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.dashboard_expenses_before_refunds), formatLocalizedMoney(trend.totalBeforeRefunds),
                            com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors.outflow, Modifier.weight(1f))
                        com.baraa.masroof.presentation.common.MasroofMetric(stringResource(R.string.reference_refunds), formatLocalizedMoney(trend.totalRefunds),
                            com.baraa.masroof.ui.theme.MasroofThemeExtras.extendedColors.inflow, Modifier.weight(1f))
                    }
                }
            }
        }
        com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
            MasroofSectionHeader(title = stringResource(R.string.reference_followed_cards))
            if (selectedTab == "credit") followedFacilities.facilities.forEach { facility ->
                CreditFacilityCard(
                    facility = facility,
                    cardNetworksByLast4 = cardNetworksByLast4,
                    zoneId = ZoneId.systemDefault(),
                    ownedCards = state.ownedCards,
                    modifier = Modifier.fillMaxWidth(),
                    onOpenCard = onOpenCard,
                    trends = state.spendingTrends?.byCard.orEmpty(),
                )
            }
            if (selectedTab == "debit") followedFacilities.debitCards.forEach { debit ->
                DebitCardSummaryTile(
                    debit = debit,
                    network = cardNetworksByLast4[CardOwnershipKey.of(debit)] ?: debit.network,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenDebit(debit) },
                    trend = state.spendingTrends?.byCard?.get(CardOwnershipKey.of(debit)),
                    ownedCards = state.ownedCards,
                )
            }
            if (selectedTab == "prepaid") followedFacilities.prepaidCards.forEach { PrepaidCardSection(it) }
        }
        }
        }
    }
}
