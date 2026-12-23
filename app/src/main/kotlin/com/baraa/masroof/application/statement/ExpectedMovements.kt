package com.baraa.masroof.application.statement

import com.baraa.masroof.data.statement.StatementJournalStore
import com.baraa.masroof.data.statement.StoredMovement
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs

/**
 * Bank charges that come every month and never send a message, learned from the owner's statements.
 *
 * The evidence is three months in a row: the same charge in the same words, the same amount, once a month, around the same day, each time
 * on a statement line no message told of. From then on the charge is written when its day has passed, marked as
 * expected. The next statement settles it: its real line takes the expected row's place, and a month without the line
 * takes the row away, and so does the charge's own message. A charge for something the owner did (a transfer, cash, a
 * late payment) is not a monthly one, however it fell. Without a new statement it stops after [AHEAD] months, so a charge that ended is not written for ever.
 */
class ExpectedMovements(
    private val journal: StatementJournalStore,
    private val transactions: FinancialTransactionRepository,
    private val covered: (String, Instant) -> Boolean,
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    data class Monthly(val sample: StoredMovement, val day: Int, val last: YearMonth)

    /**
     * Brings the expected rows to what the statements still prove: writes what is due, and takes off what no longer has
     * its evidence (a statement taken back) or came as itself (its message, or its line). Returns how many rows changed.
     */
    suspend fun run(): Int {
        val written = transactions.listAll().filter { it.categoryId == CATEGORY && it.id.startsWith(ID_PREFIX) }
        val monthly = monthly(journal.applied().flatMap { it.added })
        if (monthly.isEmpty() && written.isEmpty()) return 0
        val today = now().atZone(zone).toLocalDate()
        val due = linkedMapOf<String, FinancialTransaction>()
        for (charge in monthly) for (step in 1..AHEAD) {
            val month = charge.last.plusMonths(step.toLong())
            val date = month.atDay(minOf(charge.day, month.lengthOfMonth()))
            if (date.plusDays(SETTLING_DAYS) > today) break
            val at = date.atTime(LocalTime.NOON).atZone(zone).toInstant()
            val container = charge.sample.source ?: break
            if (covered(container, at) || alreadyThere(charge.sample, container, date)) continue
            val row = charge.sample.toDomain().copy(id = "$ID_PREFIX$container:${charge.sample.amount}:$month", occurredAt = at, merchant = EXPECTED_NAME, categoryId = CATEGORY)
            due[row.id] = row
        }
        var changed = 0
        for (row in written) if (row.id !in due && transactions.deleteWithoutSms(row.id)) changed++
        for (row in due.values) if (transactions.saveWithoutSms(row) is FinancialTransactionSaveResult.Saved) changed++
        return changed
    }

    private suspend fun alreadyThere(sample: StoredMovement, container: String, date: LocalDate): Boolean {
        val from = date.minusDays(NEAR_DAYS).atStartOfDay(zone).toInstant()
        val to = date.plusDays(NEAR_DAYS + 1).atStartOfDay(zone).toInstant()
        return transactions.listOccurredBetween(from, to).any { it.categoryId != CATEGORY && it.sourceContainerId == container && it.type.name == sample.type && it.amount == sample.toDomain().amount }
    }

    private fun monthly(rows: List<StoredMovement>): List<Monthly> = rows.filter { it.type in CHARGES && it.source != null && !it.merchant.isNullOrBlank() && !BY_CHANCE.containsMatchIn(StatementLineReading.fold(it.merchant)) }
        .groupBy { listOf(it.source, it.type, it.amount, it.currency, StatementLineReading.fold(it.merchant.orEmpty())) }.values.mapNotNull { same ->
            val dates = same.map { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.sorted()
            val byMonth = dates.groupBy(YearMonth::from)
            val last = byMonth.keys.max()
            val run = (0 until MONTHS).map { last.minusMonths(it.toLong()) }
            if (run.any { byMonth[it]?.size != 1 }) return@mapNotNull null
            val days = run.map { byMonth.getValue(it).single().dayOfMonth }
            // The first and the last days of a month are next to each other.
            if (days.any { a -> days.any { b -> abs(a - b).let { minOf(it, 31 - it) } > NEAR_DAYS } }) return@mapNotNull null
            Monthly(same.maxBy { it.at }, days.first(), last)
        }

    companion object {
        /** Marks a row as expected, not reported by the bank. */
        const val CATEGORY = "statement:expected"
        const val ID_PREFIX = "expected:"
        const val EXPECTED_NAME = "رسوم شهرية (متوقعة)"
        private const val MONTHS = 3
        private const val AHEAD = 3
        private const val NEAR_DAYS = 3L
        private const val SETTLING_DAYS = 2L
        private val BY_CHANCE = Regex("حوال|تحويل|transfer|swift|سحب|صراف|\\batm\\b|withdraw|تاخير|متاخر|\\blate\\b|penalt|غرام|سداد|شيك|cheque|check")
        private val CHARGES = setOf(FinancialTransactionType.FEE.name)
    }
}
