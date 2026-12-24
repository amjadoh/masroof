package com.baraa.masroof.presentation.adaptive

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import com.baraa.masroof.application.dashboard.AccountInflow
import com.baraa.masroof.application.dashboard.AccountOutflow
import com.baraa.masroof.application.dashboard.CompanionPosition
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CurrentAccountSummary
import com.baraa.masroof.application.dashboard.DailySpendingPoint
import com.baraa.masroof.application.dashboard.DailySpendingTrend
import com.baraa.masroof.application.dashboard.DashboardSpendingTrends
import com.baraa.masroof.application.dashboard.DebitCardOverview
import com.baraa.masroof.application.dashboard.LoanOverview
import com.baraa.masroof.application.dashboard.PrepaidCardOverview
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.dashboard.AccountDetailScreen
import com.baraa.masroof.presentation.dashboard.AccountPeriodSummaryCard
import com.baraa.masroof.presentation.dashboard.AccountFace
import com.baraa.masroof.presentation.dashboard.AccountsSummaryAccountCard
import com.baraa.masroof.presentation.dashboard.CardDetailScreen
import com.baraa.masroof.presentation.dashboard.CardOwnershipKey
import com.baraa.masroof.presentation.dashboard.CreditCardFace
import com.baraa.masroof.presentation.dashboard.DebitCardDetailScreen
import com.baraa.masroof.presentation.dashboard.DebitCardDetailSummaryCard
import com.baraa.masroof.presentation.dashboard.DebitCardSummaryTile
import com.baraa.masroof.presentation.dashboard.DebitFace
import com.baraa.masroof.presentation.dashboard.EntitySummaryCard
import com.baraa.masroof.presentation.dashboard.LoanDetailSummaryCard
import com.baraa.masroof.presentation.dashboard.LoanSummaryTile
import com.baraa.masroof.presentation.dashboard.OwnedAccountUi
import com.baraa.masroof.presentation.dashboard.PrepaidCardSection
import com.baraa.masroof.presentation.dashboard.PrepaidFace
import com.baraa.masroof.presentation.locale.AppLocaleContext
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.glance.GlanceBank
import com.baraa.masroof.ui.glance.GlanceBankBoard
import com.baraa.masroof.ui.theme.MasroofGlance
import com.baraa.masroof.ui.theme.MasroofHeroRole
import com.baraa.masroof.ui.theme.MasroofReference
import com.baraa.masroof.ui.theme.MasroofTheme
import com.baraa.masroof.ui.theme.approvedHeroColors
import java.io.File
import java.time.LocalDate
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
 * Regression: a card had its bank's colour on the home page and a fixed teal once opened, and the pages of accounts, debit cards and
 * loans had fixed colours too. What is opened keeps the colour it had outside. Measured on the drawn pixels, on invented data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BankColourInAndOutTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val banks = listOf("SNB", "SAB", "ALRAJHI", "ALINMA", "ALJAZIRA", "RIYAD", "ANB", "BSF", "ALBILAD", "BARQ", "STC", "D360",
        "EMIRATES_NBD", "NOT_LISTED").map { Bank("BANK_$it") }
    private val credits = setOf("home", "visa", "credit-row")
    private val zero = Money.zero(Currency.SAR)
    private val spent = SignedMoneyAmount.of(Money.of("1250", Currency.SAR))

    @Test fun whatIsOpenedKeepsItsBanksColour() {
        for (dark in listOf(true, false)) for (bank in banks) {
            val card = CreditCardDashboardRow(bank, "0000", spent, spent, null, null)
            val debit = DebitCardOverview(bank, "0000", "•• 0000", null, null, null, spent, null)
            val loan = LoanOverview(bank, LoanType.PERSONAL, "", null, null, salaryPeriodPayment = spent, salaryPeriodLabel = null)
            val account = CurrentAccountSummary(AccountInflow(Currency.SAR, zero, zero, zero, zero),
                AccountOutflow(Currency.SAR, zero, zero, zero, zero, zero, zero, zero, zero))
            val pages = listOf<Pair<String, @Composable () -> Unit>>(
                "home" to { CreditCardFace(card, null) {} },
                "visa" to { CreditCardFace(card, null) },
                "credit-row" to { EntitySummaryCard("بطاقة", bank, colourKey = MasroofGlance.creditKey(bank.id)) {} },
                "tile" to { GlanceBankBoard(listOf(GlanceBank(bank.id, "بنك", AnnotatedString("1,250"), "اليوم", doubtful = true)), "", "", {}, {}) },
                "account-face" to { AccountFace(OwnedAccountUi(bank, "1000", periodSummary = account), autoAdded = false, onClick = {}) },
                "debit-face" to { DebitFace(debit, null, emptyList(), onClick = {}) },
                "prepaid-face" to { PrepaidFace(PrepaidCardOverview("p", bank, "0000", "بطاقة", emptyList(), emptySet()), onClick = {}) },
                "account-row" to { AccountsSummaryAccountCard(OwnedAccountUi(bank, "1000", periodSummary = account), onlyAccountInBank = true, autoAdded = false) {} },
                "account" to { AccountPeriodSummaryCard(account, bankId = bank.id) },
                "debit-row" to { DebitCardSummaryTile(debit, null) },
                "debit" to { DebitCardDetailSummaryCard(debit, null) },
                "prepaid" to { PrepaidCardSection(PrepaidCardOverview("p", bank, "0000", "بطاقة", emptyList(), emptySet())) },
                "loan-row" to { LoanSummaryTile(loan) },
                "loan" to { LoanDetailSummaryCard(loan) },
            )
            show(dark, bank.id, { pages.forEach { (tag, page) -> Tagged(tag, page) } }) { picture ->
                val face = hex(MasroofGlance.bankFace(bank.id).toArgb())
                val credit = hex(MasroofGlance.creditFace(bank.id).face.toArgb())
                pages.forEach { (tag, _) -> assertEquals("${bank.id} $tag dark=$dark", if (tag in credits) credit else face, hex(top(picture, tag))) }
            }
        }
    }

    /** The real pages, so a page that forgets to hand its bank on fails here: the fixed account and card colours are nowhere on it. */
    @Test fun noPageOfOneBankHasAFixedColour() {
        val today = LocalDate.now()
        val trend = DailySpendingTrend((0L..9L).map { DailySpendingPoint(today.minusDays(9 - it), SignedMoneyAmount.of(Money.of("${40 + it * it * 5}", Currency.SAR))) }, spent)
        for (dark in listOf(true, false)) for (bank in listOf("SAB", "SNB", "D360").map { Bank("BANK_$it") }) {
            val card = CreditCardDashboardRow(bank, "0000", spent, spent, null, null)
            val debit = DebitCardOverview(bank, "0000", "•• 0000", null, null, null, spent, null)
            val state = InventedHome.state()
            val account = OwnedAccountUi(bank, "1000", periodSummary = state.currentAccount)
            val trends = DashboardSpendingTrends(overall = trend, accounts = trend, creditCards = trend, byAccount = mapOf("${bank.id}:1000" to trend),
                byCard = mapOf(CardOwnershipKey.of(card) to trend, CardOwnershipKey.of(debit) to trend), purchases = trend)
            val full = state.copy(spendingTrends = trends)
            val loan = LoanOverview(bank, LoanType.PERSONAL, "", null, null, salaryPeriodPayment = spent, salaryPeriodLabel = null)
            val pages = listOf<Triple<String, Boolean, @Composable () -> Unit>>(
                Triple("card", true) { CardDetailScreen(card, full, {}, {}) },
                Triple("debit", true) { DebitCardDetailScreen(debit, state = full, onBack = {}, onOpenTransaction = {}, cardNetwork = null) },
                Triple("account", true) { AccountDetailScreen(account, full, {}, {}) },
                Triple("loan-row", false) { LoanSummaryTile(loan) },
            )
            pages.forEach { (name, chart, page) ->
                var fixed = emptyList<Int>()
                show(dark, "page-$name-${bank.id}", {
                    fixed = listOf(MasroofHeroRole.Account, MasroofHeroRole.Card).flatMap { listOf(approvedHeroColors(it).first, MasroofReference.chartColor(it)) }.map { it.toArgb() }
                    page()
                }, scroll = false) { picture ->
                    val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
                    val count = pixels.toList().groupingBy { it }.eachCount()
                    fixed.forEach { assertEquals("${bank.id} $name dark=$dark still has ${hex(it)}", 0, count[it] ?: 0) }
                    val key = if (name == "card") MasroofGlance.creditKey(bank.id) else bank.id
                    if (chart) assertTrue("${bank.id} $name dark=$dark has no line in the bank's colour", (count[MasroofGlance.bankMark(key, dark).toArgb()] ?: 0) > 100)
                    assertTrue("${bank.id} $name dark=$dark has no face", (count[MasroofGlance.bankFace(key).toArgb()] ?: 0) > 50_000)
                }
            }
        }
    }

    @Test fun sabCreditCardIsYellowAsItsPlastic_andSabItselfIsNot() {
        assertEquals("fffff100", hex(MasroofGlance.creditFace("BANK_SAB").face.toArgb()))
        assertTrue(MasroofGlance.bankFace("BANK_SAB") != MasroofGlance.creditFace("BANK_SAB").face)
        assertEquals(MasroofGlance.bankFace("BANK_SNB"), MasroofGlance.creditFace("BANK_SNB").face)
    }

    @Composable private fun Tagged(tag: String, content: @Composable () -> Unit) = Box(Modifier.fillMaxWidth().testTag(tag)) { content() }


    /** The colour most of the first [BAND] dp under the top edge has: the face, whatever text or pattern lies on it. */
    private fun top(picture: Bitmap, tag: String): Int {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val x = node.positionInRoot.x.toInt(); val y = node.positionInRoot.y.toInt()
        val pixels = buildList {
            for (dy in 4 * DENSITY until BAND * DENSITY step 2) for (dx in 40 * DENSITY until node.size.width - 40 * DENSITY step 3)
                add(picture.getPixel(x + dx, y + dy))
        }
        return pixels.groupingBy { it }.eachCount().maxBy { it.value }.key
    }

    private fun hex(argb: Int) = Integer.toHexString(argb)

    private fun show(dark: Boolean, name: String, content: @Composable () -> Unit, scroll: Boolean = true, check: (Bitmap) -> Unit) {
        RuntimeEnvironment.setQualifiers("ar-ldrtl-w353dp-h2600dp-port-xxhdpi")
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val arabic = AppLocaleContext.wrap(LocalContext.current, "ar")
                    CompositionLocalProvider(LocalContext provides arabic, LocalConfiguration provides arabic.resources.configuration,
                        LocalSettingsBankNames provides InventedHome.names) {
                        MasroofTheme(darkTheme = dark) {
                            MasroofScreenBackground {
                                if (!scroll) content() else Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) { content() }
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            scenario.onActivity { activity ->
                val view = activity.findViewById<android.view.View>(android.R.id.content)
                val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(picture))
                val folder = File("build/reports/tests/adaptive").apply { mkdirs() }
                File(folder, "colour-$name-${if (dark) "dark" else "light"}.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
                check(picture)
                picture.recycle()
            }
        }
    }

    private companion object { const val DENSITY = 3; const val BAND = 14 }
}
