package com.baraa.masroof.application.maintenance

import com.baraa.masroof.application.ingestion.SmsIngestionResult
import com.baraa.masroof.application.transaction.ReconciliationCompletionPolicy
import com.baraa.masroof.application.transaction.ReconciliationIncompleteException
import com.baraa.masroof.application.transaction.ReconciliationReport
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.ProcessingRetryMode
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.ProcessingRetryRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.domain.rules.CardLimitProof
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import kotlinx.coroutines.CancellationException
import java.time.ZoneId

/** [reread] messages were read again, [rebuilt] movements were made again, and [kept] messages stayed as the owner left them. */
data class HistoryCorrectionResult(val reread: Int, val rebuilt: Int, val kept: Int,
    /** How long the ledger was held for writing: nothing else can store anything in that time. */
    val heldMillis: Long = 0)

/**
 * Once after an update whose reading or posting rules changed: movements an older version posted by itself are made
 * again from the same messages, so the ledger is what a new install would build from them.
 *
 * What the owner decided stays exactly as he left it: a message he resolved, ignored or corrected, every movement such
 * a message belongs to, and every movement with no message behind it (a line he added from a statement). His accounts,
 * cards and bank set-ups are used, never changed. A commitment he made from a movement follows it to its new row.
 *
 * Nothing is lost when it is stopped: messages are read again while the old movements still stand, and the old ones
 * are replaced in one database transaction, all or nothing. The caller marks it done only after [run] returns, so a
 * stopped pass starts over, and doing it twice gives the same ledger.
 */
class HistoryCorrection(
    private val rawMessages: RawSmsRepository,
    private val parsed: ParsedEventRepository,
    private val reviews: ReviewRepository,
    private val corrections: UserCorrectionRepository,
    private val transactions: FinancialTransactionRepository,
    private val commitments: CommitmentRepository,
    private val retries: ProcessingRetryRepository,
    /** Brings the installed built-in rules to what the app ships. */
    private val upgradeRules: suspend () -> Unit,
    private val readAgain: suspend (RawSms) -> SmsIngestionResult,
    private val discoverOwnership: suspend () -> Unit,
    private val reconcileAll: suspend () -> ReconciliationReport,
    private val updateReviews: suspend (ReconciliationReport) -> Unit,
    private val inTransaction: suspend (suspend () -> Unit) -> Unit,
    /** Messages whose movement the bank's own statement corrected: they stay as the statement says. */
    private val heldByStatement: () -> Set<String> = { emptySet() },
) {
    suspend fun run(): HistoryCorrectionResult {
        upgradeRules()
        val decided = decidedMessages()
        val reread = mutableListOf<String>()
        for (ids in rawMessages.listIdsByReceivedAt().filter { it !in decided }.chunked(READ_TOGETHER)) {
            kotlinx.coroutines.yield()
            val stored = rawMessages.getByIds(ids).associateBy { it.id }
            reread += readTogether(ids.mapNotNull(stored::get))
        }
        discoverOwnership()
        val leftAsPosted = hashSetOf<String>()
        while (true) {
            var made: Rebuilt? = null
            val started = System.nanoTime()
            try {
                inTransaction { made = rebuild(leftAsPosted) }
            } catch (stopped: PostedMessagesFailed) {
                // Their movements stay as they were, and the rest is made again without them.
                if (!leftAsPosted.addAll(stopped.rawSmsIds)) throw stopped
                continue
            }
            val rebuilt = checkNotNull(made)
            val heldMillis = (System.nanoTime() - started) / 1_000_000
            // A write that failed inside the transaction undoes all of it without a word: then every movement it changed is
            // back as it was and none it made is there. One that a message or the owner touched right after is no such sign.
            val nothingToStore = rebuilt.changed.isEmpty() && rebuilt.made.isEmpty()
            check(nothingToStore || rebuilt.changed.any { transactions.getById(it.id) != it } || rebuilt.made.any { transactions.getById(it) != null }) {
                "The corrected movements were not stored"
            }
            val open = retries.listRetryableRawSmsIds(ProcessingRetryMode.HISTORICAL_BATCH).toSet()
            retries.clear(reread.filter { it in open && it !in rebuilt.failed })
            return HistoryCorrectionResult(reread.size, rebuilt.count, decided.size, heldMillis)
        }
    }

    /**
     * Reads [messages] again in one write: thousands of writes of their own, each telling every open screen and the
     * analysis that the ledger changed, took a phone most of its time. One that fails would silently undo the others with
     * it, so then each is read by itself. One that cannot be read now keeps its earlier reading, and its movement with it.
     */
    private suspend fun readTogether(messages: List<RawSms>): List<String> {
        val whole = try {
            var results = emptyList<SmsIngestionResult>()
            inTransaction { results = messages.map { readAgain(it) } }
            results.none { it is SmsIngestionResult.Failed }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        return if (whole) messages.map { it.id } else messages.filter { readAgain(it) !is SmsIngestionResult.Failed }.map { it.id }
    }

    /** [failed] messages were not posted and wait for their retry; [changed] is every movement it changed, as it was before, and [made] the ids of those it made. */
    private class Rebuilt(val count: Int, val failed: Set<String>, val changed: List<FinancialTransaction>, val made: Set<String>)

    private class PostedMessagesFailed(val rawSmsIds: Set<String>) : Exception("Posted messages could not be made again")

    /** Messages the owner spoke about, with every message that shares a movement with one of them. */
    private suspend fun decidedMessages(): Set<String> {
        val own = reviews.listAll().filter { it.resolutionKind != null && it.resolutionKind != ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED }
            .mapTo(hashSetOf()) { it.rawSmsId }
        rawMessages.listIdsByReceivedAt().chunked(BATCH).forEach { ids -> corrections.listForRawSmsIds(ids).mapTo(own) { it.targetRawSmsId } }
        own += heldByStatement()
        val shared = own.chunked(BATCH).flatMapTo(hashSetOf()) { transactions.listTransactionIdsForRawSmsIds(it) }
        return own + shared.chunked(BATCH).flatMap { transactions.listRawSmsIdsForTransactions(it) }
    }

    private suspend fun rebuild(leftAsPosted: Set<String>): Rebuilt {
        // Read here again: a decision made while messages were being read counts.
        val decided = decidedMessages()
        val before = linkedMapOf<String, FinancialTransaction>()
        val stood = transactions.listAll()
        for (transaction in stood) {
            // A repayment proven from its code alone has its own proof, taken off by its own rule.
            if (transaction.categoryId == CardLimitProof.CATEGORY) continue
            val ids = transactions.listRawSmsIds(transaction.id)
            if (ids.isEmpty() || ids.any { it in decided || it in leftAsPosted }) continue
            ids.forEach { before[it] = transaction }
        }
        val promised = commitments.listAll().mapNotNull { commitment ->
            before.entries.firstOrNull { it.value.id == commitment.sourceTransactionId }?.let { commitment to it.key }
        }
        for (id in before.keys) check(transactions.unlinkRawSms(id)) { "A movement could not be taken off" }

        val report = reconcileAll()
        val failed = report.failedRawSmsIds.filterTo(hashSetOf()) { it in before }
        if (failed.isNotEmpty()) {
            val whole = failed.map { before.getValue(it).id }.toSet()
            throw PostedMessagesFailed(before.filterValues { it.id in whole }.keys)
        }
        keepAppliedFacts(before)
        for ((commitment, rawSmsId) in promised) {
            if (transactions.getById(commitment.sourceTransactionId) != null) continue
            val now = transactions.findByRawSmsId(rawSmsId)?.id ?: continue
            if (commitments.getBySourceTransactionId(now) == null) commitments.update(commitment.copy(sourceTransactionId = now))
        }
        try {
            updateReviews(report)
        } catch (e: CancellationException) {
            throw e
        } catch (stopped: ReconciliationIncompleteException) {
            // Only messages that were not posted before failed: they wait for their own retry, as after any pass.
            // Anything else that stopped (the review queue itself) means the pass is not whole.
            if (report.failedRawSmsIds.isEmpty() || stopped.stage != ReconciliationCompletionPolicy.STAGE_RECONCILIATION) throw stopped
        }
        return Rebuilt(before.values.distinctBy { it.id }.size, report.failedRawSmsIds,
            before.values.distinctBy { it.id }.filter { transactions.getById(it.id) != it },
            transactions.listAll().mapTo(hashSetOf()) { it.id } - stood.mapTo(hashSetOf()) { it.id })
    }

    /** The rate already applied to a foreign amount and the zone its time was read in are facts of that day, not of this one. */
    private suspend fun keepAppliedFacts(before: Map<String, FinancialTransaction>) {
        for ((rawSmsId, old) in before) {
            val now = transactions.findByRawSmsId(rawSmsId) ?: continue
            val rate = old.appliedExchangeRate
            val source = old.exchangeRateSource
            if (rate != null && source != null && now.appliedExchangeRate == null && now.amount.currency == old.amount.currency)
                transactions.updateAppliedExchangeRate(now.id, rate, source)
            val zone = old.occurredAtZone?.takeIf { it != now.occurredAtZone } ?: continue
            val record = parsed.findByRawSmsId(rawSmsId) ?: continue
            val local = record.details.occurredAtLocal ?: continue
            if (now.linkedParsedEventIds.size != 1 || TransactionTiming.zoneFor(record.event.bank, zone).id != zone) continue
            transactions.getById(now.id)?.let { transactions.update(it.copy(occurredAt = local.atZone(ZoneId.of(zone)).toInstant(), occurredAtZone = zone)) }
        }
    }

    private companion object {
        const val BATCH = 400
        /** Small enough that a message that arrives, or a tap of the owner, waits well under a second for its own write. */
        const val READ_TOGETHER = 50
    }
}
