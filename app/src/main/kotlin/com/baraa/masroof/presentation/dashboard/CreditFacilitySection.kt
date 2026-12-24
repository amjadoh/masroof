package com.baraa.masroof.presentation.dashboard

import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.domain.model.CardNetwork
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.formatCardLast4

@Composable
fun DebitCardDetailSummaryCard(debit: DebitCardOverview, network: CardNetwork?, modifier: Modifier = Modifier,
    trend: com.baraa.masroof.application.dashboard.DailySpendingTrend? = null, ownedCards: List<OwnedCardUi> = emptyList()) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        DebitFace(debit, trend, ownedCards, onClick = null, modifier = Modifier.fillMaxWidth())
        MasroofCard {
            Text(stringResource(R.string.reference_card_data), style = MaterialTheme.typography.titleMedium)
            com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.reference_card_type), debitCardTypeLabel(network))
            com.baraa.masroof.presentation.common.MasroofDetailRow(stringResource(R.string.dashboard_debit_card_linked_account),
                debit.linkedAccountLabel ?: debit.linkedAccountMaskedNumber?.let { formatCardLast4(it) }
                    ?: stringResource(R.string.dashboard_value_unavailable))
        }
    }
}
