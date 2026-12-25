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
import com.baraa.masroof.application.patterns.PatternBinding
import com.baraa.masroof.application.patterns.PatternOperation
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
    private val purchase = "Purchase\nAmount:10SAR\nMerchant:SHOP\nAt:2026-10-15 12:30"

    @Test fun theApprovalOpensDirectlyKeepsTheChoiceAndRecordsWhatWasWaiting() {
        val context = TestStorageContext(ApplicationProvider.getApplicationContext<Context>(), "direct-${java.util.UUID.randomUUID()}")
        val c = AppContainer(context)
        try {
            val w = c.messagePatternsWorkflow
            // Two accounts, so which one is his choice and nothing fills it in for him.
            val patternId = runBlocking {
                w.addBank(w.catalog().generation, "Shop bank", "ShopBank", "SHOP_BANK")
                listOf("1234", "5678").forEach { w.confirmPatternAccount("SHOP_BANK", it) }
                val bindings = listOf("amount" to "10SAR", "merchant" to "SHOP", "occurred_at" to "2026-10-15 12:30")
                    .map { (field, value) -> PatternBinding(field, purchase.indexOf(value), purchase.indexOf(value) + value.length) }
                val taught = w.teach(w.catalog().generation, "SHOP_BANK", "ShopBank", PatternOperation.PURCHASE, purchase, bindings)
                w.saveTeaching(taught)
                c.processRawSmsUseCase.ingest(RawSms("waiting", "ShopBank", purchase, Instant.parse("2026-10-15T10:00:00Z"),
                    "waiting", SmsBodyHasher.sha256Hex(purchase)))
                taught.pattern.id
            }
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                MasroofTheme { MessagePatternsScreen(w, "SHOP_BANK", onBack = {}, approvePatternId = patternId) }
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
