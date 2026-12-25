package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.export.FinanceSync
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofOutlinedButton
import com.baraa.masroof.presentation.common.MasroofSecondaryScaffold
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.ui.theme.MasroofSpacing

/**
 * The version on the phone, and where a new one comes from: the app the owner chose to receive his data hands it over as a file.
 * It is found by what it offers ([FinanceSync]) and never by a name in this code; without one there is no button, and the words say where to look.
 */
@Composable
fun SettingsUpdatesScreen(onBack: () -> Unit, appVersion: String = com.baraa.masroof.BuildConfig.VERSION_NAME) {
    val context = LocalContext.current
    val source = remember {
        val receiver = FinanceSync.pinned(context) ?: runCatching { FinanceSync.receivers(context).singleOrNull() }.getOrNull()
        receiver?.let { found -> context.packageManager.getLaunchIntentForPackage(found.packageName)?.let { found.label to it } }
    }
    MasroofSecondaryScaffold(stringResource(R.string.settings_updates_title), onBack, stringResource(R.string.settings_back)) { modifier ->
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionGap)) {
            MasroofCard {
                MasroofText(stringResource(R.string.settings_current_version, appVersion), style = MaterialTheme.typography.titleMedium)
                MasroofText(stringResource(if (source != null) R.string.settings_updates_source else R.string.settings_updates_source_unknown), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                source?.let { (label, open) ->
                    MasroofOutlinedButton({ runCatching { context.startActivity(open) } }, Modifier.fillMaxWidth()) { MasroofText(stringResource(R.string.settings_updates_open, label)) }
                }
            }
        }
    }
}
