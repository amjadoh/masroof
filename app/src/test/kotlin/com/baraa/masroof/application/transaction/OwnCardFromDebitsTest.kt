package com.baraa.masroof.application.transaction

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.repository.RoomAccountRegistryRepository
import com.baraa.masroof.data.repository.RoomCardRegistryRepository
import com.baraa.masroof.data.repository.RoomRawSmsRepository
import com.baraa.masroof.data.room.MasroofDatabase
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.Confidence
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.MoneyDirection
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.PurchaseChannel
import com.baraa.masroof.parsing.model.CardSmsChannel
import com.baraa.masroof.parsing.model.ParsedEventDetails
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import com.baraa.masroof.sms.mapper.AndroidSmsMapper
import com.baraa.masroof.sms.model.ProviderSmsRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Whose a card is, from the account it debits. Every bank, number and amount is invented. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OwnCardFromDebitsTest {
    private val bank = Bank("BANK_TEST")
    private val card = CardReference(bank, "4545")
    private val account = AccountReference(bank, "1111")
    private lateinit var db: MasroofDatabase
    private lateinit var accounts: RoomAccountRegistryRepository
    private lateinit var cards: RoomCardRegistryRepository
    private lateinit var raws: RoomRawSmsRepository
    private val messages = mutableListOf<ParsedEventRecord>()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), MasroofDatabase::class.java).allowMainThreadQueries().build()
        accounts = RoomAccountRegistryRepository.from(db)
        cards = RoomCardRegistryRepository.from(db)
        raws = RoomRawSmsRepository(db.rawSmsDao())
    }

    @After fun tearDown() = db.close()

    @Test fun aStatedBalanceThatContinuesHisAccountProvesItAmongTwoAccounts() = runBlocking {
        val other = AccountReference(bank, "2222")
        accounts.setOwnership(account, OwnershipStatus.OWNED)
        accounts.setOwnership(other, OwnershipStatus.OWNED)
        message(0, MessageFamily.TRANSFER_IN, "100.00", left = "500.00", into = account)
        message(1, MessageFamily.TRANSFER_IN, "10.00", left = "900.00", into = other)
        message(2, MessageFamily.TRANSFER_OUT, "50.00", left = "450.00", from = account)
        message(3, MessageFamily.PURCHASE, "20.50", left = "429.50", with = card)
        assertEquals(listOf(card), claim())
        val entry = cards.get(card)!!
        assertEquals(OwnershipStatus.OWNED, entry.ownership)
        assertEquals("1111", entry.linkedAccountMaskedNumber)
    }

    @Test fun aBalanceOfItsOwnOrAMissingStepProvesNothing() = runBlocking {
        accounts.setOwnership(account, OwnershipStatus.OWNED)
        message(0, MessageFamily.TRANSFER_IN, "100.00", left = "500.00", into = account)
        message(1, MessageFamily.PURCHASE, "20.00", left = "300.00", with = card, channel = CardSmsChannel.DEBIT)
        assertTrue(claim().isEmpty())
        assertEquals(OwnershipStatus.UNKNOWN, cards.resolve(card))
    }

    @Test fun aLimitABillARepaymentOrATopUpMeansItsOwnMoney() = runBlocking {
        accounts.setOwnership(account, OwnershipStatus.OWNED)
        message(0, MessageFamily.PURCHASE, "20.00", with = card, channel = CardSmsChannel.DEBIT)
        for (own in listOf<() -> Unit>(
            { message(1, MessageFamily.CARD_TOP_UP, "90.00", with = card, from = account) },
            { message(1, MessageFamily.CARD_PAYMENT, "90.00", with = card, from = account) },
            { message(1, MessageFamily.PURCHASE, "90.00", with = card, channel = CardSmsChannel.CREDIT) },
        )) {
            own()
            assertTrue(claim().isEmpty())
            messages.removeAt(messages.lastIndex)
        }
        assertEquals(listOf(card), claim())
    }

    @Test fun aNamedDebitCardNeedsHisAccountToBeTheOnlyOneAndHisWordStands() = runBlocking {
        message(0, MessageFamily.PURCHASE, "20.00", with = card, channel = CardSmsChannel.DEBIT)
        assertTrue("no account of his", claim().isEmpty())
        accounts.setOwnership(account, OwnershipStatus.OWNED)
        accounts.setOwnership(AccountReference(bank, "2222"), OwnershipStatus.EXTERNAL)
        assertTrue("another person's account writes here too", claim().isEmpty())
        accounts.delete(AccountReference(bank, "2222"))
        cards.setOwnership(card, OwnershipStatus.EXTERNAL)
        assertTrue(claim().isEmpty())
        assertEquals(OwnershipStatus.EXTERNAL, cards.resolve(card))
        // Nothing but a purchase that does not say what kind of card it was.
        cards.setOwnership(card, OwnershipStatus.UNKNOWN)
        messages.clear()
        message(3, MessageFamily.PURCHASE, "20.00", with = card)
        assertTrue(claim().isEmpty())
    }

    private suspend fun claim(): List<CardReference> = OwnCardFromDebits(accounts, cards, raws).claim(messages) { byCard, byAccount ->
        messages.filter { if (byCard != null) it.event.cardRef == byCard else it.event.sourceAccountRef == byAccount || it.event.destinationAccountRef == byAccount }
    }

    private fun message(minute: Long, family: MessageFamily, amount: String, left: String? = null, from: AccountReference? = null, into: AccountReference? = null,
        with: CardReference? = null, channel: CardSmsChannel? = null) = runBlocking {
        val raw = AndroidSmsMapper.toRawSms(ProviderSmsRecord(null, "TestBank", "$minute $family $amount", Instant.parse("2026-05-10T09:00:00Z").plusSeconds(minute * 60)))
        raws.insertIfAbsent(raw)
        val incoming = family == MessageFamily.TRANSFER_IN
        with?.let { if (cards.get(it) == null) cards.observe(it, raw.id) }
        messages += ParsedEventRecord(ParsedEvent(id = "e-${raw.id}", rawSmsId = raw.id, bank = bank, messageFamily = family,
            direction = if (incoming) MoneyDirection.INCOMING else MoneyDirection.OUTGOING, amount = Money.of(amount, Currency.SAR),
            purchaseChannel = if (family == MessageFamily.PURCHASE) PurchaseChannel.UNKNOWN else null, sourceAccountRef = from, destinationAccountRef = into, cardRef = with,
            merchant = null, counterparty = null, occurredAt = null, bankNetworkType = null, confidence = Confidence(1.0), parseStatus = ParseStatus.SUCCESS),
            ParsedEventDetails(availableBalance = left?.let { Money.of(it, Currency.SAR) }, cardSmsChannel = channel))
        Unit
    }
}
