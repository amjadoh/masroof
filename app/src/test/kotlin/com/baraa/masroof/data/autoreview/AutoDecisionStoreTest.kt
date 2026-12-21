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
        // History beyond the limit is trimmed oldest first, but a set-aside that still hides a message never is.
        val settled = (1..AutoDecisionStore.MAX_RECORDS).map { record("s$it", "review:s$it", undone = 9L) }
        store.update { log -> log.copy(records = listOf(record("active", "review:a")) + settled + record("new", "review:n", undone = 9L)) }
        val kept = AutoDecisionStore(file).load().records
        assertEquals(AutoDecisionStore.MAX_RECORDS, kept.size)
        assertEquals("active", kept.first().id)
        assertEquals("s3", kept[1].id)
        assertEquals(setOf("review:a"), AutoDecisionStore(file).quietReviewIds())
    }
}
