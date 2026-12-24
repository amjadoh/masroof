package com.baraa.masroof.presentation.common

import com.baraa.masroof.ui.theme.MasroofSpacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.baraa.masroof.presentation.common.MasroofText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R
import com.baraa.masroof.ui.theme.MasroofThemeExtras

@Composable
fun SmsPermissionNotice(
    onRequestPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    modifier: Modifier = Modifier,
) = PermissionNotice(stringResource(R.string.dashboard_sms_permission_title), modifier) {
    Text(
        stringResource(R.string.dashboard_sms_permission_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    IconTextButton(
        onClick = onRequestPermission,
        icon = MasroofIcons.rescan,
        text = stringResource(R.string.dashboard_sms_permission_grant),
        modifier = Modifier.fillMaxWidth(),
    )
    IconTextButtonOutlined(
        onClick = onOpenAppSettings,
        icon = MasroofIcons.settings,
        text = stringResource(R.string.onboarding_open_settings),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Something the phone does not allow yet: what it is, and under it the way to allow it. */
@Composable
internal fun PermissionNotice(title: String, modifier: Modifier = Modifier, way: @Composable () -> Unit) {
    MasroofCard(
        modifier = modifier.fillMaxWidth()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MasroofSpacing.cardInnerGap)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = MasroofIcons.error,
                    contentDescription = null,
                    tint = MasroofThemeExtras.extendedColors.outflow,
                    modifier = Modifier.size(MasroofSpacing.largeGap),
                )
                Spacer(Modifier.size(MasroofSpacing.cardInnerGap))
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            way()
        }
    }
}
