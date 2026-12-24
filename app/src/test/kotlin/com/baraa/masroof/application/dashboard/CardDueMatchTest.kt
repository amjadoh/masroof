package com.baraa.masroof.application.dashboard

import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.application.credit.CardDueReminders
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.period.FinancialPeriod
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.parsing.model.CardSmsChannel
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.testsupport.CardDueCases
import com.baraa.masroof.testsupport.CardDueCases.Companion.money
import com.baraa.masroof.testsupport.CardDueCases.Companion.text
import com.baraa.masroof.testsupport.DashboardLedgerWorld
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Regression: the bank's own date was replaced by a later one, and a statement that passed its date was joined to the
 * next one. Whatever the state of the card, every place says the same amount on the same day. Invented figures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ar")
class CardDueMatchTest {
    private val cases = CardDueCases(LocalDate.parse("2026-11-20"))

    private fun rows(cards: CreditFacilitiesOverview, from: LocalDate, until: LocalDate) = CommitmentsOverviewBuilder.build(
        salaryPeriod = FinancialPeriod(from, until), commitments = emptyList(), creditFacilities = cards,
        loansOverview = LoansOverview(emptyList(), null, Currency.SAR), transactions = emptyList(), primaryCurrency = Currency.SAR,
        sarEquivalents = emptyMap(), zoneId = ZoneId.of("Asia/Riyadh")).rows

    /** Everything «مواعيد السداد» lists for the card, whichever month it is in. */
    private fun dues(cards: CreditFacilitiesOverview) =
        CommitmentDues.unique(rows(cards, cases.today.minusDays(40), cases.today.plusDays(40)), cases.today)

    private fun everyCase(said: (CardDueCases.Case) -> String) = cases.all.joinToString("\n") { "${it.name}: ${said(it)}" }

    @Test fun theDuesOfTheHomeAreTheBanksAmountsOnTheBanksDays() =
        assertEquals(everyCase { text(it.parts) }, everyCase { text(dues(it.cards).map { due -> due.dueDate to due.amount }) })

    @Test fun theFaceSaysTheFirstOfThemAndTheDayBesideItIsItsOwn() =
        assertEquals(everyCase { text(it.parts.take(1)) }, everyCase { case ->
            val shown = case.card.nextDueShown?.takeIf { it.amount.signum() > 0 }
            text(listOfNotNull(shown?.let { case.card.nextDue?.dueDate to Money.of(it.amount, it.currency) }))
        })

    @Test fun theCardInTheMoneySummarySaysTheSame() =
        assertEquals(everyCase { text(it.parts.take(1)) }, everyCase { case ->
            text(listOfNotNull(MoneyAtAGlance.cards(case.cards).single().takeIf { it.dueAmount?.amount?.signum() == 1 }?.let { it.dueDate to it.dueAmount!! }))
        })

    /** Regression: a card with no saved limit was never reminded about, though its statement says the amount and the day. */
    @Test fun theReminderAsksForTheSameAmountsOnTheSameDays() =
        assertEquals(everyCase { case -> text(case.parts.filterNot { (day, _) -> day.isBefore(cases.today) }) }, everyCase { case ->
            // Every morning of the coming weeks: a payment is asked for on its own day and at no other.
            text((0L..40L).flatMap { ahead -> cases.today.plusDays(ahead).let { morning -> CardDueReminders.due(case.cards.facilities, morning).filter { it.payBy == morning } } }
                .map { it.payBy to Money.of(it.amount, Currency.SAR) })
        })

    @Test fun thePartsAddUpToEverythingOwedAndNothingIsCountedTwice() {
        for (case in cases.all.filter { it.card.companionDue != null }) {
            assertEquals(case.name, 0, case.owed.max(java.math.BigDecimal.ZERO).compareTo(dues(case.cards).sumOf { it.amount.amount }))
            assertEquals(case.name, 0, case.owed.compareTo(case.card.currentOwed!!.amount))
        }
        assertEquals("a card in credit still says how much", "-50", cases.all.single { it.name == "a credit" }.card.nextDueShown?.amount?.toPlainString())
    }

    @Test fun aStatementPastItsDateIsLateOnItsOwnDayAndWhatCameAfterItIsNot() {
        val late = dues(cases.all.single { it.name == "statement past its date, and purchases after it" }.cards)
        assertEquals(listOf(DueState.OVERDUE, DueState.UPCOMING), late.map { it.state })
        assertEquals(listOf(DueCertainty.CONFIRMED, DueCertainty.EXPECTED), late.map { it.certainty })
    }

    /** The bank issued a newer statement by then, or the card is closed: an old date must not stay late for ever. */
    @Test fun aStatementMoreThanAMonthPastItsDateIsNoLongerAsked() {
        val old = cases.today.minusDays(32)
        assertEquals("900 is what the card owes now, by its own date", "900.00 on ${cases.companionDate}",
            text(dues(cases.cards("700", dated = old, owed = "900")).map { it.dueDate to it.amount }))
        val unknown = cases.cards("700", dated = old, owed = null)
        assertEquals("nothing", text(dues(unknown).map { it.dueDate to it.amount }))
        assertNull(unknown.facilities.single().nextDueShown)
        assertNull("the total of the cards does not guess it either", unknown.totalFacilityDue)
        assertEquals("nothing left of it is not unknown", 0, cases.cards("700", dated = old, paidSince = "700", owed = null).totalFacilityDue?.amount?.signum())
    }

    @Test fun theTotalOfTheCardsAddsWhatEachOneAsksForNext() {
        val partly = cases.all.single { it.name == "statement partly paid, and purchases after it" }.cards.facilities
        val paid = cases.all.single { it.name == "statement paid whole, and purchases after it" }.cards.facilities.map { it.copy(primary = it.primary.copy(last4 = "8765")) }
        assertEquals(money("600"), CreditFacilitiesOverview(partly + paid, emptyList(), Currency.SAR).totalFacilityDue)
    }

    /** Its month ended while it was still unpaid, so it stood in no month at all and the late day was lost. */
    @Test fun aLateStatementOfAMonthThatEndedIsStillOwedOnItsOldDate() = runBlocking {
        DashboardLedgerWorld(ApplicationProvider.getApplicationContext()).use { world ->
            val today = LocalDate.parse("2026-09-15")
            val due = LocalDate.parse("2026-08-20")
            val card = CardReference(Bank.BANK_ALJAZIRA, "7271")
            world.cards.setOwnership(card, OwnershipStatus.OWNED)
            world.cards.updateCardType(card, CardType.CREDIT)
            val issued = Instant.parse("2026-07-27T07:00:00Z")
            world.rawRepo.insertIfAbsent(RawSms("late-1", "BankAlJazira", "invented statement", issued, null, "late-hash-1"))
            world.parsedRepo.save(
                ParsedEvent(id = "evt-late-1", rawSmsId = "late-1", bank = Bank.BANK_ALJAZIRA, messageFamily = MessageFamily.BALANCE_NOTICE, direction = null,
                    amount = null, purchaseChannel = null, sourceAccountRef = null, destinationAccountRef = null, cardRef = card, merchant = null, counterparty = null,
                    occurredAt = issued, bankNetworkType = null, confidence = Confidence(0.95), parseStatus = ParseStatus.SUCCESS),
                ParsedEventDetails(cardSmsChannel = CardSmsChannel.STATEMENT, outstandingBalance = money("640"), paymentDueDate = due),
            )
            val period = FinancialPeriodPolicy.periodContaining(today)
            suspend fun owed() = MoneyAtAGlance.from(world.dashboardService().loadOverview(period), today).upcoming

            assertEquals("640.00 on $due", text(owed().map { it.dueDate to it.amount }))
            assertEquals(DueState.OVERDUE, owed().single().state)

            val paidAt = Instant.parse("2026-09-14T07:00:00Z")
            world.rawRepo.insertIfAbsent(RawSms("late-2", "BankAlJazira", "invented payment", paidAt, null, "late-hash-2"))
            world.ftRepo.save(FinancialTransaction(id = "tx-late-2", type = FinancialTransactionType.CREDIT_CARD_PAYMENT, amount = money("640"), occurredAt = paidAt,
                sourceContainerId = null, destinationContainerId = FinancialContainerIdFactory.cardId(card.bank, card.last4!!), merchant = null, counterparty = null,
                categoryId = null, linkedParsedEventIds = emptyList()), listOf("late-2"))
            assertEquals("paid, so it asks for nothing", "nothing", text(owed().map { it.dueDate to it.amount }))
        }
    }
}
