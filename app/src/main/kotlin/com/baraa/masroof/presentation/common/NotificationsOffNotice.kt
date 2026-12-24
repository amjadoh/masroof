package com.baraa.masroof.presentation.common

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.baraa.masroof.R
import com.baraa.masroof.application.credit.CommitmentPaymentAlerts

/**
 * The owner wants to be reminded ([remindersOn]) and the phone would not show it. Looked at again each time he comes
 * back to the app, so the line goes by itself once notifications are on.
 */
@Composable
fun NotificationsOffNotice(remindersOn: suspend () -> Boolean, onOpenAppSettings: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var off by remember { mutableStateOf(false) }
    var visits by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        visits++
        onPauseOrDispose { }
    }
    LaunchedEffect(visits) { off = !CommitmentPaymentAlerts.canPost(context) && remindersOn() }
    if (off) PermissionNotice(stringResource(R.string.dashboard_notifications_off_title), modifier) { TurnOnNotifications(onOpenAppSettings) }
}

/** Asks for the permission. Where the phone does not put that question any more, the app's notification settings open instead. */
@Composable
private fun TurnOnNotifications(onOpenAppSettings: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun refusedBefore() = Build.VERSION.SDK_INT >= 33 && activity != null &&
        ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
    fun openSettings() = try {
        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    } catch (_: ActivityNotFoundException) {
        onOpenAppSettings()
    }
    var refused by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // A refusal he gave just now is his answer. One with no trace of a question before or after it was never put to him.
        if (!granted && !refused && !refusedBefore()) openSettings()
    }
    IconTextButton(
        onClick = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                refused = refusedBefore()
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else openSettings()
        },
        icon = MasroofIcons.notifications,
        text = stringResource(R.string.dashboard_notifications_turn_on),
        modifier = Modifier.fillMaxWidth(),
    )
}
