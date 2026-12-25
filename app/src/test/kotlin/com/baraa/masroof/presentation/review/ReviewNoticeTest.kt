package com.baraa.masroof.presentation.review

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.ReviewItem
import com.baraa.masroof.domain.model.ReviewKind
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.model.ReviewStatus
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class ReviewNoticeTest {
    @get:Rule val compose = createComposeRule()

    private val decided = ReviewItem("review:x", "x", ReviewKind.NEEDS_REVIEW, ReviewStatus.RESOLVED, listOf("parse_partial"),
        Instant.EPOCH, Instant.EPOCH, Instant.EPOCH, ReviewResolutionKind.USER_FINANCIAL_TYPE, "tx")

    private fun list(notice: ReviewNotice, onUndo: () -> Unit = {}) = compose.setContent {
        MasroofTheme {
            ReviewListScreen(ReviewUiState(loading = false, notice = notice), {}, {}, {}, {}, {}, onUndo = onUndo)
        }
    }

    @Test fun aDecisionSaysDoneAndOffersTheWayBack() {
        var undone = 0
        list(ReviewNotice(ReviewOutcome.DONE, listOf(decided))) { undone++ }
        compose.onNodeWithText("تم").assertExists()
        compose.onNodeWithText("تراجع").performClick()
        compose.runOnIdle { assertEquals(1, undone) }
    }

    @Test fun aFailureIsSaidAndOffersNothingToUndo() {
        list(ReviewNotice(ReviewOutcome.FAILED))
        compose.onNodeWithText("ما ضبطت، وما تغيّر شي. جرّب مرة ثانية").assertExists()
        compose.onAllNodesWithText("تراجع").assertCountEquals(0)
    }

    @Test fun whatDidNotGoThroughIsCounted() {
        list(ReviewNotice(ReviewOutcome.IGNORED, listOf(decided, decided.copy(id = "review:y")), failed = 1))
        compose.onNodeWithText("تم تجاهل الرسايل (2)، وباقي 1 ما ضبطت").assertExists()
    }

    @Test fun moneyThatCameInHasOneButtonThatSaysIncome() {
        compose.setContent {
            MasroofTheme {
                ReviewDetailScreen(
                    ReviewDetailUi("review:x", "x", ReviewKind.PENDING_MATCH, com.baraa.masroof.R.string.review_title, null, "رسالة",
                        "1 يناير", null, MessageFamily.TRANSFER_IN, "10", null, null, emptyList(), emptyList(),
                        showExternalTransferAction = true, showFinancialTypeActions = false, showDismissNonFinancialAction = false),
                    false, null, null, null, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {})
            }
        }
        compose.onAllNodesWithText("دخل", substring = true).assertCountEquals(1)
        compose.onNodeWithText("حوالة جاتك (دخل)").assertExists()
    }
}
