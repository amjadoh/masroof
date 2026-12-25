package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.locale.AppLocale
import com.baraa.masroof.application.theme.ThemeMode
import com.baraa.masroof.presentation.common.LocalAmountPrivacyToggle
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofChipRow
import com.baraa.masroof.presentation.common.MasroofChoice
import com.baraa.masroof.presentation.common.MasroofFormField
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofReferenceNavigationRow
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.patterns.PendingApprovals
import com.baraa.masroof.presentation.security.LocalAppLockController
import com.baraa.masroof.ui.components.MasroofAmountPrivacy
import com.baraa.masroof.ui.components.MasroofOutlineIcons
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

private class HubEntry(val group: Int, val title: String, val subtitle: String, val icon: ImageVector,
    val keywords: String, val onClick: () -> Unit, val tag: String? = null,
    /** Reached from its parent page; listed here only while searching, so search still finds it. */
    val searchOnly: Boolean = false)

/**
 * Settings home. From the top: what waits for approval, a search with suggestion chips, four quick switches,
 * then rows in three groups (my money, the app, data). Searching filters the rows by name and by keywords.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsHubScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onOpenBanks: () -> Unit,
    onOpenCommitments: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenDataBackup: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenLearning: () -> Unit = {},
    onOpenPendingApprovals: () -> Unit = {},
    onOpenUpdates: () -> Unit = {},
    onOpenStatement: () -> Unit = {},
    onOpenPurchaseLimit: () -> Unit = {},
    onOpenSendExpenses: () -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onOpenDecisions: () -> Unit = {},
    onShowGuide: () -> Unit = {},
    onSelectTheme: (ThemeMode) -> Unit = {},
    onSelectLanguage: (String) -> Unit = {},
) {
    MasroofSecondaryScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.settings_back),
        fillsWide = true,
    ) { contentModifier ->
        if (state.loading) {
            Column(contentModifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator() }
            return@MasroofSecondaryScaffold
        }
        var query by rememberSaveable { mutableStateOf("") }
        val pending = PendingApprovals.count(state.bankCatalog, state.askingPatterns)
        val bankNames = state.bankCatalog?.banks.orEmpty().map { settingsBankLabel(com.baraa.masroof.domain.model.Bank(it.bankId)) }.joinToString(" ")
        val entries = listOf(
            HubEntry(0, stringResource(R.string.settings_banks_title), stringResource(R.string.settings_banks_subtitle), MasroofIcons.moneyMovement,
                "bank account card loan حساب بطاقة بنك قرض تمويل رصيد مدى فيزا " + bankNames, onOpenBanks),
            HubEntry(0, stringResource(R.string.settings_commitments_section),
                stringResource(R.string.settings_commitments_hub_subtitle, state.activeCommitments.size + state.activeSchedules, state.disabledCommitments.size),
                MasroofIcons.calendar, "commitment installment tamara tabby التزام قسط أقساط موعد دفعات اشتراك تمارا تابي", onOpenCommitments),
            HubEntry(0, stringResource(R.string.settings_purchase_limit_title), stringResource(R.string.settings_purchase_limit_subtitle),
                MasroofIcons.analysis, "limit alert budget حد تنبيه شراء ميزانية صرف", onOpenPurchaseLimit),
            HubEntry(0, stringResource(R.string.analysis_learning_settings), stringResource(R.string.analysis_learning_settings_hint),
                MasroofIcons.analysis, "learning teach messages sms تعليم رسائل", onOpenLearning),
            HubEntry(0, stringResource(R.string.settings_send_expenses_title), stringResource(R.string.settings_send_expenses_subtitle),
                MasroofIcons.export, "send sync export إرسال مصاريف", onOpenSendExpenses, tag = "settings-send-expenses"),
            HubEntry(1, stringResource(R.string.reference_preferences_title), appHubSubtitle(state.languageTag, state.themeMode),
                MasroofIcons.palette, "theme language dark light lock fingerprint hide amounts مظهر لغة ثيم قفل بصمة إخفاء المبالغ داكن فاتح ليلي ألوان عربي إنجليزي", onOpenApp),
            HubEntry(1, stringResource(R.string.settings_updates_title), stringResource(R.string.settings_updates_hint),
                MasroofIcons.importBackup, "update version تحديث نسخة", onOpenUpdates),
            HubEntry(1, stringResource(R.string.settings_show_guide_title), stringResource(R.string.settings_show_guide_subtitle),
                MasroofIcons.periodHint, "guide tour help جولة مساعدة", onShowGuide),
            HubEntry(1, stringResource(R.string.auto_review_log_title), stringResource(R.string.auto_review_log_subtitle),
                MasroofIcons.reviewQueue, "decisions undo automatic قرارات تراجع تلقائي", onOpenDecisions, tag = "settings-auto-decisions"),
            HubEntry(1, stringResource(R.string.settings_logs_title), stringResource(R.string.settings_logs_subtitle),
                MasroofIcons.logs, "log سجل أخطاء", onOpenLogs),
            HubEntry(2, stringResource(R.string.statement_upload_title), stringResource(R.string.statement_upload_subtitle),
                MasroofIcons.export, "statement upload pdf كشف حساب مطابقة رفع", onOpenStatement, tag = "settings-upload-statement"),
            HubEntry(2, stringResource(R.string.settings_data_backup_section), stringResource(R.string.settings_data_backup_hub_subtitle),
                MasroofIcons.backup, "backup restore export password نسخة احتياطية استرجاع استعادة كلمة المرور", onOpenDataBackup),
            HubEntry(2, stringResource(R.string.settings_about_section), stringResource(R.string.settings_about_subtitle, state.appVersion),
                MasroofIcons.periodHint, "about version privacy حول خصوصية", onOpenAbout),
        )
        val groupTitles = listOf(R.string.settings_my_money_title, R.string.settings_group_app, R.string.settings_group_data)
        val words = settingsSearchWords(query)
        val shown = if (words.isEmpty()) entries.filterNot { it.searchOnly } else entries.filter { entry ->
            val text = settingsSearchFold(entry.title + " " + entry.subtitle + " " + entry.keywords)
            words.all { it in text }
        }
        Column(contentModifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(SettingsSpacing.sectionGap)) {
        com.baraa.masroof.ui.components.MasroofColumns {
        com.baraa.masroof.presentation.common.MasroofColumnPart {
            if (pending > 0) PendingApprovalRow(pending, onOpenPendingApprovals)
            MasroofFormField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                leadingIcon = { Icon(MasroofOutlineIcons.Search, null, Modifier.size(MasroofReference.icon), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                placeholder = { Text(stringResource(R.string.settings_search_placeholder), color = MaterialTheme.colorScheme.onSurfaceVariant) })
            if (words.isEmpty()) {
                MasroofChipRow {
                    listOf(R.string.settings_chip_lock, R.string.settings_chip_theme, R.string.settings_chip_backup,
                        R.string.settings_chip_update, R.string.settings_chip_limit).forEach { label ->
                        val text = stringResource(label)
                        MasroofChoice(text, false, { query = text })
                    }
                }
            }
            QuickTiles(state, onSelectTheme, onSelectLanguage)
        }
        com.baraa.masroof.presentation.common.MasroofColumnPart(second = true) {
            if (shown.isEmpty()) Text(stringResource(R.string.settings_no_results), color = MaterialTheme.colorScheme.onSurfaceVariant)
            groupTitles.forEachIndexed { group, title ->
                val rows = shown.filter { it.group == group }
                if (rows.isNotEmpty()) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    MasroofCard {
                        rows.forEachIndexed { index, row ->
                            MasroofReferenceNavigationRow(row.title, row.subtitle, row.icon, row.onClick,
                                modifier = row.tag?.let { Modifier.testTag(it) } ?: Modifier, divider = index != rows.lastIndex)
                        }
                    }
                }
            }
            state.error?.let { Text(stringResource(R.string.settings_load_failed), color = MaterialTheme.colorScheme.error) }
        }
        }
        }
    }
}

/** Spelling a person does not think about while searching: the hamza, ة and ه, ى and ي, and "رسايل" for "رسائل". */
internal fun settingsSearchFold(text: String): String =
    com.baraa.masroof.core.text.ArabicTextFolding.foldForComparison(text).replace('ة', 'ه').replace('ئ', 'ي').replace('ؤ', 'و')

/** The words of a search, each looked for by itself and without its "ال". */
internal fun settingsSearchWords(query: String): List<String> = settingsSearchFold(query).split(' ', '،', ',').filter { it.isNotBlank() }
    .map { if (it.length > 4 && it.startsWith("ال")) it.drop(2) else it }

/** First thing in Settings when something waits: amber, with the count, one tap to the list. */
@Composable
private fun PendingApprovalRow(count: Int, onClick: () -> Unit) {
    val colors = MasroofThemeExtras.extendedColors
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("settings-pending-approvals"), shape = MasroofShapes.medium,
        color = colors.highlight, contentColor = colors.highlightText, border = BorderStroke(MasroofSpacing.borderWidth, colors.highlightBorder)) {
        Row(Modifier.padding(MasroofSpacing.cardInnerPadding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Icon(MasroofIcons.warning, null, Modifier.size(MasroofReference.icon))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_pending_title), style = MaterialTheme.typography.titleSmall, fontWeight = com.baraa.masroof.ui.theme.MasroofFontWeights.bold)
                Text(pluralStringResource(R.plurals.home_pending_patterns, count, count), style = MaterialTheme.typography.bodySmall)
            }
            Surface(shape = com.baraa.masroof.ui.theme.MasroofBadgeShape, color = colors.badge) {
                Text(count.toString(), Modifier.padding(horizontal = MasroofSpacing.sectionHeaderGap), style = MasroofReference.notificationCount, color = colors.onBadge)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(MasroofSpacing.largeGap))
        }
    }
}

/** Four switches people reach for most: lock, hide amounts, appearance, language. Each works from here without opening a page. */
@Composable
private fun QuickTiles(state: SettingsUiState, onSelectTheme: (ThemeMode) -> Unit, onSelectLanguage: (String) -> Unit) {
    val lock = LocalAppLockController.current
    val privacyToggle = LocalAmountPrivacyToggle.current
    val hidden = MasroofAmountPrivacy.hidden
    val on = stringResource(R.string.settings_state_on)
    val off = stringResource(R.string.settings_state_off)
    val themeLabel = stringResource(when (state.themeMode) {
        ThemeMode.LIGHT -> R.string.settings_theme_light
        ThemeMode.DARK -> R.string.settings_theme_dark
        ThemeMode.SYSTEM -> R.string.settings_theme_system
    })
    val english = AppLocale.isEnglish(state.languageTag)
    Text(stringResource(R.string.settings_quick_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        QuickTile(Modifier.weight(1f).testTag("settings-tile-lock"), MasroofIcons.ownership, stringResource(R.string.settings_tile_lock),
            if (lock?.enabled == true) on else off, checked = lock?.enabled, enabled = lock != null && (lock.available || lock.enabled),
            onClick = { lock?.requestEnabled(!lock.enabled) })
        QuickTile(Modifier.weight(1f).testTag("settings-tile-hide"), if (hidden) MasroofOutlineIcons.EyeOff else MasroofOutlineIcons.Eye,
            stringResource(R.string.settings_tile_hide), if (hidden) on else off, checked = hidden, onClick = { privacyToggle(!hidden) })
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
        QuickTile(Modifier.weight(1f).testTag("settings-tile-theme"), MasroofIcons.theme, stringResource(R.string.settings_tile_theme), themeLabel, checked = null,
            onClick = { onSelectTheme(when (state.themeMode) { ThemeMode.LIGHT -> ThemeMode.DARK; ThemeMode.DARK -> ThemeMode.SYSTEM; ThemeMode.SYSTEM -> ThemeMode.LIGHT }) })
        QuickTile(Modifier.weight(1f).testTag("settings-tile-language"), MasroofOutlineIcons.Languages, stringResource(R.string.settings_tile_language),
            stringResource(if (english) R.string.settings_language_english else R.string.settings_language_arabic), checked = null,
            onClick = { onSelectLanguage(if (english) AppLocale.TAG_AR else AppLocale.TAG_EN) })
    }
}

@Composable
private fun QuickTile(modifier: Modifier, icon: ImageVector, title: String, stateText: String, checked: Boolean?, onClick: () -> Unit, enabled: Boolean = true) {
    Surface(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxHeight(), shape = MasroofShapes.large,
        color = MasroofThemeExtras.extendedColors.cardSurface, border = BorderStroke(MasroofSpacing.borderWidth, MasroofThemeExtras.extendedColors.cardBorder)) {
        Column(Modifier.padding(MasroofSpacing.cardInnerPadding), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.smallGap)) {
            Row(Modifier.fillMaxWidth().heightIn(min = MasroofReference.iconBox), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(MasroofReference.icon), tint = MaterialTheme.colorScheme.primary)
                if (checked != null) Switch(checked = checked, onCheckedChange = null, enabled = enabled)
            }
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = com.baraa.masroof.ui.theme.MasroofFontWeights.bold)
            Text(stateText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun appHubSubtitle(languageTag: String, themeMode: ThemeMode): String =
    stringResource(
        R.string.settings_app_hub_subtitle,
        if (AppLocale.isEnglish(languageTag)) stringResource(R.string.settings_language_english) else stringResource(R.string.settings_language_arabic),
        when (themeMode) {
            ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
            ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
            ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
        },
    )
