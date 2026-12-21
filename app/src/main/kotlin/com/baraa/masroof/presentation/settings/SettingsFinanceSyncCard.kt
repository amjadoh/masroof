package com.baraa.masroof.presentation.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.application.export.FinanceSync
import com.baraa.masroof.presentation.common.MasroofButton
import com.baraa.masroof.presentation.common.MasroofCard
import com.baraa.masroof.presentation.common.MasroofText
import com.baraa.masroof.presentation.common.MasroofTextButton
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofSpacing
import kotlinx.coroutines.launch

/** Optional export to a receiver app the user picks and confirms (FinanceSync). Off by default. */
@Composable
fun SettingsFinanceSyncCard() {
    val context = LocalContext.current.applicationContext
    var receiver by remember { mutableStateOf(FinanceSync.pinned(context)) }
    var enabled by remember { mutableStateOf(FinanceSync.enabled(context)) }
    var last by remember { mutableStateOf(FinanceSync.lastResult(context)) }
    var busy by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<FinanceSync.Receiver>?>(null) }
    val scope = rememberCoroutineScope()
    MasroofCard(Modifier.testTag("finance-sync-card")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                MasroofText(stringResource(R.string.finance_sync_title), style = MaterialTheme.typography.titleMedium)
                MasroofText(stringResource(R.string.finance_sync_body), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = enabled, enabled = receiver != null, modifier = Modifier.testTag("finance-sync-switch"),
                onCheckedChange = { FinanceSync.setEnabled(context, it); enabled = FinanceSync.enabled(context) })
        }
        val r = receiver
        Row(Modifier.fillMaxWidth().clickable { choices = FinanceSync.receivers(context) }.padding(vertical = MasroofReference.rowVertical)
            .testTag("finance-sync-receiver"), verticalAlignment = Alignment.CenterVertically) {
            MasroofText(if (r == null) stringResource(R.string.finance_sync_pick)
                else stringResource(R.string.finance_sync_receiver, r.label, r.shortFingerprint), style = MaterialTheme.typography.bodyMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
            MasroofButton(onClick = {
                busy = true
                scope.launch { FinanceSync.sendNow(context); last = FinanceSync.lastResult(context); busy = false }
            }, enabled = r != null && !busy, modifier = Modifier.testTag("finance-sync-send")) {
                MasroofText(stringResource(R.string.finance_sync_send_now))
            }
            last?.let { text ->
                val parts = text.split('|', limit = 3)
                val ok = parts.firstOrNull() == "ok"
                val time = parts.getOrNull(1)?.toLongOrNull()?.let {
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(it))
                }.orEmpty()
                MasroofText(if (ok) stringResource(R.string.finance_sync_last_ok, time, parts.getOrNull(2).orEmpty())
                    else stringResource(R.string.finance_sync_last_failed, time), style = MaterialTheme.typography.bodySmall,
                    color = if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            }
        }
    }
    choices?.let { list ->
        AlertDialog(onDismissRequest = { choices = null },
            title = { MasroofText(stringResource(R.string.finance_sync_pick)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.sectionHeaderGap)) {
                    if (list.isEmpty()) MasroofText(stringResource(R.string.finance_sync_none))
                    list.forEach { option ->
                        Column(Modifier.fillMaxWidth().clickable {
                            FinanceSync.pin(context, option); receiver = option; enabled = FinanceSync.enabled(context); choices = null
                        }.padding(vertical = MasroofReference.rowVertical)) {
                            MasroofText(option.label, style = MaterialTheme.typography.bodyLarge)
                            MasroofText(stringResource(R.string.finance_sync_fingerprint, option.shortFingerprint),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                if (receiver != null) MasroofTextButton(onClick = { FinanceSync.pin(context, null); receiver = null; enabled = false; choices = null }) {
                    MasroofText(stringResource(R.string.finance_sync_unlink))
                }
            },
            dismissButton = { MasroofTextButton(onClick = { choices = null }) { MasroofText(stringResource(R.string.settings_back)) } })
    }
}
