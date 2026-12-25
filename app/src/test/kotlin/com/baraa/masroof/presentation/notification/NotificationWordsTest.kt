package com.baraa.masroof.presentation.notification

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.baraa.masroof.application.notification.NotificationAction
import com.baraa.masroof.application.notification.NotificationItem
import com.baraa.masroof.application.notification.NotificationType
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class NotificationWordsTest {
    @get:Rule val compose = createComposeRule()

    /** Three waiting cards are three, not "and two others". */
    @Test
    fun theCardsSentenceCarriesTheWholeCount() {
        compose.setContent {
            MasroofTheme {
                com.baraa.masroof.presentation.common.MasroofText(notificationSubtitle(
                    NotificationItem("cards", NotificationType.UNREGISTERED_CARDS, count = 3, action = NotificationAction.OPEN_SETTINGS_CARDS)))
            }
        }
        compose.onNodeWithText("3 بطاقات غير مسجّلة. أكّدها من الإعدادات.").assertExists()
    }
}
