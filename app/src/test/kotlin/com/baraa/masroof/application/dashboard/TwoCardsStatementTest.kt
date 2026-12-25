package com.baraa.masroof.application.dashboard

import androidx.test.core.app.ApplicationProvider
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
import com.baraa.masroof.domain.period.FinancialPeriodPolicy
import com.baraa.masroof.parsing.model.CardSmsChannel
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.testsupport.DashboardLedgerWorld
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/**
 * Regression: with two cards the movements were read from the newest statement of either, so a payment into one card made
 * before the other's statement was never seen, and a paid statement was still asked for. From the stored messages to what
 * is asked for. Invented cards and figures; the day is 15 September and the period began on 27 August.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "ar")
class TwoCardsStatementTest {
    private val today = LocalDate.parse("2026-09-15")
    private val first = CardReference(Bank.BANK_ALJAZIRA, "7271")
    private val second = CardReference(Bank.BANK_ALJAZIRA, "3478")

    private fun money(value: String) = Money.of(value, Currency.SAR)

    /** The first card's statement of 3,000 is from 10 August and [paid] went into it on the 12th; the second's is from the 20th. */
    private fun overview(paid: String, due: String, boughtAfter: String? = null, check: (DashboardOverview, CreditFacilityOverview) -> Unit) = runBlocking {
        DashboardLedgerWorld(ApplicationProvider.getApplicationContext()).use { world ->
            suspend fun statement(id: String, card: CardReference, at: String, amount: String, payBy: String) {
                world.cards.setOwnership(card, OwnershipStatus.OWNED)
                world.cards.updateCardType(card, CardType.CREDIT)
                val issued = Instant.parse(at)
                world.rawRepo.insertIfAbsent(RawSms(id, "BankAlJazira", "invented statement $id", issued, null, "hash-$id"))
                world.parsedRepo.save(
                    ParsedEvent(id = "evt-$id", rawSmsId = id, bank = card.bank, messageFamily = MessageFamily.BALANCE_NOTICE, direction = null,
                        amount = null, purchaseChannel = null, sourceAccountRef = null, destinationAccountRef = null, cardRef = card, merchant = null, counterparty = null,
                        occurredAt = issued, bankNetworkType = null, confidence = Confidence(0.95), parseStatus = ParseStatus.SUCCESS),
                    ParsedEventDetails(cardSmsChannel = CardSmsChannel.STATEMENT, outstandingBalance = money(amount), paymentDueDate = LocalDate.parse(payBy)),
                )
            }
            suspend fun movement(id: String, type: FinancialTransactionType, amount: String, at: String) {
                val card = FinancialContainerIdFactory.cardId(first.bank, first.last4!!)
                val payment = type == FinancialTransactionType.CREDIT_CARD_PAYMENT
                world.rawRepo.insertIfAbsent(RawSms(id, "BankAlJazira", "invented movement $id", Instant.parse(at), null, "hash-$id"))
                world.ftRepo.save(FinancialTransaction(id = "tx-$id", type = type, amount = money(amount), occurredAt = Instant.parse(at),
                    sourceContainerId = card.takeUnless { payment }, destinationContainerId = card.takeIf { payment }, merchant = null, counterparty = null,
                    categoryId = null, linkedParsedEventIds = emptyList()), listOf(id))
            }
            statement("a", first, "2026-08-10T07:00:00Z", "3000", due)
            statement("b", second, "2026-08-20T07:00:00Z", "900", "2026-09-14")
            movement("paid", FinancialTransactionType.CREDIT_CARD_PAYMENT, paid, "2026-08-12T07:00:00Z")
            boughtAfter?.let { movement("bought", FinancialTransactionType.EXPENSE, it, "2026-09-10T07:00:00Z") }
            val overview = world.dashboardService().loadOverview(FinancialPeriodPolicy.periodContaining(today))
            check(overview, overview.creditFacilities.facilities.single { it.primaryLast4 == first.last4 })
        }
    }

    private fun same(expected: String, actual: BigDecimal?) =
        assertEquals("asked for $expected and got $actual", 0, actual?.compareTo(BigDecimal(expected)))

    @Test fun thePaymentBeforeTheOtherCardsStatementIsCounted() = overview(paid = "3000", due = "2026-09-20") { _, card ->
        same("3000", card.primary.paymentsSinceStatement.amount)
        same("0", card.currentOwed?.amount)
    }

    @Test fun aStatementPaidWholeAsksForNothingOnTheCard() = overview(paid = "3000", due = "2026-09-20") { _, card ->
        same("0", card.nextDueShown?.amount)
    }

    @Test fun ofAStatementPartlyPaidOnlyTheRestIsAskedForEverywhere() = overview(paid = "1000", due = "2026-09-20") { overview, card ->
        same("2000", card.nextDueShown?.amount)
        same("2000", MoneyAtAGlance.from(overview, today).upcoming.single { it.dueDate == LocalDate.parse("2026-09-20") }.amount.amount)
    }

    /** The statement is paid and past its date: what was bought since is due when the running statement closes, and nothing is late. */
    @Test fun whatWasBoughtAfterAPaidStatementIsNotLate() = overview(paid = "3000", due = "2026-09-04", boughtAfter = "700") { overview, card ->
        val closing = LocalDate.parse("2026-10-01")
        val companion = CompanionDue(SignedMoneyAmount(BigDecimal("700"), Currency.SAR), closing, closing)
        val due = overview.creditFacilities.withCompanionDues(mapOf(CardDueSource.key(card.primary) to companion), Instant.parse("2026-09-15T09:00:00Z"), today)
            .facilities.single { it.primaryLast4 == first.last4 }.nextDue!!
        same("700", due.amount.amount)
        assertEquals(closing, due.dueDate)
    }
}
