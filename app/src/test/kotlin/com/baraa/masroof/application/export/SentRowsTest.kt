package com.baraa.masroof.application.export

import com.baraa.masroof.data.room.entity.FinancialTransactionEntity
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A movement that is gone here is taken back where it was sent. Values are invented. */
class SentRowsTest {
    @Test fun whatWasSentAndIsGoneIsSentOnceMoreAsTakenBack() {
        val file = File.createTempFile("sent", ".json").apply { delete() }
        val rows = SentRows(file)
        assertTrue(rows.load().isEmpty())
        val row = requireNotNull(FinanceExport.transaction(entity("one", "12.50")))
        rows.save(mapOf(SentRows.uid(row) to SentRows.remember(row)))
        val (uid, kept) = rows.load().entries.single()
        val body = FinanceExport.batches(listOf(entity("two", "3.00")), emptyList(), emptyList(), Instant.EPOCH, gone = listOfNotNull(SentRows.voided(uid, kept))).single()
        val sent = Json.parseToJsonElement(body).jsonObject.getValue("transactions").jsonArray.map { it.jsonObject }
        assertEquals(listOf("true", "false"), sent.map { it.getValue("voided").jsonPrimitive.content })
        assertEquals(row.keys, sent.first().keys)
        assertEquals("1250", sent.first().getValue("amount").jsonPrimitive.content)
        assertEquals(FinanceExport.uid("one"), sent.first().getValue("uid").jsonPrimitive.content)
        assertNull(SentRows.voided(uid, "broken"))
        file.delete()
    }

    private fun entity(id: String, amount: String) = FinancialTransactionEntity(id = id, type = "EXPENSE", amountDecimal = amount, amountCurrency = "SAR",
        occurredAtEpochMillis = 1_760_000_000_000, sourceContainerId = null, destinationContainerId = null, merchant = "Test Shop", counterparty = null, categoryId = null)
}
