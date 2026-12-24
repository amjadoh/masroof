package com.baraa.masroof.presentation.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofGuidanceLabel
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.glance.GlanceBankMark
import com.baraa.masroof.ui.theme.MasroofFontWeights
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing

/**
 * One account, card or loan in a list. Its head wears the colours its tile has on the home page and its own page has inside
 * ([MasroofGlance.colours]), with the bank's written mark, so the bank is known before anything is read.
 */
@Composable
internal fun EntitySummaryCard(title: String, bank: Bank, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    subtitle: String = "",
    guidance: String? = null,
    bankLabel: String = settingsBankLabel(bank),
    /** Whose colours: the bank's, or [MasroofGlance.creditKey] for a credit card with a plastic of its own. */
    colourKey: String = bank.id,
    actionLabel: String = stringResource(R.string.reference_details),
    /** A small menu at the end of the head, drawn in the colour it is given; a card that has one opens by a tap and shows no button. */
    menu: (@Composable (Color) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit) {
    val colours = MasroofGlance.colours(colourKey)
    MasroofCard(modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier), PaddingValues(MasroofSpacing.none)) {
        Surface(Modifier.fillMaxWidth().testTag("entity-head"), color = colours.face, contentColor = colours.ink) {
            Row(Modifier.fillMaxWidth().padding(horizontal = MasroofSpacing.cardInnerPadding, vertical = MasroofSpacing.cardInnerGap),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
                GlanceBankMark(bank.id, bankInitial(settingsBankLabel(bank)), ink = colours.pillInk)
                // The name comes first; the bank (and number) sits under it.
                Column(Modifier.weight(1f)) {
                    MasroofGuidanceLabel(title, guidance,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = MasroofFontWeights.semiBold), contentColor = colours.ink)
                    Text(bankLabel, style = MaterialTheme.typography.bodySmall, color = colours.inkMuted)
                }
                menu?.invoke(colours.ink)
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = MasroofSpacing.cardInnerPadding, end = MasroofSpacing.cardInnerPadding,
            top = MasroofReference.chartHeadGap, bottom = MasroofSpacing.cardInnerPadding)) {
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
            if (onClick != null && menu == null) {
                Spacer(Modifier.height(MasroofSpacing.cardInnerGap))
                Button(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MasroofShapes.small) { Text(actionLabel) }
            }
        }
    }
}
