package com.baraa.masroof.instrumentation

import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.baraa.masroof.presentation.settings.AutoDecisionsScreen
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.presentation.statement.STATEMENT_ACTUALS_TAG
import com.baraa.masroof.presentation.statement.STATEMENT_APPLY_TAG
import com.baraa.masroof.presentation.statement.STATEMENT_PAGE_TAG
import com.baraa.masroof.presentation.statement.StatementUploadScreen
import com.baraa.masroof.presentation.statement.StatementUploadStep
import com.baraa.masroof.presentation.statement.statementDetailsTag
import com.baraa.masroof.ui.theme.MasroofTheme
import java.io.File
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/**
 * The statement pages on a folding phone, closed and open both ways, at the normal and a large font, with many accounts
 * and long names: no text is cut, and what the file would write is seen before the one button that writes it. Invented data only.
 */
class StatementScreensFitTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    private val window = TestRule { base, description -> object : Statement() {
        override fun evaluate() {
            Assume.assumeTrue("Emulator display override only", Build.HARDWARE in setOf("ranchu", "goldfish"))
            try {
                command("wm size " + SIZES.getValue(description.methodName))
                command("wm density 480")
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                base.evaluate()
            } finally {
                command("wm size reset")
                command("wm density reset")
            }
        }
    } }

    @get:Rule val rule: TestRule = RuleChain.outerRule(window).around(compose)

    @Test fun closed() = verify("closed", wide = false)
    @Test fun openTall() = verify("openTall", wide = true)
    @Test fun openWide() = verify("openWide", wide = true)

    private fun verify(size: String, wide: Boolean) {
        var page by mutableStateOf("pick")
        var dark by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        compose.waitUntil(10_000) { (compose.activity.resources.configuration.screenWidthDp >= 600) == wide }
        compose.setContent {
            val arabic = Locale.forLanguageTag("ar")
            val config = Configuration(LocalConfiguration.current).apply { setLocales(LocaleList(arabic)); setLayoutDirection(arabic) }
            CompositionLocalProvider(LocalConfiguration provides config, LocalContext provides LocalContext.current.createConfigurationContext(config),
                LocalLayoutDirection provides LayoutDirection.Rtl, LocalDensity provides Density(LocalDensity.current.density, fontScale),
                LocalSettingsBankNames provides mapOf("BANK_ALRAJHI" to "مصرف الراجحي", "BANK_SNB" to "البنك الأهلي السعودي", "BANK_SAB" to "البنك السعودي الأول", "BANK_ALINMA" to "مصرف الإنماء")) {
                MasroofTheme(darkTheme = dark) {
                    Surface(Modifier.fillMaxSize().testTag(ROOT), color = MaterialTheme.colorScheme.background) {
                        androidx.compose.foundation.layout.Box(Modifier.safeDrawingPadding()) {
                            key(page, dark, fontScale) {
                                when (page) {
                                    "pick" -> StatementUploadScreen(FidelityFixtures.statementPick(), onBack = {}, onPick = {})
                                    "plan" -> StatementUploadScreen(FidelityFixtures.statementPlanFull(), onBack = {}, onPick = {})
                                    "done" -> StatementUploadScreen(FidelityFixtures.statementPlanFull().copy(step = StatementUploadStep.DONE), onBack = {}, onPick = {})
                                    else -> AutoDecisionsScreen(FidelityFixtures.decisions(), onBack = {}, onUndo = {})
                                }
                            }
                        }
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.3f)) for (name in listOf("pick", "plan", "done", "decisions")) for (night in listOf(false, true)) {
            if (night && (scale != 1f || name == "done")) continue
            compose.runOnIdle { page = name; dark = night; fontScale = scale }
            compose.waitForIdle()
            val label = "statementfit-$size-$name-$scale-${if (night) "dark" else "light"}"
            nothingCut(label)
            if (name == "plan") {
                val button = compose.onNodeWithTag(STATEMENT_APPLY_TAG).fetchSemanticsNode()
                val height = compose.onNodeWithTag(ROOT).fetchSemanticsNode().size.height
                // On one column the figures the file would write come before the button, so nothing of them is applied unseen.
                val figures = compose.onNodeWithTag(STATEMENT_ACTUALS_TAG).fetchSemanticsNode()
                if (wide) assertTrue("The button and the figures are on the first screen: $label", maxOf(button.positionInRoot.y + button.size.height, figures.positionInRoot.y) <= height)
                else assertTrue("The figures come before the button: $label", button.positionInRoot.y >= figures.positionInRoot.y + figures.size.height)
            }
            capture(label)
            if (name == "plan") {
                for (group in listOf("corrected", "missing")) {
                    compose.onNodeWithTag(STATEMENT_PAGE_TAG).performScrollToNode(hasTestTag(statementDetailsTag(group)))
                    compose.onNodeWithTag(statementDetailsTag(group)).performClick()
                }
                compose.onNodeWithTag(STATEMENT_PAGE_TAG).performScrollToNode(hasTestTag(statementDetailsTag("missing")))
                compose.waitForIdle()
                nothingCut("$label-open")
                capture("$label-open")
            }
        }
    }

    private fun nothingCut(label: String) {
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$label shows text", nodes.size > 3)
        for (node in nodes) {
            val layout = mutableListOf<TextLayoutResult>()
            compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout) }
            // The general overflow mark also rises for a fraction of a pixel, so what is really outside is measured.
            val cut = layout.firstOrNull { text ->
                (0 until text.lineCount).any { line -> text.isLineEllipsized(line) || text.getLineRight(line) - text.getLineLeft(line) > text.size.width + PIXEL } ||
                    text.multiParagraph.height > text.size.height + PIXEL
            }
            assertTrue("Text is cut on $label: ${node.config.getOrElse(SemanticsProperties.Text) { emptyList() }} size=${cut?.size} height=${cut?.multiParagraph?.height}", cut == null)
        }
    }

    private fun capture(name: String) {
        val bitmap = compose.onNodeWithTag(ROOT).captureToImage().asAndroidBitmap()
        val directory = File(compose.activity.getExternalFilesDir(null), "statement-fit").apply { check(isDirectory || mkdirs()) }
        val png = File(directory, "$name.png")
        png.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        command("mkdir -p /sdcard/beta-dashboard-screenshots")
        command("cp ${png.absolutePath} /sdcard/beta-dashboard-screenshots/$name.png")
    }

    private fun command(value: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(value)).bufferedReader().use { it.readText() }

    private companion object {
        const val ROOT = "statement-fit-root"
        const val PIXEL = 2f
        /** The owner's phone, folded and unfolded. */
        val SIZES = mapOf("closed" to "1060x2376", "openTall" to "2172x2352", "openWide" to "2352x2172")
    }
}
