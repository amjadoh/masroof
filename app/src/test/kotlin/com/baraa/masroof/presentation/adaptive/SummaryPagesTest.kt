package com.baraa.masroof.presentation.adaptive

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import com.baraa.masroof.R
import com.baraa.masroof.application.commitment.OwedItemActions
import com.baraa.masroof.application.dashboard.CommitmentDashboardSource
import com.baraa.masroof.application.dashboard.CommitmentDue
import com.baraa.masroof.application.dashboard.CommitmentDues
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.LoanEnd
import com.baraa.masroof.application.dashboard.LoanEndReason
import com.baraa.masroof.application.dashboard.LoanMarkStore
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.presentation.common.AmountPrivacyIconButton
import com.baraa.masroof.presentation.common.MasroofAppBar
import com.baraa.masroof.presentation.common.MasroofFrame
import com.baraa.masroof.presentation.common.MasroofIcons
import com.baraa.masroof.presentation.common.MasroofNavigationItem
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.common.ReviewNotificationIconButton
import com.baraa.masroof.presentation.common.SettingsIconButton
import com.baraa.masroof.presentation.dashboard.AccountDetailScreen
import com.baraa.masroof.presentation.dashboard.AccountsSummaryScreen
import com.baraa.masroof.presentation.dashboard.CardDetailScreen
import com.baraa.masroof.presentation.dashboard.CardsSummaryScreen
import com.baraa.masroof.presentation.dashboard.CommitmentsSummaryScreen
import com.baraa.masroof.presentation.dashboard.DashboardFlowDetailMode
import com.baraa.masroof.presentation.dashboard.DashboardFlowDetailScreen
import com.baraa.masroof.presentation.dashboard.DashboardScreen
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.dashboard.LoanDetailScreen
import com.baraa.masroof.presentation.locale.AppLocaleContext
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The home and the pages behind its cards, on one set of invented data: a figure is the same on the home and on the page that
 * explains it, the cards of a page are of one size, and nothing is cut at any size the owner's phone has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SummaryPagesTest {
    @get:Rule val compose = createEmptyComposeRule()

    private data class Window(val width: Int, val height: Int, val font: Float = 1f, val dark: Boolean = true)
    private class Page(val name: String, val tab: Int, val body: @Composable () -> Unit)

    private val state = InventedHome.full()
    private val actions = OwedItemActions(LoanMarkStore.NONE, null, null, ZoneId.systemDefault())
    private val home = Page("home", 0) {
        DashboardScreen(state = state, onPrevious = {}, onNext = {}, onCurrent = {}, onRetry = {}, onRescan = {}, onOpenAllTransactions = {},
            onOpenTransaction = {}, onOpenCommitments = {}, onManageCardsInSettings = {}, onOpenAccountsSummary = {}, onOpenBankAccounts = {}, onOpenCardsSummary = {},
            onOpenLoansSummary = {}, onOpenMerchantsSummary = {}, onOpenLoanDetail = {}, onOpenCardDetail = {}, onOpenDebitDetail = {},
            onRequestSmsPermission = {}, onOpenAppSettings = {}, onOpenCustomize = {}, onDismissCustomize = {}, onSaveCustomize = {},
            onToggleCustomizeSection = {}, onMoveCustomizeSection = { _, _ -> })
    }
    private val visa = Page("visa", 1) { CardsSummaryScreen(state, {}, {}, {}, emptyMap(), showBack = false) }
    private val owed = Page("owed", 2) { CommitmentsSummaryScreen(state, {}, {}, actions = actions, showBack = false) }
    private val accounts = Page("accounts", 0) { AccountsSummaryScreen(state, {}, {}) }
    /** The page of the cards at one of its other kinds: with cards of that kind only, it opens at it. */
    private fun cardsOf(name: String, keep: (CreditFacilitiesOverview) -> CreditFacilitiesOverview) = Page(name, 1) {
        CardsSummaryScreen(state.copy(creditFacilities = keep(state.creditFacilities!!)), {}, {}, {}, emptyMap(), showBack = false)
    }
    private val mada = cardsOf("mada") { it.copy(facilities = emptyList(), prepaidCards = emptyList()) }
    private val prepaid = cardsOf("prepaid") { it.copy(facilities = emptyList(), debitCards = emptyList()) }
    private fun flow(name: String, mode: DashboardFlowDetailMode) = Page(name, 0) { DashboardFlowDetailScreen(mode, state.glance!!.month!!, state, {}, {}) }
    private val spent = flow("spent", DashboardFlowDetailMode.Expense)
    private val income = flow("income", DashboardFlowDetailMode.Income)
    private val pages = listOf(home, spent, income, visa, mada, prepaid, owed, accounts,
        Page("account", 0) { AccountDetailScreen(state.ownedAccounts.first(), state, {}, {}) },
        Page("card", 1) { CardDetailScreen(state.creditFacilities!!.facilities.first().primary, state, {}, {}) },
        Page("loan", 2) { LoanDetailScreen(state.loansOverview!!.loans.first(), state, {}, {}, actions) })
    private val folded = Window(353, 792)

    private fun show(window: Window, page: Page, body: (ActivityScenario<ComponentActivity>) -> Unit) {
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w${window.width}dp-h${window.height}dp-${if (window.width > window.height) "land" else "port"}-xxhdpi")
        RuntimeEnvironment.setFontScale(window.font)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                WindowCompat.setDecorFitsSystemWindows(activity.window, false)
                activity.setContent {
                    val arabic = AppLocaleContext.wrap(LocalContext.current, "ar")
                    CompositionLocalProvider(LocalContext provides arabic, LocalConfiguration provides arabic.resources.configuration,
                        LocalSettingsBankNames provides InventedHome.names) { MasroofTheme(darkTheme = window.dark) { Frame(page) } }
                }
            }
            compose.waitForIdle()
            scenario.onActivity { activity ->
                ViewCompat.dispatchApplyWindowInsets(activity.window.decorView, WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 36 * DENSITY, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 24 * DENSITY)).build())
            }
            compose.waitForIdle()
            body(scenario)
        }
    }

    @Composable
    private fun Frame(page: Page) = MasroofScreenBackground(edgeToEdge = true) {
        val tabs = listOf(R.string.approved_nav_home to MasroofIcons.dashboard, R.string.nav_visa to MasroofIcons.cardPayment, R.string.approved_commitments to MasroofIcons.calendar,
            R.string.approved_nav_transactions to MasroofIcons.recentTransactions, R.string.nav_analysis to MasroofIcons.analysis)
        MasroofFrame(tabs.mapIndexed { index, (label, icon) -> MasroofNavigationItem(stringResource(label), icon, index == page.tab) }, {}, { insets ->
            MasroofAppBar(stringResource(R.string.app_name), insets = insets) {
                AmountPrivacyIconButton()
                ReviewNotificationIconButton(3, {})
                SettingsIconButton(2) {}
            }
        }) { Box(Modifier.fillMaxSize().testTag("page")) { page.body() } }
    }

    private fun rect(node: SemanticsNode) = Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    private fun nodes(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
    private fun texts(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.filterNot { c -> c.category == CharCategory.FORMAT } } + node.children.flatMap(::texts)

    /** The first text of the node that is a figure and nothing else. */
    private fun figure(node: SemanticsNode): BigDecimal =
        texts(node).first { FIGURE.matches(it) }.replace(",", "").let(::BigDecimal)

    /** Regression (the owner, 2026-12-24): numbers here and there confuse. What a card on the home says is what its page says. */
    @Test fun aFigureOnTheHomeIsTheFigureOfItsPage() {
        val outside = mutableMapOf<String, BigDecimal>()
        show(folded, home) { listOf("visa", "commitments", "loans").forEach { outside[it] = figure(nodes("home-owed-$it").single()) } }
        val inside = mutableMapOf<String, BigDecimal>()
        show(folded, visa) { inside["visa"] = figure(nodes("owed-visa").single()) }
        show(folded, owed) { listOf("commitments", "loans").forEach { inside[it] = figure(nodes("owed-$it").single()) } }
        assertEquals(outside, inside)
        assertTrue("$outside", outside.values.all { it.signum() > 0 })
    }

    /** Regression: «المصروف» on the home opened «تفاصيل الصادر» with another figure, card repayments inside it and card purchases outside. */
    @Test fun whatWentOutAndWhatCameInAreTheSameInsideAndTheirLinesAddUp() {
        for ((label, name, figure) in listOf(Triple("تفاصيل الصادر", "المصروف", "7654.30"), Triple("تفاصيل الوارد", "الدخل", "9100.00"))) show(folded, home) {
            compose.onNode(SemanticsMatcher("opens $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label })
                .performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            fun amounts(tag: String) = texts(nodes(tag).single()).filter { "ر.س" in it }.map { it.substringBefore(' ').replace(",", "").let(::BigDecimal) }
            assertEquals(name, BigDecimal(figure).toDouble(), amounts("flow-total").single().toDouble(), 0.001)
            assertEquals(name, BigDecimal(figure).toDouble(), amounts("flow-parts").sumOf { it }.toDouble(), 0.001)
            assertTrue(name, name in texts(nodes("flow-total").single()))
            assertTrue(name, texts(nodes("flow-left-out").single()).any { it.startsWith("ما ينحسب") })
        }
    }

    /** Under each heading the cards that make up its figure come first, and they add up to it. What it leaves out stands under words that say so. */
    @Test fun theCardsUnderAHeadingAddUpToIt() = show(folded, owed) {
        assertEquals(1, nodes("owed-unsure").size)
        val after = (nodes("owed-after") + nodes("owed-unsure")).map { rect(it).top }
        for ((heading, tag) in listOf("owed-commitments" to "owed-tile", "owed-loans" to "loan-tile")) {
            val top = rect(nodes(heading).single()).bottom
            val tiles = nodes(tag).map { rect(it).top to figure(it) }.filter { it.first >= top }.sortedBy { it.first }
            val line = after.filter { it > top }.minOrNull() ?: Float.MAX_VALUE
            assertEquals(heading, figure(nodes(heading).single()).toDouble(), tiles.filter { it.first < line }.sumOf { it.second }.toDouble(), 0.001)
        }
    }

    /** Regression: a card with a statement and purchases after it showed the first amount alone, so the cards were less than the figure over them. */
    @Test fun thePaymentsUnderTheVisaFigureAddUpToIt() = show(folded, visa) {
        fun amounts(tag: String) = nodes(tag).single().let(::texts).filter { "ر.س" in it }.map { it.substringBefore(' ').replace(",", "").let(::BigDecimal) }
        val figure = figure(nodes("owed-visa").single())
        assertEquals("${texts(nodes("visa-payments").single())}", figure.toDouble(), amounts("visa-payments-now").sumOf { it }.toDouble(), 0.001)
        assertTrue("the ones after it are not in it", amounts("visa-payments").sumOf { it } > figure)
        // What was paid stays in sight after the card asks for nothing.
        assertEquals(1, nodes("commitments-paid").size)
    }

    /** Regression: with one payment, and that one after the period, the figure said nothing is owed right over a card that asked for money. */
    @Test fun aPaymentAfterThePeriodSaysThatItIs() {
        val visaDues = state.glance!!.upcoming.filter { it.source == CommitmentDashboardSource.CREDIT_CARD }
        fun with(due: CommitmentDue) = state.copy(glance = state.glance!!.copy(upcoming = listOf(due)))
        fun page(of: DashboardUiState) = Page("visa", 1) { CardsSummaryScreen(of, {}, {}, {}, emptyMap(), showBack = false) }
        show(folded, page(with(visaDues.last()))) {
            assertEquals(0, figure(nodes("owed-visa").single()).signum())
            assertEquals(0, nodes("visa-payments-now").size)
            assertTrue("${texts(nodes("visa-payments").single())}", texts(nodes("visa-payments").single()).any { it.startsWith("بعد ") })
        }
        // Alone and inside the period it is the figure itself, so it is not said twice.
        show(folded, page(with(visaDues.first()))) { assertEquals(0, nodes("visa-payments").size) }
    }

    /**
     * Regression: dollars stood among the cards of a figure in riyals that does not count them, and what has no date stood under
     * «بعد 29 ديسمبر». Each stands under its own words, and the figure is still the sum of what comes before them.
     */
    @Test fun whatTheFigureDoesNotCountStandsUnderWordsThatSayWhy() {
        val upcoming = state.glance!!.upcoming
        val card = upcoming.first { it.source == CommitmentDashboardSource.CREDIT_CARD }
        val club = upcoming.first { it.source == CommitmentDashboardSource.USER }
        val dollars = Money.of("70", Currency.USD)
        val with = state.copy(glance = state.glance!!.copy(upcoming = upcoming + listOf(
            card.copy(key = "credit:BANK_SAB:7001", amount = dollars), card.copy(key = "credit:BANK_SAB:7002", dueDate = null, daysUntil = null),
            club.copy(key = "u-dollars", amount = dollars), club.copy(key = "u-undated", dueDate = null, daysUntil = null))))
        show(folded, Page("visa", 1) { CardsSummaryScreen(with, {}, {}, {}, emptyMap(), showBack = false) }) {
            val said = texts(nodes("visa-payments").single())
            val figure = figure(nodes("owed-visa").single())
            val counted = nodes("visa-payments-now").single().let(::texts).filter { "ر.س" in it }.map { it.substringBefore(' ').replace(",", "").let(::BigDecimal) }
            assertEquals("$said", figure.toDouble(), counted.sumOf { it }.toDouble(), 0.001)
            assertEquals("$said", 1, said.count { it == "بعملة ثانية، ومو محسوب فوق" })
            assertEquals("$said", 1, said.count { it == "ما له موعد، ومو محسوب فوق" })
            assertEquals("$said", 0, nodes("visa-payments-now").single().let(::texts).count { it == "بدون موعد محدد" || "70" in it })
        }
        show(folded, Page("owed", 2) { CommitmentsSummaryScreen(with, {}, {}, actions = actions, showBack = false) }) {
            // A line, and the tiles from it to the next one.
            val lines = (nodes("owed-after") + nodes("owed-undated") + nodes("owed-other_currency") + nodes("owed-unsure")).map { rect(it).top }
            val tiles = nodes("owed-tile").map { rect(it).top to texts(it) }
            fun under(tag: String) = rect(nodes(tag).first()).top.let { top -> tiles.filter { (at, _) -> at > top && lines.none { it > top && it < at } }.map { it.second } }
            assertEquals("${under("owed-undated")}", 1, under("owed-undated").size)
            assertTrue("${under("owed-other_currency")}", under("owed-other_currency").single().any { "70" in it })
            assertTrue("${under("owed-after")}", under("owed-after").none { tile -> tile.any { it == "بدون موعد محدد" || it == "70" } })
            val top = rect(nodes("owed-commitments").single()).bottom
            val counted = nodes("owed-tile").filter { tile -> rect(tile).top.let { it >= top && it < lines.filter { line -> line > top }.min() } }
            assertEquals(figure(nodes("owed-commitments").single()).toDouble(), counted.sumOf { figure(it) }.toDouble(), 0.001)
        }
    }

    /**
     * Regression: a loan whose installment is inside its overdrawn account stood under «ما له موعد», and one that ended this month stood
     * after the last line and read as part of it. Each has words of its own, right after the ones in the figure.
     */
    @Test fun aLoanInsideAnAccountAndOneThatEndedStandUnderTheirOwnWords() {
        val today = LocalDate.now()
        val loans = state.loansOverview!!
        val snb = loans.loans.single { it.bank.id == "BANK_SNB" }
        val car = loans.loans.single { it.bank.id == "BANK_ALRAJHI" }
        val ended = loans.finished.single().copy(end = LoanEnd(Instant.now(), today, LoanEndReason.PAID_DOWN))
        val (its, rest) = state.commitmentsOverview.rows.partition { it.key.startsWith("loan-BANK_SNB") }
        val rows = rest + its.first().copy(key = "loan:BANK_SNB:PERSONAL", expectedDate = today.minusDays(2)) +
            its.first().copy(key = "overdraft:BANK_SNB:1009", source = CommitmentDashboardSource.ACCOUNT_OVERDRAFT, displayName = "حساب", loanKey = null,
                expectedDate = null, accountKey = "BANK_SNB:1009", referenceAsOf = today.minusDays(3))
        val with = state.copy(glance = state.glance!!.copy(upcoming = CommitmentDues.unique(rows, today)), loansOverview = loans.copy(loans = loans.loans + ended, finished = emptyList()),
            commitmentsOverview = state.commitmentsOverview.copy(rows = rows))
        val page = Page("owed-inside", 2) { CommitmentsSummaryScreen(with, {}, {}, actions = actions, showBack = false) }
        show(folded, page) {
            val from = rect(nodes("owed-loans").single()).bottom
            val lines = listOf("owed-inside", "owed-over", "owed-after", "owed-undated").flatMap { tag -> nodes(tag).map { tag to rect(it).top } }
                .filter { it.second > from }.sortedBy { it.second }
            fun placeOf(loan: LoanOverview): String {
                val tile = nodes("loan-tile").single { tile -> texts(tile).any { loan.displayLabel in it } }
                return lines.lastOrNull { it.second < rect(tile).top }?.first ?: "asked"
            }
            assertEquals("$lines", listOf("owed-inside", "owed-over", "asked"), listOf(snb, ended, car).map(::placeOf))
            assertEquals(listOf("owed-inside", "owed-over"), lines.map { it.first }.take(2))
        }
        for (window in listOf(folded, folded.copy(dark = false), folded.copy(font = 2f), Window(784, 724), Window(784, 724, dark = false))) show(window, page) { scenario ->
            compose.onAllNodesWithTag("owed-inside", useUnmergedTree = true)[0].performScrollTo()
            compose.waitForIdle()
            picture(scenario, page, window, 1)
        }
    }

    /** Regression: with a large font what a face says at the end of its line took the line, and the words over the figure broke letter by letter. */
    @Test fun theWordsOverAFigureStayOnOneLine() {
        for (font in listOf(1f, 1.3f, 2f)) for ((page, face) in listOf(mada to "debit-face", prepaid to "prepaid-face", accounts to "account-face")) show(folded.copy(font = font), page) {
            assertTrue(nodes(face).isNotEmpty())
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag(face)), useUnmergedTree = true).fetchSemanticsNodes().forEach { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
                results.forEach { assertEquals("${page.name} $font ${it.layoutInput.text}", 1, it.lineCount) }
            }
        }
    }

    /** Regression: a period that is over said what is owed by its last day and called paid things late. */
    @Test fun aPeriodThatIsOverAsksForNothing() {
        val over = state.copy(isCurrentPeriod = false, glance = state.glance!!.copy(owedUntil = null))
        val pages = listOf(Page("visa", 1) { CardsSummaryScreen(over, {}, {}, {}, emptyMap(), showBack = false) },
            Page("owed", 2) { CommitmentsSummaryScreen(over, {}, {}, actions = actions, showBack = false) })
        for (page in pages) show(folded, page) {
            val said = texts(nodes("page").single())
            assertEquals("${page.name} $said", 0, said.count { "متأخر" in it || "المستحق لين" in it || it == "بدون موعد محدد" })
        }
        show(folded, Page("home", 0) { com.baraa.masroof.presentation.dashboard.HomeOwed(over.glance, {}, {}) }) { assertEquals(0, nodes("home-owed").size) }
    }

    /** Regression (the owner, 2026-12-24): cards of one size, on a page and from page to page. */
    @Test fun theCardsOfAPageAreOfOneSize() {
        fun sizes(tag: String) = nodes(tag).map { it.size.width to it.size.height }
        val faces = mutableListOf<Pair<Int, Int>>()
        show(folded, visa) { faces += sizes("credit-card-face").also { assertEquals(3, it.size) } }
        show(folded, accounts) { faces += sizes("account-face").also { assertTrue(it.size >= 6) } }
        assertEquals("$faces", 1, faces.distinct().size)
        val wide = mutableListOf<Pair<Int, Int>>()
        show(folded, home) { wide += sizes("home-upcoming-card") }
        show(folded, visa) { wide += sizes("owed-visa") }
        show(folded, owed) { listOf("owed-commitments", "owed-loans", "owed-tile", "loan-tile", "owed-unseen-tile").forEach { wide += sizes(it) } }
        assertEquals("$wide", 1, wide.distinct().size)
    }

    /** Text is never cut in height, and a figure is never shortened, at any font the owner can choose. */
    @Test fun noTextIsCut() {
        val problems = mutableListOf<String>()
        for (window in listOf(folded, folded.copy(font = 1.3f), folded.copy(font = 2f), Window(784, 724))) for (page in pages) show(window, page) {
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().forEach { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
                results.forEach { text ->
                    val written = text.layoutInput.text.text
                    if (text.didOverflowHeight) problems += "${page.name} $window cut in height: $written"
                    if (written.any(Char::isDigit) && ((0 until text.lineCount).any(text::isLineEllipsized) || text.isCutAtItsEnd())) problems += "${page.name} $window shortened: $written"
                }
            }
        }
        assertEquals(problems.joinToString("\n"), 0, problems.size)
    }

    /** Pictures of every page for a person to look at, in the test reports. Invented data only. */
    @Test fun picturesForReview() {
        val windows = listOf(folded, folded.copy(dark = false), folded.copy(font = 1.3f), folded.copy(font = 2f), Window(784, 724), Window(784, 724, dark = false))
        for (window in windows) for (page in pages) show(window, page) { scenario ->
            picture(scenario, page, window, 1)
            val scroll = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            for (part in 2..3) {
                val last = scroll.fetchSemanticsNodes().lastIndex
                val range = scroll.fetchSemanticsNodes()[last].config[SemanticsProperties.VerticalScrollAxisRange]
                if (range.value() >= range.maxValue()) break
                scroll[last].performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, (window.height - 220f) * DENSITY) }
                compose.waitForIdle()
                picture(scenario, page, window, part)
            }
        }
    }

    private fun picture(scenario: ActivityScenario<ComponentActivity>, page: Page, window: Window, part: Int) {
        val folder = File("build/reports/tests/adaptive").apply { mkdirs() }
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File(folder, "page-${page.name}-${window.width}-${window.font}-${if (window.dark) "dark" else "light"}-$part.png").outputStream()
                .use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private companion object {
        const val DENSITY = 3
        val FIGURE = Regex("[0-9][0-9,]*(\\.[0-9]+)?")
    }
}
