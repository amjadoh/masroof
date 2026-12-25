package com.baraa.masroof.presentation.patterns

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.AppContainer
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.ui.theme.MasroofTheme
import com.baraa.masroof.sms.hash.SmsBodyHasher
import com.baraa.masroof.testsupport.TestStorageContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** From «تحتاج اعتماد»: the waiting pattern's own approval, one touch, and nothing left to press after it. Fictional values. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class PatternApprovalDirectTest {
    @get:Rule val compose = createComposeRule()
    private val incoming = "حوالة واردة داخلية\n100.00 SAR\nحساب المرسل: **5555\n2026-10-02 22:01"

    @Test fun theApprovalOpensDirectlyKeepsTheChoiceAndRecordsWhatWasWaiting() {
        val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "direct-${java.util.UUID.randomUUID()}")
        val c = AppContainer(context)
        try {
            runBlocking {
                c.messagePatternsWorkflow.confirmPatternAccount("BANK_BARQ", "1234")
                c.processRawSmsUseCase.ingest(RawSms("waiting", "barq app", incoming, Instant.parse("2026-10-15T10:00:00Z"),
                    "waiting", SmsBodyHasher.sha256Hex(incoming)))
            }
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                MasroofTheme { MessagePatternsScreen(c.messagePatternsWorkflow, "BANK_BARQ", onBack = {}, approvePatternId = "barq.transfer-in") }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("pattern-financial-save").fetchSemanticsNodes().isNotEmpty() }
            val account = hasText("1234", substring = true) and hasClickAction()
            compose.waitUntil(20_000) { runCatching { compose.onNode(account).assertIsEnabled() }.isSuccess }
            compose.onNode(account).performScrollTo().performClick()
            fun ready() = compose.waitUntil(20_000) { runCatching { compose.onNodeWithTag("pattern-financial-save").assertIsEnabled() }.isSuccess }
            ready()
            restoration.emulateSavedInstanceStateRestore()
            ready()
            compose.onNodeWithTag("pattern-financial-save").performScrollTo().performClick()
            compose.waitUntil(20_000) { runBlocking { c.financialTransactionRepository.isRawSmsLinked("waiting") } }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("pattern-apply-result").fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithTag("pattern-apply-matching").assertCountEquals(0)
            assertEquals(1, runBlocking { c.financialTransactionRepository.listAll().size })
        } finally { c.close(); context.getDatabasePath("masroof.db").parentFile?.deleteRecursively() }
    }
}
