package com.baraa.masroof.presentation.analytics

import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ar")
class ForecastEvaluationWordsTest {
    @get:Rule val rule = createComposeRule()

    /** Regression: «دقة التوقع» said «1 أيام» and «25 تجارب». */
    @Test fun theDaysAndTheChecksAreCountedInRightArabic() {
        val rows = mutableListOf<String>()
        val short = mutableListOf<String>()
        val counts = listOf(1 to 1, 2 to 2, 3 to 10, 11 to 25, 100 to 102)
        rule.setContent {
            if (rows.isEmpty()) for ((days, checks) in counts) {
                rows += evaluationRow(days, checks, "س", "ص").western()
                short += forecastErrorRow(days, checks, "س").western()
            }
        }
        rule.waitForIdle()
        val words = listOf("يوم واحد" to "تجربة واحدة", "يومين" to "تجربتين", "3 أيام" to "10 تجارب", "11 يومًا" to "25 تجربة", "100 يوم" to "102 تجربة")
        assertEquals(words.map { (days, checks) -> "$days · $checks · الفرق المعتاد س · الميل ص" }, rows)
        assertEquals(words.map { (days, checks) -> "توقع $days: الفرق المعتاد س (من $checks)." }, short)
    }

    private fun String.western() = map { if (it in '\u0660'..'\u0669') '0' + (it - '\u0660') else it }.joinToString("")
}
