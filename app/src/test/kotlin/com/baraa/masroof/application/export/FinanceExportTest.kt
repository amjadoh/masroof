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
            source = "account:SNB:0100123456789", counterparty = "Ahmed 0551234567"))!!
        assertEquals(150000L, transfer["amount"]!!.jsonPrimitive.long)
        assertEquals("SNB ••6789", transfer["account"]!!.jsonPrimitive.content)
        assertFalse(transfer.toString().contains("0100123456789"))
        assertFalse(transfer.toString().contains("Ahmed"))
        assertFalse(Regex("\\d{7}").containsMatchIn(transfer["merchant"]!!.jsonPrimitive.content))
        assertNull(FinanceExport.transaction(tx("t3", amount = "abc")))
        assertNull(FinanceExport.clean("رمز التحقق 4455", 80))
    }

    @Test fun balancesKeepTheLatestPerCardAndAccount() {
        val b = FinanceExport.balances(listOf(
            fact("1", "2026-12-01T10:00:00Z", "100.00", card = "4321"),
            fact("2", "2026-12-05T10:00:00Z", "80.25", card = "4321"),
            fact("3", "2026-12-04T10:00:00Z", "5000", account = "****0100"),
            fact("4", "2026-12-06T10:00:00Z", "99", account = "****0100", currency = "USD"),
            fact("5", "2026-12-06T10:00:00Z", null, card = "9999")))
        assertEquals(listOf("card:SAB:4321", "account:SNB:0100"), b.map { it["key"]!!.jsonPrimitive.content })
        assertEquals(8025L, b[0]["available"]!!.jsonPrimitive.long)
        assertEquals(500000L, b[1]["available"]!!.jsonPrimitive.long)     // the newer USD one is not a SAR balance
        assertEquals("0100", b[1]["last4"]!!.jsonPrimitive.content)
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
}
