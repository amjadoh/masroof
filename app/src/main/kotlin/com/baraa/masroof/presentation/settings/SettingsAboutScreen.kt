
package com.baraa.masroof.presentation.settings

import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofOutlinedButton as OutlinedButton
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.baraa.masroof.BuildConfig
import com.baraa.masroof.R
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.IconLabelRow
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofLogo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsAboutScreen(
    appVersion: String,
    logErrorCount: Int = 0,
    onBack: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenDesignCatalog: () -> Unit = {},
    bankCatalog: com.baraa.masroof.application.patterns.PatternCatalog? = null,
    onOpenBanks: () -> Unit = {},
    onShowGuideAgain: () -> Unit = {},
) {
    Box(modifier = Modifier.fillMaxSize()) {
        MasroofSecondaryScaffold(
            title = stringResource(R.string.settings_about_section),
            onBack = onBack,
            backContentDescription = stringResource(R.string.settings_back),
        ) { contentModifier ->
            Column(
                modifier = contentModifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(SettingsSpacing.sectionGap),
            ) {
            MasroofCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = MasroofSpacing.periodDisplayHorizontalPadding + MasroofSpacing.borderWidth,
                vertical = com.baraa.masroof.ui.theme.MasroofReference.aboutVertical + MasroofSpacing.borderWidth)) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
                    MasroofLogo(size = com.baraa.masroof.ui.theme.MasroofReference.aboutLogo, contentDescription = null)
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_about_version, appVersion), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.settings_about_tagline), style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            AboutInfoCard(
                icon = MasroofIcons.periodHint,
                title = stringResource(R.string.settings_about_privacy_title),
                body = stringResource(R.string.settings_about_privacy_body),
                contextualExplanation = true,
            )
            MasroofCard {
                com.baraa.masroof.presentation.common.MasroofGuidanceLabel(stringResource(R.string.settings_bank_support_title),
                    stringResource(R.string.settings_bank_support_hint), style = MaterialTheme.typography.titleMedium)
                bankCatalog?.banks.orEmpty().forEach { bank ->
                    Text(bank.displayName ?: settingsBankLabel(com.baraa.masroof.domain.model.Bank(bank.bankId)), style = MaterialTheme.typography.titleSmall)
                    Text(bankSupportLabel(bank), style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onOpenBanks, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.settings_bank_manage)) }
            }

            if (BuildConfig.ENABLE_DESIGN_CATALOG) {
                SettingsNavRow(
                    icon = MasroofIcons.periodHint,
                    title = stringResource(R.string.settings_design_catalog_title),
                    subtitle = stringResource(R.string.settings_design_catalog_subtitle),
                    onClick = onOpenDesignCatalog,
                )
            }



            }
        }
    }
}

@Composable
private fun AboutInfoCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    contextualExplanation: Boolean = false,
) {
    MasroofCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
            IconLabelRow(icon = icon, label = title, iconTint = MaterialTheme.colorScheme.primary,
                guidance = body.takeIf { contextualExplanation })
            if (!contextualExplanation) Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
