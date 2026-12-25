package com.baraa.masroof.presentation.adaptive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import com.baraa.masroof.application.credit.CardCompanionProfile
import com.baraa.masroof.application.credit.CardCompanionProfileRepository
import com.baraa.masroof.application.credit.CardCompanionWorkflow
import com.baraa.masroof.application.dashboard.CommitmentsOverviewBuilder
import com.baraa.masroof.application.dashboard.CompanionPlan
import com.baraa.masroof.application.dashboard.CompanionPlanProgress
import com.baraa.masroof.application.dashboard.CompanionPosition
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.LoansOverview
import com.baraa.masroof.application.dashboard.LocalizedDueNames
import com.baraa.masroof.application.dashboard.MoneyAtAGlance
import com.baraa.masroof.application.locale.AppDigits
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.dashboard.CardCompanionViewModel
import com.baraa.masroof.presentation.dashboard.CardDetailScreen
import com.baraa.masroof.presentation.dashboard.CreditCardDetailSummaryCard
import com.baraa.masroof.presentation.dashboard.DashboardUiState
import com.baraa.masroof.presentation.dashboard.HomeUpcoming
import com.baraa.masroof.presentation.dashboard.LocalCardCompanionViewModel
import com.baraa.masroof.presentation.dashboard.OwnedCardUi
import com.baraa.masroof.presentation.locale.AppLocaleContext
import com.baraa.masroof.presentation.locale.LocaleDisplayFormatters
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.testsupport.CardDueCases
import com.baraa.masroof.testsupport.SettingsViewModelTestSupport
import com.baraa.masroof.ui.theme.MasroofTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Regression: the face said 700 by the bank's day, and the big line under it said to pay 900 on a later one. The page now
 * says each amount beside its own day and what they add up to, the same as the face and the home page. Invented card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h792dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardDuePageTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val cases = CardDueCases(LocalDate.now())
    private val large = CardDueCases.Case("large amounts", cases.cards("12345.67", boughtAfter = "2345.67", owed = "14691.34"),
        listOf(cases.statementDate to CardDueCases.money("12345.67"), cases.closingDay to CardDueCases.money("2345.67")), BigDecimal("14691.34"))
    private val noBalance = CardDueCases.Case("limit saved, no balance yet", cases.cards(null, owed = null), emptyList(), BigDecimal.ZERO)
    private val noDay = CardDueCases.Case("no limit, statement paid whole, and purchases after it", cases.cards("700", boughtAfter = "200", paidSince = "700", owed = null), emptyList(), BigDecimal("200"))

    /** Every state, one line each, so a failure shows all that went wrong: the rows under the face, the face, and «مواعيد السداد». */
    @Test fun everyAmountStandsBesideItsOwnDayOnThePageTheFaceAndTheHome() = window { page ->
        fun line(name: String, page: List<String>, face: String, home: List<String>) = "$name: page ${said(page)}; face $face; home ${said(home)}"
        val wanted = cases.all.map { case -> case.parts.map { (on, amount) -> "${dayText(on)} ${moneyText(amount)}" }.let { line(case.name, it, it.firstOrNull() ?: "nothing", it) } }
        val written = cases.all.map { case ->
            page.open(case, home = true)
            line(case.name, rows("card-due"), face(), rows("home-upcoming-list"))
        }
        assertEquals(wanted.joinToString("\n"), written.joinToString("\n"))
    }

    @Test fun theTotalIsWrittenOnceAndOnlyUnderMoreThanOneAmount() = window { page ->
        for (case in cases.all) {
            page.open(case)
            val total = texts("card-due").count { it == "اللي عليك الحين" }
            assertEquals(case.name, if (case.parts.size > 1) 1 else if (case.name == "no statement") 1 else 0, total)
            if (case.parts.size > 1) assertEquals(case.name, 1, texts("card-due").count { it == moneyText(case.owed.toPlainString()) })
        }
    }

    @Test fun aLateStatementSaysSoAndACreditAndNothingAreOneSentence() = window { page ->
        page.open(cases.all.single { it.name == "statement past its date, and purchases after it" })
        assertEquals(1, texts("card-due").count { it == "فات موعده" })
        page.open(cases.all.single { it.name == "a credit" })
        assertEquals(listOf("ما عليك شي، ولك ${moneyText("50")} زيادة"), texts("card-due"))
        page.open(cases.all.single { it.name == "statement paid whole" })
        assertEquals(listOf("ما عليك شي"), texts("card-due"))
        page.open(noBalance, limit = true)
        assertEquals(listOf("بانتظار رسالة رصيد من البنك"), texts("card-due"))
        // No limit is saved, so what came after the statement has no day; it is said once, and not again in the card's data.
        page.open(noDay)
        assertEquals(listOf("اللي عليك الحين · تقديري", moneyText("200")), texts("card-due"))
        compose.onAllNodesWithText("المستحق الآن", substring = true, useUnmergedTree = true).assertCountEquals(0)
        // The balance came and only the limit is missing: the setup card asks for it, and nothing says the bank is late.
        val unset = noBalance.card.primary.let { it.copy(snapshot = it.snapshot!!.copy(availableBalance = CardDueCases.money("5000"))) }
        page.open(noBalance.copy(cards = noBalance.cards.copy(facilities = listOf(noBalance.card.copy(primary = unset)))))
        compose.onAllNodesWithTag("card-due", useUnmergedTree = true).assertCountEquals(0)
    }

    /** The owner's words: every tap shows something, and that confuses. */
    @Test fun nothingOnThePageWaitsForATapToSayWhatIsOwed() = window { page ->
        for (case in cases.all) {
            page.open(case)
            compose.onAllNodesWithText("اضغط للتفاصيل", substring = true, useUnmergedTree = true).assertCountEquals(0)
            assertTrue(case.name, texts("card-due").isNotEmpty())
            val taps = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and hasAnyAncestor(hasTestTag("card-due")), useUnmergedTree = true)
            assertEquals(case.name, 0, taps.fetchSemanticsNodes().size)
        }
    }

    @Test fun whatWaitedBehindTheTapIsWrittenInTheCardsData() = window { page ->
        val plan = CompanionPlan("p", "Invented store", 120_000, 12, cases.today.minusMonths(1), Instant.EPOCH)
        val position = CompanionPosition(limit = 1_000_000, available = 700_000, availableEstimated = false, availableAt = null, installmentDue = 10_000, installmentBy = cases.statementDate,
            purchasesDue = 180_000, credit = 0, toPay = 190_000, payBy = cases.statementDate, purchaseGoal = cases.closingDay,
            plans = listOf(CompanionPlanProgress(plan, 1, false, 110_000)), latestBill = null, amountDue = 190_000)
        val row = cases.all.first().card.primary
        page.draw { CreditCardDetailSummaryCard(row, ZoneId.systemDefault(), position = position) }
        fun once(vararg texts: String) = texts.forEach { compose.onAllNodesWithText(it, useUnmergedTree = true).assertCountEquals(1) }
        once("أقساط لم تُفوتر بعد", moneyText("1100"), "قسط مستحق · ${dayText(cases.statementDate)}", moneyText("100"), "مشتريات", moneyText("1800"), "تقدير من الرسائل حتى ترفع كشف البطاقة. الزيادة لصالحك لا تسدد قسطًا.")
        compose.onAllNodesWithText("زيادة لك", useUnmergedTree = true).assertCountEquals(0)
        page.draw { CreditCardDetailSummaryCard(row, ZoneId.systemDefault(), position = position.copy(installmentDue = 0, installmentBy = null, purchasesDue = 0, credit = 5_000, toPay = 0, plans = emptyList(), amountDue = -5_000)) }
        once("زيادة لك", moneyText("50"))
        listOf("أقساط لم تُفوتر بعد", "قسط مستحق", "مشتريات").forEach { compose.onAllNodesWithText(it, substring = true, useUnmergedTree = true).assertCountEquals(0) }
        page.draw { CreditCardDetailSummaryCard(row, ZoneId.systemDefault(), position = position.copy(installmentBy = cases.lateDate)) }
        once("قسط مستحق · فات موعده")
    }

    /** Regression: the card's page said «قريبًا» about uploading its statement, which the app already does. */
    @Test fun theCardsPageUploadsItsStatementInsteadOfSayingSoon() = window { page ->
        page.open(cases.all.first())
        compose.onAllNodesWithText("قريبًا", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("ارفع كشف البطاقة").performScrollTo().performClick()
        assertEquals(1, page.uploads)
    }

    @Test fun aSupplementaryCardKeepsTheSharedDueInItsDataOnly() = window { page ->
        val case = cases.all.first()
        val second = case.card.primary.copy(last4 = "8765")
        val cards = CreditFacilitiesOverview(listOf(case.card.copy(supplementaries = listOf(second))), emptyList(), Currency.SAR)
        page.draw { CardDetailScreen(second, InventedHome.state().copy(ownedCards = listOf(OwnedCardUi(cases.bank, "8765")), creditFacilities = cards), {}, {}) }
        compose.onAllNodesWithTag("card-due", useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("المبلغ المستحق للتسهيل المشترك", useUnmergedTree = true).assertCountEquals(1)
    }

    /** Text is never cut in height, never broken inside a word, and a figure is never shortened. */
    @Test fun noAmountIsCutOnAFoldedOrAnOpenPhoneWithSmallOrLargeText() {
        for ((width, height) in SIZES) for (font in FONTS) window(width, height, font) { page ->
            for (case in listOf(large, cases.all.first { "past its date, and" in it.name }, noDay)) {
                page.open(case)
                for (card in listOf("card-due", "card-data")) {
                    val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true).fetchSemanticsNodes()
                    assertTrue("$card at ${width}x$height, $font", nodes.isNotEmpty())
                    nodes.forEach { node -> whole("${case.name} at ${width}x$height, $font", node) }
                }
            }
        }
    }

    private fun layouts(node: SemanticsNode): List<TextLayoutResult> =
        mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }

    private fun whole(where: String, node: SemanticsNode) {
        for (text in layouts(node)) {
            val written = text.layoutInput.text.text
            for (line in 0 until text.lineCount - 1) {
                val next = text.getLineEnd(line)
                assertTrue("$where broken inside a word: $written", next !in 1 until written.length || !(written[next - 1].isLetterOrDigit() && written[next].isLetterOrDigit()))
            }
            assertTrue("$where cut in height: $written", !text.didOverflowHeight)
            assertTrue("$where shortened: $written", (0 until text.lineCount).none(text::isLineEllipsized))
        }
    }

    /** Regression, seen in the pictures: in the dark the line was the colour of the card, and the words under the statement were as loud as its day. */
    @Test fun aLineIsSeenBetweenTheAmountsAndOnlyTheDayOfTheStatementStandsOut() {
        for (dark in listOf(false, true)) window(dark = dark) { page ->
            page.open(large)
            val (statement, after) = dueRows("card-due")
            val between = mutableSetOf<Int>()
            page.drawn { picture ->
                for (y in statement.boundsInWindow.bottom.toInt() until after.boundsInWindow.top.toInt()) between += picture.getPixel(after.boundsInWindow.center.x.toInt(), y)
            }
            assertTrue("a line between the two, dark $dark", between.size > 1)
            // A row is its day, its month, its name, when, and its amount.
            assertTrue("the day of the statement stands out, dark $dark", inks(statement)[0] != inks(after)[0])
            assertEquals("the words under both are quiet, dark $dark", inks(after)[3], inks(statement)[3])
        }
    }

    /** The colour of each text of a row, in the order of [written]. */
    private fun inks(node: SemanticsNode): List<Color> = layouts(node).map { it.layoutInput.style.color } + node.children.flatMap(::inks)

    /** Pictures for a person to look at, in the test reports. */
    @Test fun picturesForReview() {
        for ((width, height) in SIZES) for (font in FONTS) for (dark in listOf(false, true)) window(width, height, font, dark) { page ->
            page.open(large)
            page.picture("card-due-large-${width}x$height-$font-${if (dark) "dark" else "light"}")
            page.scroll()
            page.picture("card-due-large-${width}x$height-$font-${if (dark) "dark" else "light"}-data")
        }
        val states = cases.all.filter { it.name in setOf("statement partly paid, nothing bought after it", "statement past its date, and purchases after it", "no statement", "a credit", "statement paid whole", "no limit, statement partly paid") } + noDay
        for (dark in listOf(false, true)) window(dark = dark) { page ->
            for (case in states) { page.open(case); page.picture("card-due-${case.name.replace(Regex("[^a-z]+"), "-")}-${if (dark) "dark" else "light"}") }
            page.open(noBalance, limit = true); page.picture("card-due-no-balance-${if (dark) "dark" else "light"}")
        }
    }

    /* ---------- What a page says ---------- */

    private fun moneyText(amount: Money) = AppDigits.display(LocaleDisplayFormatters.money(amount, "ar"))
    private fun moneyText(amount: String) = moneyText(CardDueCases.money(amount))
    private fun dayText(day: LocalDate) = AppDigits.display(LocaleDisplayFormatters.transactionDate(day, "ar"))
    private fun said(rows: List<String>) = rows.joinToString(" + ").ifEmpty { "nothing" }

    private fun written(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::written)

    private fun texts(card: String): List<String> = compose.onAllNodes(hasTestTag(card), useUnmergedTree = true).fetchSemanticsNodes().take(1).flatMap(::written)

    private fun dueRows(card: String): List<SemanticsNode> {
        val row = SemanticsMatcher("a row of dues") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("due-row-") == true }
        return compose.onAllNodes(row and hasAnyAncestor(hasTestTag(card)), useUnmergedTree = true).fetchSemanticsNodes()
    }

    /** The day and the month of the badge, and the amount at the end of the row. */
    private fun rows(card: String): List<String> = dueRows(card).map(::written).map { "${it[0]} ${it[1]} ${it.last()}" }

    /** The amount due on the face and the day under it; an amount that is not asked for has no day. */
    private fun face(): String {
        val texts = texts("credit-card-face")
        val at = texts.indexOf("المستحق")
        // The day stands beside the word, so it comes before the amount.
        val amount = texts.drop(at + 1).first { "ر.س" in it }
        val day = texts[at + 1].takeIf { it != amount }?.substringBefore(" · ")
        val nothing = amount.startsWith("0 ") || amount.any { it in "-\u2212" }
        return if (nothing) day?.let { "nothing, by $it" } ?: "nothing" else "$day $amount"
    }

    /* ---------- The page ---------- */

    private fun window(width: Int = 353, height: Int = 792, font: Float = 1f, dark: Boolean = true, body: (Page) -> Unit) {
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w${width}dp-h${height}dp-${if (width > height) "land" else "port"}-xxhdpi")
        RuntimeEnvironment.setFontScale(font)
        ActivityScenario.launch(ComponentActivity::class.java).use { body(Page(it, dark)) }
    }

    private inner class Page(private val scenario: ActivityScenario<ComponentActivity>, dark: Boolean) {
        private var shown by mutableStateOf(Shown(0) {})
        var uploads = 0

        init {
            scenario.onActivity { activity ->
                activity.setContent {
                    val arabic = AppLocaleContext.wrap(LocalContext.current, "ar")
                    // The setup card asks for the notification permission through the activity, which the Arabic context hides.
                    CompositionLocalProvider(LocalContext provides arabic, LocalConfiguration provides arabic.resources.configuration, LocalSettingsBankNames provides InventedHome.names,
                        LocalActivityResultRegistryOwner provides activity) {
                        MasroofTheme(darkTheme = dark) { MasroofScreenBackground { key(shown.number) { shown.body() } } }
                    }
                }
            }
        }

        fun draw(body: @Composable () -> Unit) {
            shown = Shown(shown.number + 1, body)
            compose.waitForIdle()
        }

        /** The card's own page as the app opens it, with its companion loaded; [home] puts the home's coming payments on the screen with it. */
        fun open(case: CardDueCases.Case, limit: Boolean = case.card.companionDue != null, home: Boolean = false) {
            val profiles = object : CardCompanionProfileRepository {
                var kept = CardCompanionProfile(limitHalalas = CardDueCases.LIMIT.movePointRight(2).longValueExact().takeIf { limit }, closeDay = cases.closingDay.dayOfMonth, closeDayConfirmed = limit)
                override fun get(cardKey: String) = kept
                override fun save(cardKey: String, profile: CardCompanionProfile) { kept = profile }
            }
            val model = CardCompanionViewModel(CardCompanionWorkflow(profiles, SettingsViewModelTestSupport.emptyRawSmsRepository(),
                SettingsViewModelTestSupport.emptyFinancialTransactionRepository(), zone = ZoneId::systemDefault))
            val state = state(case)
            draw {
                CompositionLocalProvider(LocalCardCompanionViewModel provides model) {
                    Column {
                        if (home) HomeUpcoming(state.glance, {}, open = true)
                        CardDetailScreen(case.card.primary, state, {}, {}, onUploadStatement = { uploads++ })
                    }
                }
            }
            val until = System.nanoTime() + 20_000_000_000
            while (model.uiState.value.let { it.snapshot == null || it.loading } && System.nanoTime() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
            assertTrue("${case.name}: the companion was not loaded", model.uiState.value.snapshot != null)
            compose.waitForIdle()
        }

        fun scroll() {
            val page = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            page[page.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.ScrollBy) { by -> by(0f, 520f * DENSITY) }
            compose.waitForIdle()
        }

        fun picture(name: String) = drawn { bitmap ->
            val folder = File("build/reports/tests/adaptive").apply { mkdirs() }
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        fun drawn(use: (Bitmap) -> Unit) {
            scenario.onActivity { activity ->
                val view = activity.window.decorView
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bitmap))
                use(bitmap)
                bitmap.recycle()
            }
        }

        private fun state(case: CardDueCases.Case): DashboardUiState {
            val rows = CommitmentsOverviewBuilder.build(salaryPeriod = FinancialPeriod(cases.today.minusDays(40), cases.today.plusDays(40)), commitments = emptyList(),
                creditFacilities = case.cards, loansOverview = LoansOverview(emptyList(), null, Currency.SAR), transactions = emptyList(), primaryCurrency = Currency.SAR,
                sarEquivalents = emptyMap(), zoneId = ZoneId.systemDefault(), names = LocalizedDueNames { RuntimeEnvironment.getApplication() }).rows
            return InventedHome.state().copy(ownedCards = listOf(OwnedCardUi(cases.bank, CardDueCases.LAST4)), creditFacilities = case.cards,
                glance = MoneyAtAGlance.from(balances = emptyList(), owned = emptyList(), month = null, commitments = rows, today = cases.today,
                    monthEnd = cases.today.plusDays(40), cards = MoneyAtAGlance.cards(case.cards)))
        }
    }

    private class Shown(val number: Int, val body: @Composable () -> Unit)

    private companion object {
        const val DENSITY = 3
        val SIZES = listOf(353 to 792, 784 to 724)
        val FONTS = listOf(1f, 1.6f)
    }
}
