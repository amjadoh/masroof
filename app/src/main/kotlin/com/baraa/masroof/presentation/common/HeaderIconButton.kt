package com.baraa.masroof.presentation.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.max
import com.baraa.masroof.R
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.ui.theme.MasroofDarkColors
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofShapes
import com.baraa.masroof.ui.theme.MasroofSpacing
import com.baraa.masroof.ui.theme.MasroofThemeExtras

/** A square button of the header with a count on its corner; 0 shows no count. [description] says the count in words, since it is all a screen reader reads. */
@Composable
internal fun HeaderIconButton(icon: ImageVector, description: String, count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MasroofThemeExtras.extendedColors
    Box(modifier.size(MasroofReference.iconButton)) {
        Surface(onClick = onClick, modifier = Modifier.matchParentSize(),
            shape = MasroofShapes.small, border = BorderStroke(MasroofSpacing.borderWidth, colors.cardBorder)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, description, Modifier.size(MasroofReference.icon)) }
        }
        if (count > 0) CountBadge(count, Modifier.align(Alignment.TopEnd).offset(x = MasroofReference.notificationOffsetX, y = MasroofReference.notificationOffsetY))
    }
}

/** As wide as its line is high, so one digit stays in a circle. It grows with the owner's font only so far: the icon under it does not grow. */
@Composable
private fun CountBadge(count: Int, modifier: Modifier) {
    val colors = MasroofThemeExtras.extendedColors
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(BADGE_FONT_SCALE_MAX))) {
        val side = max(MasroofReference.notificationBadge, with(LocalDensity.current) { MasroofReference.notificationCount.lineHeight.toDp() })
        Surface(modifier = modifier.defaultMinSize(side, side), shape = MasroofShapes.extraLarge,
            color = colors.liability, contentColor = if (MaterialTheme.colorScheme.background == MasroofDarkColors.Background)
                colors.liabilitySoft else MaterialTheme.colorScheme.surface) {
            Box(contentAlignment = Alignment.Center) {
                MasroofText(if (count > 99) "99+" else count.toString(), style = MasroofReference.notificationCount,
                    modifier = Modifier.padding(horizontal = MasroofSpacing.hairlineGap))
            }
        }
    }
}

private const val BADGE_FONT_SCALE_MAX = 1.3f

/** Settings from any page. The count is what waits for approval there. */
@Composable
fun SettingsIconButton(pendingApprovals: Int, modifier: Modifier = Modifier, onClick: () -> Unit) =
    HeaderIconButton(MasroofIcons.settings, if (pendingApprovals > 0) AppDigits.display(stringResource(R.string.settings_with_waiting, pendingApprovals))
        else stringResource(R.string.dashboard_open_settings), pendingApprovals, onClick, modifier.testTag("header-settings"))
