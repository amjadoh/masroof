package com.baraa.masroof.application.review.auto

import com.baraa.masroof.application.dashboard.DoubtfulMovement
import com.baraa.masroof.application.dashboard.DoubtfulMovementSource
import com.baraa.masroof.application.dashboard.DoubtfulMovements
import com.baraa.masroof.application.patterns.AutoPatternApproval
import com.baraa.masroof.application.review.IngestionReviewService
import com.baraa.masroof.application.patterns.PatternStillAsks
import com.baraa.masroof.application.patterns.PatternStillAsksReason
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.ReviewItem
import com.baraa.masroof.domain.model.ReviewKind
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.model.ReviewStatus
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.parsing.model.isCreditCardSms
import com.baraa.masroof.parsing.model.isDebitCardSms
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.UUID

/** One line of the quiet decision log, for display. Amount is null when the message named none. */
data class AutoDecisionView(
    val id: String,
    val kind: AutoDecisionKind,
    val at: Instant,
    val bankId: String?,
    /** For [AutoDecisionKind.MESSAGE_QUIETED]: a [QuietReason]; null for an approval. */
    val quietReason: QuietReason?,
    val amount: Money?,
    /** Review row of a set-aside message, to open its detail. */
    val reviewId: String?,
    /** Approved format: its operation name (PURCHASE, TRANSFER_OUT…) and the account it posts to. */
    val patternLabel: String?,
    val accountLast4: String?,
    val messageCount: Int,
    val postedCount: Int,
    val undone: Boolean,
    /** A set-aside that still hides its message (false once undone, posted or asked about again). */
    val stillHidden: Boolean = false,
    /** Counted in spending (false) or income (true) as a doubtful movement; null when it counts nowhere. */
    val countedIncoming: Boolean? = null,
) {
    /** Money the app could not settle by itself: shown with a small mark, never in a queue. */
    val doubtful: Boolean get() = quietReason?.doubtful == true
}

enum class AutoDecisionKind { PATTERN_APPROVED, MESSAGE_QUIETED, ACCOUNT_ADDED, CARD_PAYMENT_PROVEN, LOAN_BILLER_LEARNED, MESSAGES_JOINED, LOAN_CLOSED, UNSEEN_MOVEMENT, STATEMENT_LINE_COVERED, CARD_ADDED, OWN_TRANSFER }

enum class AutoUndoResult { UNDONE, NOT_FOUND, ALREADY_UNDONE, CHANGED_SINCE }

/** What the main screen shows: how many things truly need the user, and nothing else. */
data class NeedsYouSummary(
    /** Waiting messages that still ask, minus those set aside and those answered by a format question below. */
    val messages: Int,
    /** Formats with waiting messages that could not be approved automatically: one question answers all their messages. */
    val patterns: List<PatternStillAsks>,
    /** Hidden set-asides the app could not settle: a small mark, not a question. */
    val doubtful: Int = 0,
    /** SAR of the doubtful ones that are counted in spending and the balance; null when none. One home line opens them. */
    val doubtfulAmount: Money? = null,
) {
    val total: Int get() = messages + patterns.size

    /** The formats that ask, as `bank|format`. */
    val askingFormats: Set<String> get() = patterns.mapTo(linkedSetOf()) { "${it.bankId}|${it.patternId}" }
}

/** The read and undo surface for screens. ViewModels call this; they never read the log file. */
interface AutoReviewReader {
    suspend fun needsYou(): NeedsYouSummary
    suspend fun decisions(limit: Int = 200): List<AutoDecisionView>
    suspend fun undo(decisionId: String): AutoUndoResult
    /** Last seven days, not undone. */
    suspend fun weeklySummary(): AutoWeeklySummary
}

data class AutoReviewPassReport(val approvedPatterns: Int, val quietedMessages: Int, val shownAgain: Int = 0,
    /** Movements settled by proof from other messages: a coded card repayment, a biller that pays a financing. */
    val proven: Int = 0) {
    val changed: Boolean get() = approvedPatterns > 0 || quietedMessages > 0 || shownAgain > 0 || proven > 0
}

/** The weekly line instead of a log to open: "I decided N times by myself; here are the three largest, right?". */
data class AutoWeeklySummary(val decided: Int, val formatsApproved: Int, val largest: List<AutoDecisionView>)

/**
 * Runs after processing: approves known formats that read consistently, then sets aside waiting messages
 * that [AutoReviewPolicy] says are not worth a question. Setting aside is a log entry only; the review row,
 * parsed event and any posting stay untouched.
 */
class AutoReviewWorkflow(
    private val reviews: ReviewRepository,
    private val rawMessages: RawSmsRepository,
    private val parsedEvents: ParsedEventRepository,
    private val corrections: UserCorrectionRepository,
    private val transactions: FinancialTransactionRepository,
    private val decisions: AutoDecisionStore,
    private val patterns: AutoPatternApproval?,
    private val onChanged: suspend () -> Unit = {},
    private val now: () -> Instant = Instant::now,
    /** Takes back an account added automatically as the owner's; false when it could not. */
    private val undoAccount: suspend (AutoDecisionRecord) -> Boolean = { false },
    /** Settles what other messages prove, and returns how many; it brings derived state up to date itself. */
    private val prove: suspend () -> Int = { 0 },
    private val undoProof: suspend (AutoDecisionRecord) -> Boolean = { false },
    /** `bankId:last4` of each card the owner has, and what it is: a credit or a prepaid one pays with no account's money. */
    private val ownCards: suspend () -> Map<String, CardType?> = { emptyMap() },
    /** Messages a bank statement already counted by its own line. */
    private val coveredByStatement: () -> Set<String> = { emptySet() },
    /** `bankId:number` of each account with a balance known from his bank, and the first moment that still moves it. */
    private val balanceKnownFrom: () -> Map<String, Instant> = { emptyMap() },
    /** The start of the month he is looking at now. */
    private val currentPeriodFrom: () -> Instant = {
        com.baraa.masroof.domain.period.FinancialPeriodPolicy.toInclusiveStartInstant(
            com.baraa.masroof.domain.period.FinancialPeriodPolicy.periodContaining(java.time.LocalDate.now()).startDate, java.time.ZoneId.systemDefault())
    },
) : AutoReviewReader, DoubtfulMovementSource {
    private val mutex = Mutex()
    @Volatile private var lastStillAsks: List<PatternStillAsks> = emptyList()

    suspend fun runPass(): AutoReviewPassReport = mutex.withLock {
        val approved = patterns?.run()?.also { lastStillAsks = it.stillAsks }?.approved.orEmpty()
        // Proofs are an extra: when one stops, the waiting messages are still decided below.
        val proven = try { prove() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { 0 }
        val changes = reconcile()
        AutoReviewPassReport(approved.size, changes.quieted, changes.revealed, proven).also { if (it.changed || changes.replaced > 0) onChanged() }
    }

    override suspend fun needsYou(): NeedsYouSummary {
        val quiet = decisions.quietReviewIds()
        val waiting = reviews.listRequired().mapTo(hashSetOf()) { it.id } - quiet
        // A format question covers its own waiting messages; it is dropped once none of them waits.
        val formats = lastStillAsks.map { it.copy(reviewIds = it.reviewIds intersect waiting) }.filter { it.waiting > 0 }
        val answered = formats.flatMapTo(hashSetOf()) { it.reviewIds }
        // Only what is counted: a copy of a posted movement, or one a statement's line stands for, is no doubt left.
        val doubtful = standing()
        return NeedsYouSummary((waiting - answered).size, formats, doubtful.size, DoubtfulMovements.total(doubtful))
    }

    /**
     * Every set-aside message that named an amount and a movement, as a doubtful movement of that amount. It stands
     * while the message is still set aside: undone, read completely or posted, it leaves here in the same pass.
     *
     * One from a month gone by, on an account whose balance was read from the bank after it, changes neither his cash nor
     * what he owes now. It stays in the decision log with its reason, and is not counted or shown anywhere else.
     */
    override suspend fun standing(): List<DoubtfulMovement> = (coveredByStatement() to settledSince()).let { (covered, settled) -> decisions.load().records.mapNotNull { record ->
        val incoming = record.incoming?.takeIf { record.activeQuiet } ?: return@mapNotNull null
        if (record.rawSmsId in covered) return@mapNotNull null
        // Posted since the last pass: the real transaction counts now, so this one must not count beside it.
        if (record.rawSmsId?.let { transactions.isRawSmsLinked(it) } == true) return@mapNotNull null
        val amount = record.amount?.let { value -> runCatching { Money.of(value, Currency.valueOf(record.currency ?: "SAR")) }.getOrNull() }
            ?: return@mapNotNull null
        val at = Instant.ofEpochMilli(record.messageAtEpochMillis ?: record.atEpochMillis)
        if (settled(record.bankId, record.accountLast4, at)) return@mapNotNull null
        // Another message of the same operation was read completely and posted (the code message and the purchase,
        // or a bank's two notices): the posted one counts, so this copy must not count beside it. The money must move
        // the same way: a transfer in, then the same amount out minutes later, are two operations.
        if (transactions.listOccurredBetween(at.minus(SAME_OPERATION), at.plus(SAME_OPERATION).plusMillis(1))
                .any { posted -> posted.amount == amount && (record.bankId == null ||
                    (if (incoming) posted.destinationContainerId else posted.sourceContainerId)?.contains(":${record.bankId}:") == true) }) return@mapNotNull null
        DoubtfulMovement(record.id, amount, incoming, at, record.bankId, record.accountLast4, record.ownMove, record.offAccount, record.returned)
    } }

    private fun settledSince(): (String?, String?, Instant) -> Boolean {
        val known = balanceKnownFrom()
        if (known.isEmpty()) return { _, _, _ -> false }
        val period = currentPeriodFrom()
        return { bank, account, at ->
            // A message that names no account may be about any account of its bank; one that names its own is about that one alone.
            val from = if (account != null) known["$bank:$account"] else known.filterKeys { it.substringBefore(':') == bank }.values.minOrNull()
            from != null && at < from && at < period
        }
    }

    override suspend fun decisions(limit: Int): List<AutoDecisionView> =
        decisions.load().records.asReversed().take(limit).map { it.toView() }

    override suspend fun weeklySummary(): AutoWeeklySummary {
        val since = now().minus(java.time.Duration.ofDays(7)).toEpochMilli()
        val week = decisions.load().records.filter { it.atEpochMillis >= since && it.undoneAtEpochMillis == null }.map { it.toView() }
        val largest = week.filter { it.amount?.currency == Currency.SAR }.sortedByDescending { it.amount!!.amount }.take(3)
        return AutoWeeklySummary(week.size, week.count { it.kind == AutoDecisionKind.PATTERN_APPROVED }, largest)
    }

    override suspend fun undo(decisionId: String): AutoUndoResult = mutex.withLock {
        val record = decisions.load().records.singleOrNull { it.id == decisionId } ?: return@withLock AutoUndoResult.NOT_FOUND
        if (record.undoneAtEpochMillis != null) return@withLock AutoUndoResult.ALREADY_UNDONE
        val ok = when (record.kind) {
            AutoDecisionRecord.KIND_PATTERN_APPROVED -> patterns?.undo(record) == true
            AutoDecisionRecord.KIND_MESSAGE_QUIETED -> true
            AutoDecisionRecord.KIND_ACCOUNT_ADDED -> undoAccount(record)
            AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN, AutoDecisionRecord.KIND_LOAN_BILLER_LEARNED,
            AutoDecisionRecord.KIND_MESSAGES_JOINED, AutoDecisionRecord.KIND_LOAN_CLOSED,
            AutoDecisionRecord.KIND_UNSEEN_MOVEMENT, AutoDecisionRecord.KIND_STATEMENT_LINE_COVERED, AutoDecisionRecord.KIND_CARD_ADDED, AutoDecisionRecord.KIND_OWN_TRANSFER -> undoProof(record)
            else -> false
        }
        if (!ok) return@withLock AutoUndoResult.CHANGED_SINCE
        val at = now().toEpochMilli()
        val structure = if (record.kind == AutoDecisionRecord.KIND_MESSAGE_QUIETED) record.rawSmsId?.let { id ->
            rawMessages.getById(id)?.let { structureKey(it.sender, it.body) }
        } else null
        decisions.update { log ->
            log.copy(
                records = log.records.map { if (it.id == record.id) it.copy(undoneAtEpochMillis = at) else it },
                askAgainRawSmsIds = log.askAgainRawSmsIds + listOfNotNull(record.rawSmsId),
                askAgainStructures = log.askAgainStructures + listOfNotNull(structure),
            )
        }
        // Undo cancels the rule, not just one line: siblings set aside for the same structure come back now.
        reconcile()
        onChanged()
        AutoUndoResult.UNDONE
    }

    private data class Changes(val quieted: Int, val revealed: Int, val replaced: Int = 0)

    /**
     * Decides every waiting message again, so a set-aside follows the latest facts: a new one is logged, one the rules
     * now ask about (the user counted a sibling, undid the rule, a format question needs it) comes back, and one that
     * left the queue is closed. Deterministic for the same data, so repeated passes settle.
     */
    private suspend fun reconcile(): Changes {
        val log = decisions.load()
        val active = log.records.filter { it.activeQuiet }.associateBy { it.reviewId }
        val required = reviews.listRequired()
        val requiredIds = required.mapTo(hashSetOf()) { it.id }
        // Messages behind a format question that needs the user (which account, which card, you blocked it) stay visible.
        val behindQuestion = lastStillAsks.filter { it.reason != PatternStillAsksReason.INCONSISTENT_READING }
            .flatMapTo(hashSetOf()) { it.reviewIds }
        val waiting = required.filter {
            it.status == ReviewStatus.REQUIRED && it.resolutionKind == null && it.kind == ReviewKind.NEEDS_REVIEW
        }
        val precedent = if (waiting.isEmpty()) Precedent(emptySet(), emptySet()) else humanPrecedent()
        val cards = if (waiting.isEmpty()) emptyMap() else ownCards()
        val added = mutableListOf<AutoDecisionRecord>()
        val reveal = hashSetOf<String>()
        val replaced = hashSetOf<String>()
        active.values.filter { it.reviewId !in requiredIds }.forEach { reveal += it.id }
        for (batch in waiting.chunked(BATCH)) {
            val ids = batch.map { it.rawSmsId }
            val raw = rawMessages.getByIds(ids).associateBy { it.id }
            val events = parsedEvents.listByRawSmsIds(ids).associateBy { it.event.rawSmsId }
            val corrected = corrections.listForRawSmsIds(ids).mapTo(hashSetOf()) { it.targetRawSmsId }
            for (review in batch) {
                val current = active[review.id]
                val message = raw[review.rawSmsId]
                // A message the user corrected, or one already posted, is theirs or finished: never hidden.
                val decision = if (message == null || review.rawSmsId in corrected || transactions.isRawSmsLinked(review.rawSmsId) ||
                    review.id in behindQuestion) AutoReviewDecision.NotMine
                else {
                    val record = events[review.rawSmsId]
                    val event = record?.event
                    val structure = structureKey(message.sender, message.body)
                    val card = event?.cardRef?.let { cards["${it.bank.id}:${it.last4}"] }
                    val saidCredit = record?.details?.isCreditCardSms() == true
                    AutoReviewPolicy.decide(WaitingMessage(
                        // "Whose card is this?" is a question only when the message names one. A purchase that names
                        // neither a card nor an account was simply not read completely.
                        reasons = if (event == null || event.cardRef != null || event.sourceAccountRef != null) review.reasons
                            else review.reasons.map { if (it == INSTRUMENT_UNKNOWN) IngestionReviewService.REASON_PARSE_REVIEW_REQUIRED else it },
                        family = event?.messageFamily,
                        amount = event?.amount,
                        body = message.body,
                        countedSimilar = structure != null && structure in precedent.counted,
                        ignoredSimilar = structure != null && structure in precedent.ignored,
                        // The account the owner set the bank up with fills in for one the message never named: it is not its word.
                        namesInstrument = event == null || event.cardRef != null ||
                            listOfNotNull(event.sourceAccountRef, event.destinationAccountRef).any { AutoReviewPolicy.namesAccount(message.body, it.maskedNumber) },
                        namesMerchant = event == null || !event.merchant.isNullOrBlank(),
                        otherSidePosted = AutoReviewPolicy.isCardAdvance(message.body) && depositPosted(event?.bank?.id, message.body, message.receivedAt),
                        askAgain = review.rawSmsId in log.askAgainRawSmsIds || structure != null && structure in log.askAgainStructures,
                        cardHoldsNoAccountMoney = saidCredit || card == CardType.CREDIT || card == CardType.PREPAID,
                        prepaidCard = !saidCredit && card == CardType.PREPAID,
                        debitCard = record?.details?.isDebitCardSms() == true || card == CardType.DEBIT,
                        accountPaid = event?.sourceAccountRef?.let { AutoReviewPolicy.namesAccount(message.body, it.maskedNumber) } == true,
                    )).let { if (it is AutoReviewDecision.Quiet) it.copy(bankId = event?.bank?.id) else it }
                }
                val account = events[review.rawSmsId]?.event?.let { it.sourceAccountRef ?: it.destinationAccountRef }?.maskedNumber
                when {
                    decision is AutoReviewDecision.Quiet && current == null ->
                        added += quietRecord(review, decision, message?.receivedAt, account)
                    decision !is AutoReviewDecision.Quiet && current != null -> reveal += current.id
                    // An older log line for the same message that does not say what the rules say now is replaced.
                    decision is AutoReviewDecision.Quiet && current != null &&
                        (current.reason != decision.reason.name || current.incoming != decision.incoming || current.ownMove != decision.ownMove ||
                            current.offAccount != decision.offAccount || current.returned != decision.returned) -> {
                        replaced += current.id
                        added += quietRecord(review, decision, message?.receivedAt, account)
                    }
                }
            }
        }
        if (added.isEmpty() && reveal.isEmpty()) return Changes(0, 0)
        val at = now().toEpochMilli()
        decisions.update { current ->
            current.copy(records = current.records.map { if (it.id in reveal || it.id in replaced) it.copy(settledAtEpochMillis = at) else it } + added)
        }
        val shownAgain = reveal.count { id -> active.values.any { it.id == id && it.reviewId in requiredIds } }
        return Changes(added.size - replaced.size, shownAgain, replaced.size)
    }

    private fun quietRecord(review: ReviewItem, decision: AutoReviewDecision.Quiet, receivedAt: Instant?, account: String?) = AutoDecisionRecord(
        id = UUID.randomUUID().toString(), kind = AutoDecisionRecord.KIND_MESSAGE_QUIETED,
        atEpochMillis = now().toEpochMilli(), bankId = decision.bankId?.takeUnless { it == "UNKNOWN" }, reason = decision.reason.name,
        reviewId = review.id, rawSmsId = review.rawSmsId, messageCount = 1,
        amount = decision.amount?.amount?.toPlainString(), currency = decision.amount?.currency?.name,
        incoming = decision.incoming.takeIf { decision.amount != null }, messageAtEpochMillis = receivedAt?.toEpochMilli(),
        accountLast4 = account?.takeIf { decision.incoming != null }, ownMove = decision.ownMove, offAccount = decision.offAccount, returned = decision.returned,
    )

    /** The account's own message of a cash advance: the same sum put into this bank's account within minutes. */
    private suspend fun depositPosted(bankId: String?, body: String, at: Instant): Boolean {
        val amount = AutoReviewPolicy.movementAmountIn(AutoReviewPolicy.fold(body)) ?: return false
        return transactions.listOccurredBetween(at.minus(SAME_OPERATION), at.plus(SAME_OPERATION).plusMillis(1)).any { posted ->
            posted.amount == amount && posted.type == com.baraa.masroof.domain.model.FinancialTransactionType.SELF_TRANSFER &&
                posted.sourceContainerId == null && posted.destinationContainerId?.contains(":$bankId:") == true
        }
    }

    private data class Precedent(val counted: Set<String>, val ignored: Set<String>)

    /**
     * Structures the user explicitly counted as money (one is enough to keep asking), and structures the user set aside
     * at least [IGNORE_RULE_MIN] times without ever counting one: a rule is never generalised from a single answer.
     */
    private suspend fun humanPrecedent(): Precedent {
        val resolved = reviews.listAll().filter { it.status == ReviewStatus.RESOLVED && it.resolutionKind in HUMAN_KINDS }
        if (resolved.isEmpty()) return Precedent(emptySet(), emptySet())
        val typed = corrections.listForRawSmsIds(resolved.map { it.rawSmsId }).filter { it.correctedType != null }
            .mapTo(hashSetOf()) { it.targetRawSmsId }
        val raw = rawMessages.getByIds(resolved.map { it.rawSmsId }).associateBy { it.id }
        val counted = hashSetOf<String>()
        val ignored = hashMapOf<String, Int>()
        for (review in resolved) {
            val message = raw[review.rawSmsId] ?: continue
            val key = structureKey(message.sender, message.body) ?: continue
            if (review.resolutionKind == ReviewResolutionKind.USER_NON_FINANCIAL && review.rawSmsId !in typed) ignored.merge(key, 1, Int::plus)
            else counted += key
        }
        return Precedent(counted, ignored.filterValues { it >= IGNORE_RULE_MIN }.keys - counted)
    }

    private fun AutoDecisionRecord.toView() = AutoDecisionView(
        id = id,
        kind = when (kind) {
            AutoDecisionRecord.KIND_PATTERN_APPROVED -> AutoDecisionKind.PATTERN_APPROVED
            AutoDecisionRecord.KIND_ACCOUNT_ADDED -> AutoDecisionKind.ACCOUNT_ADDED
            AutoDecisionRecord.KIND_CARD_PAYMENT_PROVEN -> AutoDecisionKind.CARD_PAYMENT_PROVEN
            AutoDecisionRecord.KIND_LOAN_BILLER_LEARNED -> AutoDecisionKind.LOAN_BILLER_LEARNED
            AutoDecisionRecord.KIND_MESSAGES_JOINED -> AutoDecisionKind.MESSAGES_JOINED
            AutoDecisionRecord.KIND_LOAN_CLOSED -> AutoDecisionKind.LOAN_CLOSED
            AutoDecisionRecord.KIND_UNSEEN_MOVEMENT -> AutoDecisionKind.UNSEEN_MOVEMENT
            AutoDecisionRecord.KIND_STATEMENT_LINE_COVERED -> AutoDecisionKind.STATEMENT_LINE_COVERED
            AutoDecisionRecord.KIND_CARD_ADDED -> AutoDecisionKind.CARD_ADDED
            AutoDecisionRecord.KIND_OWN_TRANSFER -> AutoDecisionKind.OWN_TRANSFER
            else -> AutoDecisionKind.MESSAGE_QUIETED
        },
        at = Instant.ofEpochMilli(atEpochMillis),
        bankId = bankId,
        quietReason = QuietReason.entries.firstOrNull { it.name == reason },
        amount = amount?.let { value -> runCatching { Money.of(value, Currency.valueOf(currency ?: "SAR")) }.getOrNull() },
        reviewId = reviewId,
        patternLabel = patternLabel,
        accountLast4 = accountLast4,
        messageCount = messageCount,
        postedCount = postedCount,
        undone = undoneAtEpochMillis != null,
        stillHidden = activeQuiet,
        countedIncoming = incoming,
    )

    companion object {
        /** Two messages about one operation arrive within minutes of each other. */
        private val SAME_OPERATION: java.time.Duration = java.time.Duration.ofMinutes(10)
        private const val BATCH = 200
        /** [com.baraa.masroof.application.transaction.MessageOwnershipPolicy]'s reason for a purchase with no owned instrument. */
        private const val INSTRUMENT_UNKNOWN = "purchase_instrument_ownership_unknown"
        /** Matching human answers needed before one becomes a rule for its siblings. */
        const val IGNORE_RULE_MIN = 2
        private val HUMAN_KINDS = setOf(
            ReviewResolutionKind.USER_NON_FINANCIAL, ReviewResolutionKind.USER_FINANCIAL_TYPE,
            ReviewResolutionKind.USER_EXTERNAL_TRANSFER, ReviewResolutionKind.USER_SELF_TRANSFER_PAIR,
            ReviewResolutionKind.USER_CORRECTION,
        )

        /**
         * Same sender, same title line and the same field labels, with every digit removed; stored only as a hash.
         * Two messages of one bank format share it even when amounts, dates and names differ.
         */
        fun structureKey(sender: String, body: String): String? {
            val lines = AutoReviewPolicy.fold(body).lines().map { it.trim() }.filter { it.isNotEmpty() }
            val title = lines.firstOrNull()?.let(::shape)?.takeIf { it.any(Char::isLetter) } ?: return null
            val labels = lines.drop(1).mapNotNull { line ->
                line.substringBefore(':', missingDelimiterValue = "").takeIf { it.isNotBlank() && it.length <= LABEL_MAX }?.let(::shape)
            }
            return com.baraa.masroof.sms.hash.SmsBodyHasher.sha256Hex("$sender\n$title\n${labels.joinToString("|")}")
        }

        private const val LABEL_MAX = 30
        private fun shape(text: String) = text.replace(Regex("[0-9]+([.,][0-9]+)*"), "#").replace(Regex("\\s+"), " ").trim()
    }
}
