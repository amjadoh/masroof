package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import java.time.ZoneId

@Composable
fun CardDetailScreen(
    row: CreditCardDashboardRow,
    state: DashboardUiState,
    onBack: () -> Unit,
    onOpenTransaction: (String) -> Unit,
    /** Opens this bank's card settings (network, type, account, role). */
    onManageCard: (() -> Unit)? = null,
    onUploadStatement: (() -> Unit)? = null,
) {
    val cardTransactions = DashboardSummaryTransactionFilter.forCard(
        transactions = state.allTransactions,
        bank = row.bank,
        last4 = row.last4,
        cardInvolvementByTransactionId = state.transactionCardInvolvement,
    )
    val facility = state.followedCreditFacilities()?.facilities?.firstOrNull { it.allCards.any { card -> card.bank == row.bank && card.last4 == row.last4 } }
    val title = row.displayLabel(state.ownedCards)

    DashboardSummaryScaffold(
        title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_card_detail_title),
        state = state,
        onBack = onBack,
        showPeriod = false,
    ) {
        CreditCardFace(row = row, facility = facility, modifier = Modifier.fillMaxWidth(), ownName = state.ownNameOf(row))
        // A shared due stands on its primary card only. In a month that ended, a card with no limit has only that month's
        // payments, so nothing on it can be called late or still owed.
        val owing = facility?.takeIf { it.bank == row.bank && it.primaryLast4 == row.last4 && (state.isCurrentPeriod || it.companionDue != null) }
        owing?.let { CardDueCard(it, Modifier.fillMaxWidth()) }
        CardCompanionSection(row = row, modifier = Modifier.fillMaxWidth(), onUploadStatement = onUploadStatement)
        CreditCardDetailSummaryCard(
            row = row,
            facility = facility,
            position = companionPosition(row),
            owedSaidAbove = owing != null,
            zoneId = ZoneId.systemDefault(),
            ownedCards = state.ownedCards,
            modifier = Modifier.fillMaxWidth().testTag("card-data"),
        )

        onManageCard?.let { manage ->
            com.baraa.masroof.presentation.common.MasroofOutlinedButton(manage, Modifier.fillMaxWidth()) {
                com.baraa.masroof.presentation.common.MasroofText(androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.settings_card_setup))
            }
        }
        val trend = state.spendingTrends?.byCard?.get(CardOwnershipKey.of(row))
        trend?.let { CardReferenceAverage(it) }
        SpendingTrendSection(trend, androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.approved_card_daily),
            role = com.baraa.masroof.ui.theme.MasroofHeroRole.Card, showAverage = true,
            chartKey = "card:${CardOwnershipKey.of(row)}", scopeLabel = row.displayLabel(state.ownedCards), bankId = com.baraa.masroof.ui.theme.MasroofGlance.creditKey(row.bank.id))
        DashboardSummaryTransactionsSection(
            transactions = cardTransactions,
            onOpenTransaction = onOpenTransaction,
            ownedCards = state.ownedCards,
            title = androidx.compose.ui.res.stringResource(com.baraa.masroof.R.string.reference_card_movements),
        )
    }
}
