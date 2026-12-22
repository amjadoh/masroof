package com.baraa.masroof.application.export

import com.baraa.masroof.data.room.entity.CommitmentEntity
import com.baraa.masroof.data.room.entity.FinancialTransactionEntity
import com.baraa.masroof.data.room.entity.ParsedEventEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The optional export: only allowed fields leave the app. Synthetic data only. */
class FinanceExportTest {
    private val now = Instant.parse("2026-12-21T10:00:00Z")

    private fun tx(id: String, type: String = "EXPENSE", amount: String = "23.50", merchant: String? = "Coffee Shop",
                   source: String? = "card:sab:4321", counterparty: String? = null, currency: String = "SAR") =
        FinancialTransactionEntity(id = id, type = type, amountDecimal = amount, amountCurrency = currency,
            occurredAtEpochMillis = Instant.parse("2026-12-10T09:30:00Z").toEpochMilli(), sourceContainerId = source,
            destinationContainerId = null, merchant = merchant, counterparty = counterparty, categoryId = "opaque-category-id")

    private fun fact(id: String, at: String, available: String?, card: String? = null, account: String? = null, currency: String = "SAR") =
        ParsedEventEntity(id = id, rawSmsId = "raw-$id", bankId = "SNB", messageFamily = "PURCHASE", direction = null,
            amountDecimal = "10", amountCurrency = "SAR", purchaseChannel = null, sourceAccountBankId = account?.let { "SNB" },
            sourceAccountMaskedNumber = account, destinationAccountBankId = null, destinationAccountMaskedNumber = "SA0380000000608010167519",
            cardBankId = card?.let { "SAB" }, cardLast4 = card, merchant = null, counterparty = "Person Name",
            occurredAtEpochMillis = Instant.parse(at).toEpochMilli(), bankNetworkType = null, confidenceScore = 1.0, confidenceReasons = "",
            parseStatus = "PARSED", transactionReference = "REF123456789", availableBalanceDecimal = available, availableBalanceCurrency = currency,
            outstandingBalanceDecimal = null, outstandingBalanceCurrency = null, biller = null, billerCode = null, occurredAtLocal = null,
            cardSmsChannel = null, paymentDueDate = null, exchangeRate = null, internationalFeeDecimal = null, internationalFeeCurrency = null,
            labeledForeignAmountDecimal = null, labeledForeignAmountCurrency = null, loanType = null, debitSourceAccountLast4 = null,
            salaryIncomeWording = null)

    private val forbidden = Regex("(?i)\"(body|sms|text|otp|iban|pan|card_number|account_number|counterparty|reference)\"")

    @Test fun transactionsCarryHalalasLast4AndCleanMerchantsOnly() {
        val t = FinanceExport.transaction(tx("t1"))!!
        assertEquals(2350L, t["amount"]!!.jsonPrimitive.long)
        assertEquals("purchase", t["kind"]!!.jsonPrimitive.content)
        assertEquals("4321", t["last4"]!!.jsonPrimitive.content)
        assertEquals("2026-12-10T09:30:00Z", t["at"]!!.jsonPrimitive.content)
        assertTrue(Regex("[0-9a-f]{32}").matches(t["uid"]!!.jsonPrimitive.content))
        assertEquals("null", t["category"].toString())       // opaque internal ids never leave
        val transfer = FinanceExport.transaction(tx("t2", "EXTERNAL_TRANSFER_OUT", "-1500", "TRF SA0380000000608010167519",
            source = "account:SNB:1111123456789", counterparty = "Ahmed 0551234567"))!!
        assertEquals(150000L, transfer["amount"]!!.jsonPrimitive.long)
        assertEquals("SNB ••6789", transfer["account"]!!.jsonPrimitive.content)
        assertFalse(transfer.toString().contains("1111123456789"))
        assertFalse(transfer.toString().contains("Ahmed"))
        assertFalse(Regex("\\d{7}").containsMatchIn(transfer["merchant"]!!.jsonPrimitive.content))
        assertNull(FinanceExport.transaction(tx("t3", amount = "abc")))
        assertNull(FinanceExport.clean("رمز التحقق 4455", 80))
    }

    @Test fun balancesKeepTheLatestPerCardAndAccount() {
        val b = FinanceExport.balances(listOf(
            fact("1", "2026-12-01T10:00:00Z", "100.00", card = "4321"),
            fact("2", "2026-12-05T10:00:00Z", "80.25", card = "4321"),
            fact("3", "2026-12-04T10:00:00Z", "5000", account = "****1111"),
            fact("4", "2026-12-06T10:00:00Z", "99", account = "****1111", currency = "USD"),
            fact("5", "2026-12-06T10:00:00Z", null, card = "9999")))
        assertEquals(listOf("card:SAB:4321", "account:SNB:1111"), b.map { it["key"]!!.jsonPrimitive.content })
        assertEquals(8025L, b[0]["available"]!!.jsonPrimitive.long)
        assertEquals(500000L, b[1]["available"]!!.jsonPrimitive.long)     // the newer USD one is not a SAR balance
        assertEquals("1111", b[1]["last4"]!!.jsonPrimitive.content)
    }

    @Test fun batchesAreSmallAndTheFirstCarriesTheCompleteLists() {
        val txs = (1..850).map { tx("t$it") }
        val commitments = listOf(CommitmentEntity("c1", "إيجار", "3000.00", "SAR", "2026-12-01", "MONTHLY", "2027-01-01", true,
            sourceTransactionId = "t1", createdAtEpochMillis = 0, updatedAtEpochMillis = 0))
        val batches = FinanceExport.batches(txs, listOf(fact("1", "2026-12-01T10:00:00Z", "1.00", card = "4321")), commitments, now)
        assertEquals(3, batches.size)
        val first = Json.parseToJsonElement(batches[0]).jsonObject
        assertEquals(1L, first["v"]!!.jsonPrimitive.long)
        assertEquals(FinanceExport.BATCH, first["transactions"]!!.jsonArray.size)
        assertEquals(300000L, (first["commitments"]!!.jsonArray[0] as JsonObject)["amount"]!!.jsonPrimitive.long)
        assertFalse(Json.parseToJsonElement(batches[1]).jsonObject.containsKey("balances"))
        batches.forEach { body ->
            assertFalse(body, forbidden.containsMatchIn(body))
            assertFalse(body.contains("SA0380000000608010167519") || body.contains("Person Name") || body.contains("REF123456789"))
        }
        assertEquals(1, FinanceExport.batches(emptyList(), emptyList(), emptyList(), now).size)
    }

    @Test fun whatIsLeftOfALoanIsListedAsALoanNeverAsAnAccountBalance() {
        // The installment message names the account it was taken from and says what is left of the loan.
        val installment = fact("i1", "2026-12-07T10:00:00Z", "4000.00", account = "****1111")
            .copy(messageFamily = "FINANCING_INSTALLMENT", loanType = "PERSONAL", outstandingBalanceDecimal = "52000.00", outstandingBalanceCurrency = "SAR")
        val onlyLoan = fact("i2", "2026-12-08T10:00:00Z", null, account = "****2222")
            .copy(messageFamily = "FINANCING_INSTALLMENT", loanType = "PERSONAL", outstandingBalanceDecimal = "52000.00", outstandingBalanceCurrency = "SAR")
        val balances = FinanceExport.balances(listOf(installment, onlyLoan))
        val account = balances.single()
        assertEquals("account:SNB:1111", account["key"]!!.jsonPrimitive.content)
        assertEquals(400000L, account["available"]!!.jsonPrimitive.long)
        assertEquals("null", account["outstanding"].toString())

        val loan = FinanceExport.loan(FinanceExport.Loan("BANK_TEST", "PERSONAL", "Test loan", 5200000L, 150000L, Instant.parse("2026-12-07T10:00:00Z")))
        assertEquals("loan:BANK_TEST:PERSONAL", loan["key"]!!.jsonPrimitive.content)
        assertEquals(5200000L, loan["outstanding"]!!.jsonPrimitive.long)
        assertEquals(150000L, loan["installment"]!!.jsonPrimitive.long)
    }

    @Test fun aCardCarriesItsLimitAndWhatIsDueAndWhen() {
        val cards = listOf(FinanceExport.Card("SAB", "4321", 1500000L, 230050L, java.time.LocalDate.parse("2026-12-25")),
            // Known from its setup only: no balance message yet.
            FinanceExport.Card("SAB", "7777", 500000L, null, null),
            FinanceExport.Card("SAB", "8888", null, null, null))
        val b = FinanceExport.balances(listOf(fact("1", "2026-12-05T10:00:00Z", "80.25", card = "4321")), cards = cards, now = now)
        assertEquals(listOf("card:SAB:4321", "card:SAB:7777"), b.map { it["key"]!!.jsonPrimitive.content })
        assertEquals(1500000L, b[0]["limit"]!!.jsonPrimitive.long)
        assertEquals(230050L, b[0]["due"]!!.jsonPrimitive.long)
        assertEquals("2026-12-25", b[0]["due_date"]!!.jsonPrimitive.content)
        assertEquals(8025L, b[0]["available"]!!.jsonPrimitive.long)
        assertEquals(500000L, b[1]["limit"]!!.jsonPrimitive.long)
        assertEquals("null", b[1]["available"].toString())
        assertEquals("2026-12-21T10:00:00Z", b[1]["at"]!!.jsonPrimitive.content)
    }

    @Test fun whenTheDashboardFailsNothingSaysThereAreNoLoansOrLimits() {
        val failed = kotlinx.coroutines.runBlocking { FinanceSync.workedOut { error("dashboard") } }
        assertNull(failed)
        val body = Json.parseToJsonElement(FinanceExport.batches(listOf(tx("t1")), listOf(fact("1", "2026-12-05T10:00:00Z", "80.25", card = "4321")),
            emptyList(), now, extras = failed).single()).jsonObject
        assertFalse(body.containsKey("loans"))
        assertFalse(body.containsKey("installments"))
        val card = body["balances"]!!.jsonArray.single().jsonObject
        assertEquals(8025L, card["available"]!!.jsonPrimitive.long)
        for (field in listOf("limit", "due", "due_date")) assertFalse(field, card.containsKey(field))
        // Worked out and empty is a fact, and is sent as one.
        val none = Json.parseToJsonElement(FinanceExport.batches(emptyList(), emptyList(), emptyList(), now).single()).jsonObject
        assertEquals(0, none["loans"]!!.jsonArray.size)
        assertEquals(0, none["installments"]!!.jsonArray.size)
    }

    @Test fun onlyAStatementsFigureIsSentAsDue() {
        fun money(value: String) = com.baraa.masroof.core.money.Money.of(value, com.baraa.masroof.core.money.Currency.SAR)
        val payBy = java.time.LocalDate.parse("2026-12-25")
        fun glance(confirmed: Boolean) = com.baraa.masroof.application.dashboard.CardGlance(bank = com.baraa.masroof.domain.model.Bank("BANK_TEST"), last4 = "4321",
            cycleSpending = com.baraa.masroof.application.dashboard.SignedMoneyAmount.difference(money("9"), money("5")), owedNow = null, dueAmount = money("2300.50"), dueDate = null, dueConfirmed = confirmed)
        assertEquals(230050L, FinanceExportExtras.card(glance(true), 1500000L, payBy).due)
        val estimate = FinanceExportExtras.card(glance(false), 1500000L, payBy)
        assertNull(estimate.due)
        assertEquals(1500000L, estimate.limit)
        assertEquals(payBy, estimate.dueDate)
    }

    @Test fun theFirstBatchCarriesLoansAndInstallmentsWithTheirNumberAndWhatIsLeft() {
        val extras = FinanceExport.Extras(
            loans = listOf(FinanceExport.Loan("BANK_TEST", "PERSONAL", "Test loan", 5200000L, 150000L, null)),
            installments = listOf(
                FinanceExport.Installment("schedule:manual:x#2", "schedule", "Test Financing", 85000L, java.time.LocalDate.parse("2026-12-28"), 2, 4, 255000L, false),
                FinanceExport.Installment("loan:BANK_TEST:PERSONAL", "loan", "Test loan", 150000L, java.time.LocalDate.parse("2027-01-01"), null, null, null, true)))
        val batches = FinanceExport.batches((1..450).map { tx("t$it") }, emptyList(), emptyList(), now, extras = extras)
        val first = Json.parseToJsonElement(batches[0]).jsonObject
        assertEquals(1, first["loans"]!!.jsonArray.size)
        val row = first["installments"]!!.jsonArray[0] as JsonObject
        assertEquals("schedule", row["source"]!!.jsonPrimitive.content)
        assertEquals(85000L, row["amount"]!!.jsonPrimitive.long)
        assertEquals("2026-12-28", row["due"]!!.jsonPrimitive.content)
        assertEquals(2L, row["number"]!!.jsonPrimitive.long)
        assertEquals(4L, row["count"]!!.jsonPrimitive.long)
        assertEquals(255000L, row["remaining"]!!.jsonPrimitive.long)
        assertFalse(row["paid"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(Regex("[0-9a-f]{32}").matches(row["uid"]!!.jsonPrimitive.content))
        assertFalse(batches[0].contains("manual:x"))            // internal ids leave as one-way hashes only
        assertFalse(Json.parseToJsonElement(batches[1]).jsonObject.containsKey("installments"))
        batches.forEach { assertFalse(it, forbidden.containsMatchIn(it)) }
    }
}
