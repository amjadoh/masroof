package com.baraa.masroof.presentation.patterns

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.presentation.common.MasroofButton
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.MasroofText as Text
import com.baraa.masroof.presentation.settings.settingsBankLabel
import com.baraa.masroof.ui.theme.MasroofSpacing

/**
 * Patterns that wait for the user, one card per pattern, grouped by bank. Opening one goes to that bank's patterns page,
 * where the approval itself happens. See [PendingApprovals] for where the auto-decision log plugs in.
 */
@Composable
internal fun PendingApprovalsScreen(items: List<PendingApprovalItem>, onBack: () -> Unit, onOpenBank: (String) -> Unit) {
    MasroofSecondaryScaffold(stringResource(R.string.pending_list_title), onBack, stringResource(R.string.settings_back)) { modifier ->
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            Text(stringResource(R.string.pending_list_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (items.isEmpty()) Text(stringResource(R.string.pending_list_empty))
            items.forEach { item ->
                MasroofCard(Modifier.testTag("pending-item")) {
                    Text(item.bankName ?: settingsBankLabel(com.baraa.masroof.domain.model.Bank(item.bankId)), style = MaterialTheme.typography.titleMedium)
                    Text(item.pattern.example, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                    MasroofButton({ onOpenBank(item.bankId) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.pending_list_open)) }
                }
            }
        }
    }
}
