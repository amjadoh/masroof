package com.baraa.masroof.presentation.settings

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.baraa.masroof.application.commitment.PaymentSchedule
import com.baraa.masroof.application.commitment.PaymentScheduleBook
import com.baraa.masroof.application.commitment.PaymentSchedules
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.ui.theme.MasroofTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** Running payment schedules are commitments: they are counted, and "none" is not written under them. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class CommitmentsCountTest {
    @get:Rule val compose = createComposeRule()
    private val today = LocalDate.parse("2026-12-20")

    @Test
    fun aScheduleWithSomethingLeftIsActiveAndAPaidOneIsNot() = runBlocking {
        fun plan(id: String, first: String, paid: Boolean): PaymentSchedule {
            val made = PaymentSchedules.manual(id, "Lender", Money.of("200", Currency.SAR), LocalDate.parse(first), 2, null)
            return if (paid) made.copy(payments = made.payments.map { it.copy(markedPaidOn = it.dueDate) }) else made
        }
        val plans = listOf(plan("manual:a", "2026-12-28", false), plan("manual:b", "2026-10-05", true))
        val book = PaymentScheduleBook({ plans }, {}, {}, { _, _, _ -> }, { _, _ -> emptyList() }, ZoneId.of("Asia/Riyadh"))
        assertEquals(1, book.activeCount(today))
    }

    @Test
    fun theSettingsLineCountsThem() {
        compose.setContent {
            MasroofTheme {
                SettingsHubScreen(SettingsUiState(loading = false, activeSchedules = 2), onBack = {}, onOpenBanks = {}, onOpenCommitments = {}, onOpenApp = {},
                    onOpenDataBackup = {}, onOpenAbout = {})
            }
        }
        compose.onNodeWithText("نشطة: 2 · متوقفة: 0").assertExists()
    }

    @Test
    fun noneIsNotWrittenUnderRunningPayments() {
        compose.setContent { MasroofTheme { SettingsCommitmentsScreen(SettingsUiState(loading = false, activeSchedules = 2), {}, {}) } }
        compose.onNodeWithText("لا توجد التزامات نشطة").assertDoesNotExist()
    }
}
