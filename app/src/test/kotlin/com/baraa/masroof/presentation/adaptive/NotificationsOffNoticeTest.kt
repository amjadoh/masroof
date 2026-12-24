package com.baraa.masroof.presentation.adaptive

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.dashboard.DashboardScreen
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Regression: notifications were off, every reminder was lost, and the app said nothing. Invented home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h792dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationsOffNoticeTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val phone = Phone()
    private var reminding = true
    private var state by mutableStateOf(InventedHome.state())

    private fun home(dark: Boolean = true, body: (ActivityScenario<ComponentActivity>) -> Unit) = ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalSettingsBankNames provides InventedHome.names, LocalActivityResultRegistryOwner provides phone) {
                    MasroofTheme(darkTheme = dark) {
                        MasroofScreenBackground {
                            DashboardScreen(state = state, onPrevious = {}, onNext = {}, onCurrent = {}, onRetry = {}, onRescan = {}, onOpenAllTransactions = {},
                                onOpenTransaction = {}, onOpenCommitments = {}, onManageCardsInSettings = {}, onOpenAccountsSummary = {}, onOpenBankAccounts = {}, onOpenCardsSummary = {},
                                onOpenLoansSummary = {}, onOpenMerchantsSummary = {}, onOpenLoanDetail = {}, onOpenCardDetail = {}, onOpenDebitDetail = {},
                                onRequestSmsPermission = {}, onOpenAppSettings = {}, onOpenCustomize = {}, onDismissCustomize = {}, onSaveCustomize = {},
                                onToggleCustomizeSection = {}, onMoveCustomizeSection = { _, _ -> },
                                remindersOn = { reminding })
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        body(scenario)
    }

    /** The phone's own question about a permission, answered here: what is opened beside it is opened by the app. */
    private class Phone : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        private var question = 0
        private var asked: Any? = null

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            question = requestCode
            asked = input
        }

        fun refuse(permission: String) {
            assertEquals("what the phone was asked for", permission, asked)
            asked = null
            dispatchResult(question, false)
        }
    }

    private fun assertSaid(said: Boolean) {
        compose.waitForIdle()
        compose.onAllNodesWithText(LINE, useUnmergedTree = true).assertCountEquals(if (said) 1 else 0)
    }

    /** He leaves the app, [change]s something in the phone's settings, and comes back. */
    private fun ActivityScenario<ComponentActivity>.comeBackAfter(change: () -> Unit) {
        moveToState(Lifecycle.State.STARTED)
        change()
        moveToState(Lifecycle.State.RESUMED)
    }

    private fun switch(on: Boolean) = shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(on)

    @Test fun theLineStandsWhileNotificationsAreOffAndGoesByItselfWhenHeComesBackWithThemOn() = home { scenario ->
        assertSaid(true)
        scenario.comeBackAfter { }
        assertSaid(true)
        scenario.comeBackAfter { shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS) }
        assertSaid(false)
        // Allowed once, and then the app was silenced from the phone's settings.
        scenario.comeBackAfter { switch(false) }
        assertSaid(true)
        scenario.comeBackAfter { switch(true) }
        assertSaid(false)
    }

    @Test fun itIsSaidOnlyWhenAPaymentIsComingAndRemindersAreOn() {
        reminding = false
        home { scenario ->
            assertSaid(false)
            scenario.comeBackAfter { reminding = true }
            assertSaid(true)
            state = state.copy(glance = state.glance!!.copy(upcoming = emptyList()))
            assertSaid(false)
        }
    }

    @Test fun theButtonAsksThePhoneAndOpensTheSettingsWhereThePhoneDoesNotAsk() = home { scenario ->
        assertSaid(true)
        fun tap() = compose.onNodeWithText("فعّلها", useUnmergedTree = true).performClick()
        /** He says no to the question; [canAskAgain] is what the phone says after it. */
        fun refuse(canAskAgain: Boolean) = scenario.onActivity {
            shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, canAskAgain)
            phone.refuse(Manifest.permission.POST_NOTIFICATIONS)
        }
        /** The phone's own screens opened since the last look. */
        fun opened(): List<String?> {
            val intents = mutableListOf<Intent>()
            scenario.onActivity { activity -> intents += generateSequence { shadowOf(activity).nextStartedActivity }.filter { it.component == null } }
            intents.forEach { assertEquals(app.packageName, it.getStringExtra(Settings.EXTRA_APP_PACKAGE)) }
            return intents.map { it.action }
        }
        val settings = listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        tap(); refuse(canAskAgain = true)
        assertEquals("he refused just now: that is his answer", emptyList<String>(), opened())
        tap(); refuse(canAskAgain = false)
        assertEquals("and the second time too", emptyList<String>(), opened())
        tap(); refuse(canAskAgain = false)
        assertEquals("the phone does not ask any more", settings, opened())
        scenario.comeBackAfter { shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS); switch(false) }
        assertSaid(true)
        tap()
        assertEquals("the permission is there: only the settings turn them on", settings, opened())
    }

    /** Pictures for a person to look at, in the test reports. */
    @Test fun picturesForReview() {
        for ((width, height) in listOf(353 to 792, 784 to 724)) for (font in listOf(1f, 1.6f)) for (dark in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers("ar-ldrtl-w${width}dp-h${height}dp-${if (width > height) "land" else "port"}-xxhdpi")
            RuntimeEnvironment.setFontScale(font)
            home(dark) { scenario ->
                assertSaid(true)
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    val folder = File("build/reports/tests/adaptive").apply { mkdirs() }
                    File(folder, "notifications-off-${width}x$height-$font-${if (dark) "dark" else "light"}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
            }
        }
    }

    private companion object {
        const val LINE = "التنبيهات مقفلة، ما راح يوصلك تذكير"
    }
}
