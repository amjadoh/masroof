package com.baraa.masroof.presentation.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.baraa.masroof.R

@Composable
fun ReviewNotificationIconButton(reviewCount: Int, onClick: () -> Unit, modifier: Modifier = Modifier) =
    HeaderIconButton(MasroofIcons.notifications,
        if (reviewCount > 0) stringResource(R.string.notification_center_badge_count, reviewCount) else stringResource(R.string.notification_center_title),
        reviewCount, onClick, modifier)
