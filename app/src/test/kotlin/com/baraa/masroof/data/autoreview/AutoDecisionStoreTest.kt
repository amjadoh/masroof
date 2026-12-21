package com.baraa.masroof.data.autoreview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AutoDecisionStoreTest {
    private fun record(id: String, review: String?, undone: Long? = null) = AutoDecisionRecord(
        id = id, kind = AutoDecisionRecord.KIND_MESSAGE_QUIETED, atEpochMillis = 1L, bankId = "BANK_TEST",
        reason = "NO_AMOUNT", reviewId = review, rawSmsId = review?.removePrefix("review:"), undoneAtEpochMillis = undone)

    @Test fun survivesReopenAndOnlyActiveRecordsAreQuiet() {
        val file = Files.createTempDirectory("auto-review").resolve("decisions.json").toFile()
        AutoDecisionStore(file).update { it.copy(records = listOf(record("a", "review:1"), record("b", "review:2", undone = 5L)),
            blockedPatterns = setOf("BANK_TEST|p1")) }
        val reopened = AutoDecisionStore(file)
        assertEquals(setOf("review:1"), reopened.quietReviewIds())
        assertEquals(setOf("BANK_TEST|p1"), reopened.load().blockedPatterns)
        assertTrue(file.readText().none { it in '\u0600'..'\u06ff' })
    }

    @Test fun damagedFileStartsEmptyAndLogIsBounded() {
        val file = Files.createTempDirectory("auto-review").resolve("decisions.json").toFile()
        file.writeText("{not json")
        val store = AutoDecisionStore(file)
        assertTrue(store.load().records.isEmpty())
        store.update { log -> log.copy(records = (1..AutoDecisionStore.MAX_RECORDS + 5).map { record("r$it", "review:$it") }) }
        assertEquals(AutoDecisionStore.MAX_RECORDS, AutoDecisionStore(file).load().records.size)
        assertEquals("r6", AutoDecisionStore(file).load().records.first().id)
    }
}
