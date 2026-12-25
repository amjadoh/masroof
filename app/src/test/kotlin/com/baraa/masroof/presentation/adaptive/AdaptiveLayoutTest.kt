package com.baraa.masroof.presentation.adaptive

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import com.baraa.masroof.application.maintenance.LedgerWork
import com.baraa.masroof.presentation.common.AmountPrivacyIconButton
import com.baraa.masroof.presentation.common.MasroofAppBar
import com.baraa.masroof.presentation.common.MasroofFrame
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofNavigationItem
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.common.ReviewNotificationIconButton
import com.baraa.masroof.presentation.common.SettingsIconButton
import com.baraa.masroof.presentation.dashboard.DashboardScreen
import com.baraa.masroof.presentation.locale.AppLocaleContext
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The home and its frame at the sizes of a folding phone, on uneven invented data: nothing cut, nothing out of line. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptiveLayoutTest {
    @get:Rule val compose = createEmptyComposeRule()

    private data class Window(val width: Int, val height: Int, val cutoutLeft: Int = 0, val font: Float = 1f) {
        val wide get() = width >= 600
    }

    private var dark = true
    private val folded = Window(353, 792)
    private val open = Window(784, 724, cutoutLeft = 35)
    private val windows = listOf(folded, folded.copy(font = 1.3f), folded.copy(font = 1.6f), folded.copy(font = 2f), Window(411, 891),
        open, open.copy(font = 1.3f), open.copy(font = 1.6f), Window(724, 784))

    private fun show(window: Window, work: LedgerWork = LedgerWork.NONE, count: Int = 0, body: (ActivityScenario<ComponentActivity>) -> Unit) {
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w${window.width}dp-h${window.height}dp-${if (window.width > window.height) "land" else "port"}-xxhdpi")
        RuntimeEnvironment.setFontScale(window.font)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            fill(scenario, window, work, count)
            body(scenario)
        }
    }

    private fun fill(scenario: ActivityScenario<ComponentActivity>, window: Window, work: LedgerWork = LedgerWork.NONE, count: Int = 0) {
        scenario.onActivity { activity ->
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            activity.setContent {
                val arabic = AppLocaleContext.wrap(LocalContext.current, "ar")
                CompositionLocalProvider(LocalContext provides arabic, LocalConfiguration provides arabic.resources.configuration,
                    LocalSettingsBankNames provides InventedHome.names) {
                    MasroofTheme(darkTheme = dark) { Home(work, count) }
                }
            }
        }
        compose.waitForIdle()
        scenario.onActivity { activity ->
            ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 36 * DENSITY, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 24 * DENSITY))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(window.cutoutLeft * DENSITY, 0, 0, 0)).build())
        }
        compose.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun Home(work: LedgerWork, count: Int) = MasroofScreenBackground(edgeToEdge = true) {
        MasroofFrame(listOf(MasroofNavigationItem("الرئيسية", MasroofIcons.dashboard, true), MasroofNavigationItem("الفيزا", MasroofIcons.cardPayment, false),
            MasroofNavigationItem("الالتزامات", MasroofIcons.calendar, false), MasroofNavigationItem("الحركات", MasroofIcons.recentTransactions, false, badge = count),
            MasroofNavigationItem("التحليل", MasroofIcons.analysis, false)), {}, { insets ->
                MasroofAppBar("مصروف", Modifier.testTag("header"), insets = insets) {
                    AmountPrivacyIconButton(Modifier.testTag("header-eye"))
                    ReviewNotificationIconButton(3, {}, Modifier.testTag("header-bell"))
                    SettingsIconButton(0, Modifier.testTag("header-gear")) {}
                }
            }) {
            Box(Modifier.fillMaxSize().testTag("page")) {
                DashboardScreen(state = InventedHome.state(), onPrevious = {}, onNext = {}, onCurrent = {}, onRetry = {}, onOpenAllTransactions = {},
                    onOpenTransaction = {}, onOpenCommitments = {}, onManageCardsInSettings = {}, onOpenAccountsSummary = {}, onOpenBankAccounts = {}, onOpenCardsSummary = {},
                    onOpenLoansSummary = {}, onOpenMerchantsSummary = {}, onOpenLoanDetail = {}, onOpenCardDetail = {}, onOpenDebitDetail = {},
                    onRequestSmsPermission = {}, onOpenAppSettings = {}, onOpenCustomize = {}, onDismissCustomize = {}, onSaveCustomize = {},
                    onToggleCustomizeSection = {}, onMoveCustomizeSection = { _, _ -> },
                    ledgerWork = work)
            }
        }
    }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let {
        Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }

    private fun all(tag: String): List<Rect> = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map {
        Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }

    /** Regression: a bank with the doubt mark, one without it and one with no balance had three heights, and most banks were off the glass. */
    @Test fun everyBankIsInSightOnATileOfOneSize() = windows.forEach { window ->
        show(window) {
            val tiles = all("home-bank-tile")
            assertEquals("$window", 7, tiles.size)
            assertEquals("$window ${tiles.map { it.width to it.height }}", 1, tiles.map { it.width to it.height }.distinct().size)
            val board = bounds("home-bank-board")
            tiles.forEach { assertTrue("$window $it $board", it.left >= board.left && it.right <= board.right) }
            if (window.font == 1f && !window.wide) assertEquals("$window", 3, tiles.count { it.top == tiles.first().top })
        }
    }

    /** The banks, what is owed and the nearest payment are one family: the same card on one set of columns, and a row of them that also says when. */
    @Test fun whatIsOwedStandsOnTheSameColumnsAsTheBanks() = show(folded) {
        val banks = all("home-bank-tile")
        val owed = listOf("visa", "commitments", "loans").map { bounds("home-owed-$it") }
        assertEquals(banks.take(3).map { it.left to it.width }, owed.map { it.left to it.width })
        assertEquals(banks.first().height, owed.first().height)
        val nearest = bounds("home-upcoming-card")
        assertEquals(banks.minOf { it.left } to banks.maxOf { it.right }, nearest.left to nearest.right)
        assertTrue("$nearest", nearest.height > banks.first().height)
    }

    /** The owner's words: the most important on the home without scrolling a lot. */
    @Test fun theFoldedHomeIsAboutOneScreen() = show(folded) {
        val page = bounds("page")
        assertTrue("${bounds("home-owed")} $page", bounds("home-owed").bottom <= page.bottom)
        // The nearest payment starts in sight, and a small pull shows the rest of it.
        val nearest = bounds("home-upcoming-card")
        assertTrue("$nearest $page", nearest.top < page.bottom && nearest.bottom <= page.bottom + 72 * DENSITY)
    }

    @Test fun theCountStandsBesideTheTabIconAndNeverOverIt() = windows.forEach { window ->
        show(window, count = 24) {
            val count = bounds("tab-count")
            all("tab-icon").forEach { assertTrue("$window $it $count", !it.overlaps(count)) }
        }
    }

    @Test fun theHeaderKeepsTheEyeTheBellTheGearAndTheNameApart() = windows.forEach { window ->
        show(window) {
            val header = bounds("header")
            val name = compose.onNodeWithText("مصروف").fetchSemanticsNode().boundsInRoot
            val parts = listOf(bounds("header-eye"), bounds("header-bell"), bounds("header-gear"), name)
            parts.forEach { assertTrue("$window $it in $header", it.width > 0f && it.left >= header.left && it.right <= header.right) }
            for (a in parts.indices) for (b in a + 1 until parts.size) assertTrue("$window ${parts[a]} ${parts[b]}", !parts[a].overlaps(parts[b]))
        }
    }

    /** Text is never cut in height, and a figure is never shortened. */
    @Test fun noTextIsCut() = windows.forEach { window ->
        show(window) {
            val matcher = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
            val nodes = compose.onAllNodes(matcher, useUnmergedTree = true)
            nodes.fetchSemanticsNodes().forEach { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
                results.forEach { text ->
                    // Squeezed text goes down letter by letter: a line that ends inside a word.
                    val written = text.layoutInput.text.text
                    for (line in 0 until text.lineCount - 1) {
                        val next = text.getLineEnd(line)
                        assertTrue("$window broken inside a word: $written", next !in 1 until written.length ||
                            !(written[next - 1].isLetterOrDigit() && written[next].isLetterOrDigit()))
                    }
                    assertTrue("$window cut in height: ${text.layoutInput.text}", !text.didOverflowHeight)
                    assertTrue("$window cut at its end: $written", !text.isCutAtItsEnd())
                    if (text.layoutInput.text.any(Char::isDigit)) assertTrue("$window shortened: ${text.layoutInput.text}",
                        (0 until text.lineCount).none(text::isLineEllipsized))
                }
            }
        }
    }

    /** The rail and the two columns appear on the open phone and only there; the camera strip is the page's own colour. */
    @Test fun anOpenPhoneHasARailAndTwoColumnsFromEdgeToEdge() {
        show(open) { scenario ->
            assertEquals("the rail is at the start, which is the right in Arabic", (open.width * DENSITY).toFloat(), bounds("navigation-rail").right)
            assertTrue("the coming payments stand beside the cash", bounds("home-upcoming-card").right < bounds("home-cash-card").left)
            assertTrue("the page keeps clear of the camera", bounds("page").left >= (open.cutoutLeft * DENSITY).toFloat())
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(bitmap))
                val y = view.height * 2 / 3
                assertEquals(bitmap.getPixel(open.cutoutLeft * DENSITY + 12, y), bitmap.getPixel(4, y))
                val header = (36 + 10) * DENSITY
                assertEquals(bitmap.getPixel(open.cutoutLeft * DENSITY + 12, header), bitmap.getPixel(4, header))
            }
        }
        show(folded) {
            assertEquals(0, all("navigation-rail").size)
            assertTrue(bounds("home-upcoming-card").top > bounds("home-cash-card").bottom)
        }
    }

    /** Both columns move together, and the last thing on the page ends above the edge of the page. */
    @Test fun theWholePageScrollsToItsEnd() = windows.forEach { window ->
        show(window) {
            val scroll = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
            val page = compose.onAllNodes(scroll).let { it[it.fetchSemanticsNodes().lastIndex] }
            val cash = compose.onNodeWithTag("home-cash-card", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            val coming = compose.onNodeWithTag("home-upcoming-card", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            // An open phone may show the whole page at once: then there is less to scroll, or nothing.
            val moved = compose.onAllNodes(scroll).fetchSemanticsNodes().last()
                .config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].maxValue().coerceAtMost(90f)
            // The folded phone always has that much below; a taller one has less since the import button left the page's end.
            if (window.width == folded.width) assertEquals("$window", 90f, moved) else if (!window.wide) assertTrue("$window $moved", moved > 0f)
            page.performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, 90f) }
            compose.waitForIdle()
            assertEquals("$window", cash - moved, compose.onNodeWithTag("home-cash-card", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y)
            assertEquals("$window", coming - moved, compose.onNodeWithTag("home-upcoming-card", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y)
            page.performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, 100_000f) }
            compose.waitForIdle()
            val end = compose.onNodeWithText("ما فيه حركات للحين").fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
            val tiles = all("home-bank-tile").maxOf { it.bottom }
            assertTrue("$window $end", maxOf(end, tiles) <= bounds("page").bottom)
        }
    }

    /** Folding recreates the activity: the chosen page and the place on the page come back. */
    @Test fun foldingKeepsThePageAndTheScroll() = show(open.copy(font = 1.6f)) { scenario -> // At this font the open page is longer than its window.
        compose.onNodeWithTag("home-vault-dots").performClick()
        compose.waitForIdle()
        val scroll = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
        fun position() = compose.onAllNodes(scroll).fetchSemanticsNodes().maxOf {
            it.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value() }
        compose.onAllNodes(scroll).let { nodes ->
            nodes.fetchSemanticsNodes().indices.forEach { nodes[it].performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, 90f) } }
        }
        compose.waitForIdle()
        val before = position()
        assertTrue(before > 0f)
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w353dp-h792dp-port-xxhdpi")
        RuntimeEnvironment.setFontScale(1.6f)
        scenario.recreate()
        fill(scenario, folded.copy(font = 1.6f))
        assertEquals(before, position())
        assertTrue("the second page is still the one in view", bounds("home-cash-card").left >= (folded.width - 17) * DENSITY || bounds("home-cash-card").left < 0f)
    }

    /** Pictures of every size for a person to look at, in the test reports. Invented data only. */
    @Test fun picturesForReview() {
        val folder = java.io.File("build/reports/tests/adaptive").apply { mkdirs() }
        for (window in windows) for (dark in listOf(true, false)) {
            this.dark = dark
            show(window) { scenario ->
                fun picture(part: Int) = scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                    view.draw(android.graphics.Canvas(bitmap))
                    java.io.File(folder, "home-${window.width}x${window.height}-${window.font}-${if (dark) "dark" else "light"}-$part.png").outputStream()
                        .use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                picture(1)
                val scroll = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
                val nodes = compose.onAllNodes(scroll)
                for (part in 2..3) {
                    nodes[nodes.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, (window.height - 220f) * DENSITY) }
                    compose.waitForIdle()
                    picture(part)
                }
            }
        }
        dark = true
    }

    /** Regression: before the app is set up there are no tabs, and the page's last button went under the system's bar. */
    @Test fun withoutTabsThePageKeepsClearOfTheSystemBar() {
        for (window in listOf(folded, open)) show(window) { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MasroofTheme(darkTheme = true) {
                        MasroofScreenBackground(edgeToEdge = true) {
                            MasroofFrame(emptyList(), {}, { MasroofAppBar("مصروف", insets = it) }) {
                                // The page pads itself too, as a sheet or a form does: the bar is kept clear of once, not twice.
                                Box(Modifier.fillMaxSize().navigationBarsPadding().testTag("first-page"))
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            scenario.onActivity { activity ->
                ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 36 * DENSITY, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 24 * DENSITY)).build())
            }
            compose.waitForIdle()
            assertEquals("$window", ((window.height - 24) * DENSITY).toFloat(), bounds("first-page").bottom)
        }
    }

    @Test fun theDoubtMarkSaysWhy() = show(folded) {
        val marks = compose.onAllNodesWithTag("home-doubt-mark", useUnmergedTree = true)
        // Six old reference balances are no reason by themselves; the bank with no balance is the only one marked.
        assertEquals(1, marks.fetchSemanticsNodes().size)
        marks[0].performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNodeWithTag("home-doubt-why").assertExists()
        compose.onNodeWithText("ما نعرف رصيد الحساب", substring = true).assertExists()
    }

    @Test fun oneQuietLineWhileOldMovementsAreCorrected() {
        show(folded, LedgerWork.UPDATING) { compose.onNodeWithText("نرتّب حركاتك القديمة", substring = true).assertExists() }
        show(folded) { assertEquals(0, all("home-ledger-work").size) }
    }

    private companion object { const val DENSITY = 3 }
}

/**
 * Whether a line is wider than the text it is drawn in. [TextLayoutResult.didOverflowWidth] cannot say it: a plain text is laid
 * out again in all the room it was offered, so there it is true for text that fits.
 */
internal fun TextLayoutResult.isCutAtItsEnd(): Boolean = (0 until lineCount).any { getLineRight(it) - getLineLeft(it) > size.width + 1f }
