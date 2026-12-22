package com.baraa.masroof.application.ingestion

import com.baraa.masroof.domain.model.ParseStatus
import com.baraa.masroof.domain.model.RawSms
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.parsing.model.PatternInterpretationStamp
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import com.baraa.masroof.parsing.repository.ParsedEventRepository

/**
 * A message read completely but not yet posted (it waits for its card's owner, or for the other side of a transfer)
 * carries the pattern configuration that read it. Any later save of that configuration (a bank account set-up, an
 * approved format) makes the automatic write guard refuse it, and nothing read it again: it could never post.
 *
 * This reads such a message again under the current configuration, so reconciliation can try once more. Only what
 * the guard would refuse as outdated is touched, and never a posted message, one that carries a human decision, or one
 * whose pattern the user turned off.
 */
class StalePatternEvidenceRefresh(
    private val parsed: ParsedEventRepository,
    private val rawMessages: RawSmsRepository,
    private val reviews: ReviewRepository,
    private val corrections: UserCorrectionRepository,
    private val transactions: FinancialTransactionRepository,
    private val isCurrent: suspend (ParsedEventRecord) -> Boolean,
    /** The pattern that read it is still enabled; one the user turned off waits for him instead. */
    private val patternStillEnabled: suspend (ParsedEventRecord) -> Boolean,
    private val readAgain: suspend (RawSms) -> SmsIngestionResult,
) {
    /** Returns the ids read again. */
    suspend fun refresh(rawSmsIds: Set<String>): Set<String> {
        val refreshed = linkedSetOf<String>()
        for (id in rawSmsIds) {
            val record = parsed.findByRawSmsId(id) ?: continue
            if (record.event.parseStatus != ParseStatus.SUCCESS) continue
            if (!PatternInterpretationStamp.isPatternDerived(record.event.confidence.reasons)) continue
            if (transactions.isRawSmsLinked(id) || corrections.latestForRawSmsId(id) != null) continue
            if (reviews.findByRawSmsId(id)?.resolutionKind != null) continue
            if (isCurrent(record) || !patternStillEnabled(record)) continue
            val raw = rawMessages.getById(id) ?: continue
            if (readAgain(raw) !is SmsIngestionResult.Failed) refreshed += id
        }
        return refreshed
    }
}
