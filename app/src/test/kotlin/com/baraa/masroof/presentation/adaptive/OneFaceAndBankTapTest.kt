package com.baraa.masroof.presentation.adaptive

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.baraa.masroof.application.dashboard.CompanionPosition
import com.baraa.masroof.application.dashboard.CreditCardBalanceSnapshot
import com.baraa.masroof.application.dashboard.CreditCardDashboardRow
import com.baraa.masroof.application.dashboard.CreditFacilitiesOverview
import com.baraa.masroof.application.dashboard.CreditFacilityOverview
import com.baraa.masroof.application.dashboard.SignedMoneyAmount
import com.baraa.masroof.application.dashboard.StatementDueSnapshot
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.presentation.common.MasroofScreenBackground
import com.baraa.masroof.presentation.dashboard.AccountsSummaryScreen
import com.baraa.masroof.presentation.dashboard.CardDetailScreen
import com.baraa.masroof.presentation.dashboard.CardOwnershipKey
import com.baraa.masroof.presentation.dashboard.CardsSummaryPages
import com.baraa.masroof.presentation.dashboard.CreditCardDetailSummaryCard
import com.baraa.masroof.presentation.dashboard.CreditCardFace
import com.baraa.masroof.presentation.dashboard.CardsSummaryScreen
import com.baraa.masroof.presentation.dashboard.HomeCashCard
import com.baraa.masroof.presentation.dashboard.OwnedAccountUi
import com.baraa.masroof.presentation.dashboard.OwnedCardUi
import com.baraa.masroof.presentation.dashboard.openedAccount
import com.baraa.masroof.presentation.dashboard.ownedAccountKey
import com.baraa.masroof.presentation.locale.AppLocaleContext
import com.baraa.masroof.presentation.settings.LocalSettingsBankNames
import com.baraa.masroof.ui.theme.MasroofTheme
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The card page has one face of the card, and a bank tile on the home page opens that bank. Invented data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ar-ldrtl-w353dp-h1500dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OneFaceAndBankTapTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val spent = SignedMoneyAmount.of(Money.of("1250", Currency.SAR))
    private val sab = Bank("BANK_SAB"); private val snb = Bank("BANK_SNB")
    private val card = CreditCardDashboardRow(sab, "0000", spent, spent, null, null)
    private val accounts = listOf(OwnedAccountUi(sab, "1002"), OwnedAccountUi(snb, "1006"), OwnedAccountUi(snb, "1008"))
    private val position = CompanionPosition(limit = 1_000_000, available = 400_000, availableEstimated = false, availableAt = null, installmentDue = 0,
        installmentBy = null, purchasesDue = 0, credit = 0, toPay = 0, payBy = LocalDate.of(2026, 1, 20), purchaseGoal = LocalDate.of(2026, 1, 10),
        plans = emptyList(), latestBill = null)

    @Test fun theCardPageHasOneFace() {
        show { CardDetailScreen(card, InventedHome.state(), {}, {}) }
        compose.onAllNodesWithTag("credit-card-face", useUnmergedTree = true).assertCountEquals(1)
        picture("one-face-page")
    }

    /** The owner's words: the card said one thing outside, another inside, and a third after a tap. */
    @Test fun theCardSaysTheSameOutsideAndInside_andATapGoesIn() {
        val opened = mutableListOf<String>()
        val full = card.copy(snapshot = CreditCardBalanceSnapshot(money("4000"), null, null, null, Instant.EPOCH))
        val facility = CreditFacilityOverview(sab, full, emptyList(), StatementDueSnapshot(money("700"), Instant.EPOCH, LocalDate.of(2026, 1, 20)), spent, spent, null, null, Currency.SAR,
            currentOwed = SignedMoneyAmount.of(money("900")))
        val state = InventedHome.state().copy(ownedCards = listOf(OwnedCardUi(sab, "0000")),
            creditFacilities = CreditFacilitiesOverview(listOf(facility), emptyList(), Currency.SAR))
        var inside by mutableStateOf(false)
        show { if (inside) CardDetailScreen(full, state, {}, {}) else CardsSummaryScreen(state, {}, { opened += it.last4 }, {}, emptyMap()) }
        val outside = said()
        compose.onAllNodesWithContentDescription("Noon", useUnmergedTree = true).onFirst().assertExists()
        picture("same-card-outside")
        listOf("1,250", "4,000", "700").forEach { figure -> assertTrue("$figure in $outside", outside.any { figure in it }) }
        compose.onAllNodesWithTag("credit-card-face").onFirst().performClick()
        assertEquals(listOf("0000"), opened)
        inside = true
        compose.waitForIdle()
        picture("same-card-inside")
        assertEquals(outside, said())
        compose.onNodeWithTag("credit-card-face").assertHasNoClickAction()
        compose.onAllNodesWithText("900", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test fun theNoonCardKeepsItsRoom_withLongAmountsAndLargeText() {
        val long = SignedMoneyAmount.of(money("12345.67"))
        val full = card.copy(statementSpendingNet = long, snapshot = CreditCardBalanceSnapshot(money("23456.78"), money("12345.67"), LocalDate.of(2026, 1, 20), null, Instant.EPOCH))
        show { Column {
            CreditCardFace(full, null, Modifier.width(272.dp))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) { CreditCardFace(full, null, Modifier.width(272.dp)) }
        } }
        picture("noon-long")
        val word = compose.onAllNodesWithContentDescription("Noon", useUnmergedTree = true)
        val number = compose.onAllNodesWithText("0000", substring = true, useUnmergedTree = true)
        repeat(2) { assertTrue(word[it].getUnclippedBoundsInRoot().right <= number[it].getUnclippedBoundsInRoot().left) }
    }

    @Test fun whatWasOnlyOnTheOldFaceIsInTheDetails() {
        show { CreditCardDetailSummaryCard(card, ZoneId.of("Asia/Riyadh"), position = position) }
        listOf("مستخدم من", "6,000", "متاح من", "4,000").forEach { compose.onAllNodesWithText(it, substring = true, useUnmergedTree = true).assertCountEquals(1) }
    }

    /** The bank said 4,000 is left; a repayment after it makes it 5,000. The details then say both parts, not a used share that does not add up. */
    @Test fun whenMovementsFollowedTheBanksMessage_theDetailsSayWhatIsLeftToo() {
        val told = card.copy(snapshot = CreditCardBalanceSnapshot(money("4000"), null, null, null, Instant.EPOCH))
        show { Column {
            CreditCardDetailSummaryCard(told, ZoneId.of("Asia/Riyadh"), position = position.copy(available = 500_000, availableEstimated = true))
            CreditCardDetailSummaryCard(told, ZoneId.of("Asia/Riyadh"), position = position)
        } }
        // The second card agrees with the bank, so it has no such line.
        compose.onAllNodesWithText("متاح من", substring = true, useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("5,000", substring = true, useUnmergedTree = true).assertCountEquals(2)
    }

    /** Its own statement is in dollars: it stands on the face until what was paid into it since then covers it at the fixed rate. */
    @Test fun aSupplementaryCardsDollarStatementLeavesItsFaceOnlyWhenItIsPaid() {
        val dollars = CreditCardBalanceSnapshot(null, Money.of("80", Currency.USD), LocalDate.now().plusDays(5), Instant.EPOCH, Instant.EPOCH)
        val facility = CreditFacilityOverview(sab, card.copy(last4 = "0099"), emptyList(), null, spent, spent, null, null, Currency.SAR)
        val paid = listOf("0", "299.99", "300")
        show { Column { paid.forEachIndexed { index, amount -> Column(Modifier.testTag("paid-$index")) {
            CreditCardFace(card.copy(last4 = "000$index", snapshot = dollars, paymentsSinceStatement = money(amount)), facility)
        } } } }
        val asks = paid.indices.map { index -> compose.onAllNodes(hasAnyAncestor(hasTestTag("paid-$index")), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.any { "80" in it.text } }
        assertEquals(listOf(true, true, false), asks)
    }

    @Test fun aSupplementaryCardDoesNotRepeatTheSharedDue() {
        val second = card.copy(last4 = "0009")
        val facility = CreditFacilityOverview(sab, card, listOf(second), StatementDueSnapshot(money("700"), Instant.EPOCH, LocalDate.of(2026, 1, 20)), spent, spent, null, null, Currency.SAR)
        show { Column { CreditCardFace(card, facility); CreditCardFace(second, facility) } }
        compose.onAllNodesWithText("700", substring = true, useUnmergedTree = true).assertCountEquals(1)
    }

    /** Every text on the face, in order. The strip also composes each face once to measure it, so repeats are dropped. */
    private fun said(): List<String> = compose.onAllNodes(hasAnyAncestor(hasTestTag("credit-card-face")), useUnmergedTree = true)
        .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.distinct()

    private fun money(value: String) = Money.of(value, Currency.SAR)

    @Test fun aBankTileOpensItsOwnBank() {
        val opened = mutableListOf<String>()
        show { HomeCashCard(InventedHome.state(), { opened += "all" }, { opened += it }, {}, {}, {}) }
        compose.onAllNodesWithTag("home-bank-tile").onFirst().performClick()
        assertEquals(listOf(InventedHome.glance().banks.first().bank.id), opened)
    }

    /** Regression: «افتح الحسابات» under why a bank's balance is in doubt opened the accounts of every bank. */
    @Test fun theDoubtOfABankOpensThatBank() {
        val opened = mutableListOf<String>()
        val bank = Bank("BANK_ALRAJHI")
        val state = InventedHome.state()
        assertEquals("the only bank in doubt", listOf(bank.id), state.glance!!.banks.filter { it.doubts.isNotEmpty() }.map { it.bank.id })
        show { HomeCashCard(state, { opened += "all" }, { opened += it }, {}, {}, {}) }
        compose.onAllNodesWithTag("home-doubt-mark", useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("افتح الحسابات").onFirst().performClick()
        assertEquals(listOf(bank.id), opened)
    }

    @Test fun oneAccountOpensDirectly_severalAreListedAlone() {
        assertEquals("1002", openedAccount(accounts, sab.id, null)?.maskedNumber)
        assertNull(openedAccount(accounts, snb.id, null))
        assertNull(openedAccount(accounts, null, null))
        assertEquals("1008", openedAccount(accounts, snb.id, ownedAccountKey(accounts[2]))?.maskedNumber)
        show { AccountsSummaryScreen(InventedHome.state().copy(ownedAccounts = accounts), {}, {}, bankId = snb.id) }
        listOf("1006", "1008").forEach { compose.onAllNodesWithText(it, substring = true, useUnmergedTree = true).onFirst().assertExists() }
        compose.onAllNodesWithText("1002", substring = true, useUnmergedTree = true).assertCountEquals(0)
        picture("one-bank-accounts")
    }

    /** Before any effect has run: the list of cards used to be drawn first and swapped for the card a moment later. */
    @Test fun theTappedCardIsThereFromTheFirstFrame() {
        compose.mainClock.autoAdvance = false
        val facility = CreditFacilityOverview(sab, card, emptyList(), null, spent, spent, null, null, Currency.SAR)
        val state = InventedHome.state().copy(ownedCards = listOf(OwnedCardUi(sab, "0000")),
            creditFacilities = CreditFacilitiesOverview(listOf(facility), emptyList(), Currency.SAR))
        compose.setContent { MasroofTheme { CardsSummaryPages(state, CardOwnershipKey.of(card), null, true, {}, {}, {}, {}) } }
        compose.onAllNodesWithTag("credit-card-face", useUnmergedTree = true).assertCountEquals(1)
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val arabic = AppLocaleContext.wrap(LocalContext.current, "ar")
            CompositionLocalProvider(LocalContext provides arabic, LocalConfiguration provides arabic.resources.configuration,
                LocalSettingsBankNames provides InventedHome.names) { MasroofTheme(darkTheme = true) { MasroofScreenBackground { content() } } }
        }
        compose.waitForIdle()
    }

    private fun picture(name: String) = compose.runOnUiThread {
        val view = compose.activity.findViewById<android.view.View>(android.R.id.content)
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val folder = File("build/reports/tests/adaptive").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
