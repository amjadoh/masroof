package com.baraa.masroof.application.transaction

import com.baraa.masroof.application.dashboard.SalaryIncomeHeuristics
import com.baraa.masroof.application.review.EffectiveParsedEventProvider
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.assembly.TransactionAssembler
import com.baraa.masroof.domain.assembly.TransactionTiming
import com.baraa.masroof.domain.matching.BankTransferFeePolicy
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.matching.TransactionMatcher
import com.baraa.masroof.domain.rules.CashDepositPolicy
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.domain.rules.LiabilityFundingLedger
import com.baraa.masroof.domain.rules.LiabilityMovement
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.domain.matching.TransferMatchCandidate
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.MessageFamily
import com.baraa.masroof.domain.model.LoanType
import com.baraa.masroof.domain.model.LoanReference
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ParsedEvent
import com.baraa.masroof.domain.model.ReviewKind
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.model.ReviewStatus
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.rules.InformationalMessagePolicy
import com.baraa.masroof.domain.ownership.OwnershipConfirmationService
import com.baraa.masroof.domain.ownership.OwnershipResolver
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import com.baraa.masroof.domain.repository.RawSmsRepository
import com.baraa.masroof.parsing.repository.ParsedEventRecord
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Operational summary of a reconciliation pass.
 */
data class ReconciliationSummary(
    val assembledSingle: Int = 0,
    val matchedPairs: Int = 0,
    val pendingMatch: Int = 0,
    val needsReview: Int = 0,
    val ignored: Int = 0,
    val alreadyLinked: Int = 0,
    val failed: Int = 0,
)

/**
 * Orchestrates ownership-aware matching/assembly and FinancialTransaction persistence.
 *
 * When [effectiveParsedEventProvider] is present, reconciliation uses corrected
 * projections without mutating stored ParsedEvent rows.
 *
 * Only automation-eligible evidence ([TransactionAssembler.isAutomationEligible])
 * may create, pair, or heal transactions; non-SUCCESS parses become review
 * candidates. Existing transaction links are preserved.
 */
class TransactionReconciliationService(
    private val parsedEventRepository: ParsedEventRepository,
    private val rawSmsRepository: RawSmsRepository,
    private val financialTransactionRepository: FinancialTransactionRepository,
    private val ownershipResolver: OwnershipResolver,
    private val ownershipConfirmationService: OwnershipConfirmationService? = null,
    private val effectiveParsedEventProvider: EffectiveParsedEventProvider? = null,
    private val reviewRepository: ReviewRepository? = null,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    /** Guards an automatic write; the set names posted legs whose stored facts a transfer heal reuses. */
    private val automaticWrite: (suspend (List<ParsedEventRecord>, Set<String>, suspend () -> FinancialTransactionSaveResult) -> FinancialTransactionSaveResult)? = null,
    private val confirmedLoanPayments: ConfirmedLoanPaymentsWorkflow? = null,
    private val cardRegistry: com.baraa.masroof.domain.repository.CardRegistryRepository? = null,
    /** Finds the owner's own account behind an incoming transfer no other message pairs with. */
    private val ownAccountFromHolder: OwnAccountFromHolder? = null,
    /** Knows the owner's card from the account it debits, before anything asks whose it is. */
    private val ownCardFromDebits: OwnCardFromDebits? = null,
    /** Two messages joined as one movement: written down before the join, and never repeated once the user undid it. */
    private val joins: MessageJoinLog = MessageJoinLog.NONE,
    /**
     * Reads again the failed, unposted messages that an older pattern configuration read, and returns the ids it
     * read again. A pass that failed on such a message runs once more after it.
     */
    private val refreshStaleEvidence: (suspend (Set<String>) -> Set<String>)? = null,
    /** Messages whose movement the bank's own statement corrected: no later pass changes it back. */
    private val heldByStatement: (String) -> Boolean = { false },
    /** False once the owner went back from [correctMoneyFromLenders]: what he has as income from a finance company stays so in every pass. */
    private val correctsFunding: () -> Boolean = { true },
) {
    suspend fun reconcileStoredEvents(): ReconciliationSummary =
        reconcileStoredEventsDetailed().summary

    /**
     * Full-history reconciliation for explicit maintenance and recovery.
     * Interactive and incremental callers should use [reconcileAffectedRawSmsIds].
     *
     * This pass heals a uniquely proven pair. It does not unlink an already posted
     * ambiguous self-transfer; that legacy cleanup is [repairLegacyTransfersDetailed].
     */
    suspend fun reconcileStoredEventsDetailed(): ReconciliationReport =
        afterStaleRefresh(reconcileRecordsDetailed(loadRecords())) { reconcileRecordsDetailed(loadRecords()) }

    /**
     * A write the guard refused because the message was read before the pattern configuration last changed is not
     * final: the message is read again under the current configuration and the same pass runs once more. What the
     * first pass posted is found already linked by the second, so the second report stands for both.
     */
    private suspend fun afterStaleRefresh(first: ReconciliationReport, again: suspend () -> ReconciliationReport): ReconciliationReport {
        val refresh = refreshStaleEvidence ?: return first
        if (first.failedRawSmsIds.isEmpty() || refresh(first.failedRawSmsIds).isEmpty()) return first
        return again()
    }

    /**
     * One-time upgrade entrypoint. Unlinks irreducibly ambiguous posted single-leg
     * self-transfers, then runs a full reconcile so unique external or self-transfer
     * legs can heal. Ordinary scoped and full reconciliation do not call this.
     */
    suspend fun repairLegacyTransfersDetailed(): ReconciliationReport {
        val records = loadRecords()
        val release = releaseAmbiguousPostedSelfTransfers(records)
        val reconciled = reconcileRecordsDetailed(records)
        return reconciled.copy(
            summary = reconciled.summary.copy(
                failed = reconciled.summary.failed + release.failedCount,
            ),
            failedRawSmsIds = reconciled.failedRawSmsIds + release.failedRawSmsIds,
        )
    }

    /**
     * Reconcile [rawSmsIds] without a full-history scan.
     *
     * Non-transfer evidence is loaded by those ids only. Transfer evidence also
     * loads unlinked transfers whose receipt time or SMS-local occurrence time
     * falls inside two [TransactionMatcher.TRANSFER_MATCH_WINDOW]s of the affected
     * leg, plus posted external or single-leg self-transfers in that occurred-at
     * range and the parse rows linked to those legs. [TransactionMatcher] still
     * decides which of those candidates pair. Rows outside the affected set are
     * candidates only: they are not posted on their own.
     *
     * Affected rows are visited in [rawSmsIds] order. Callers that need the same
     * transaction ids as message-by-message import pass ids oldest receipt first.
     */
    suspend fun reconcileAffectedRawSmsIds(rawSmsIds: Collection<String>): ReconciliationReport {
        val ids = rawSmsIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) {
            return ReconciliationReport(
                summary = ReconciliationSummary(),
                reviewCandidates = emptyList(),
                settledRawSmsIds = emptySet(),
            )
        }
        var all = ids
        suspend fun pass(): ReconciliationReport {
            val affected = loadByRawSmsIds(all)
            // A card known as the owner's from now on: its older messages waited for the same answer, and stay in both passes.
            val answered = claimOwnCards(affected).flatMap { parsedEventRepository.listRawSmsIdsReferencingCard(it) } - all.toSet()
            if (answered.isEmpty()) return reconcileAffected(all, affected)
            all = all + answered
            return reconcileAffected(all, loadByRawSmsIds(all))
        }
        return afterStaleRefresh(pass()) { pass() }
    }

    private suspend fun reconcileAffected(ids: List<String>, affected: List<ParsedEventRecord>): ReconciliationReport {
        val transfers = affected.filter { it.event.messageFamily.isTransferFamily() }
        val windows = transferCandidateWindows(transfers)
        val records = if (windows.receipt.isEmpty() && windows.local.isEmpty()) {
            affected
        } else {
            loadTransferScopedRecords(affected, windows)
        }
        return reconcileRecordsDetailed(
            records = recordsInCallerOrder(records, ids),
            scope = AffectedScope(rawSmsIds = ids.toSet(), transferWindows = windows.receipt),
        )
    }

    private suspend fun claimOwnCards(seen: List<ParsedEventRecord>): List<com.baraa.masroof.domain.model.CardReference> =
        ownCardFromDebits?.claim(seen) { card, account ->
            loadByRawSmsIds(card?.let { parsedEventRepository.listRawSmsIdsReferencingCard(it) }
                ?: account?.let { parsedEventRepository.listRawSmsIdsReferencingAccount(it) }.orEmpty())
        }.orEmpty()

    private fun recordsInCallerOrder(
        records: List<ParsedEventRecord>,
        rawSmsIds: List<String>,
    ): List<ParsedEventRecord> {
        val order = rawSmsIds.withIndex().associate { (index, id) -> id to index }
        return records.sortedWith(
            compareBy<ParsedEventRecord> { order[it.event.rawSmsId] ?: Int.MAX_VALUE }
                .thenBy { it.event.id },
        )
    }

    private suspend fun loadRecords(): List<ParsedEventRecord> =
        effectiveParsedEventProvider?.listAllEffective()
            ?: parsedEventRepository.listAll()

    private fun MessageFamily.isTransferFamily(): Boolean =
        this == MessageFamily.TRANSFER_IN || this == MessageFamily.TRANSFER_OUT

    private suspend fun loadByRawSmsIds(rawSmsIds: Collection<String>): List<ParsedEventRecord> =
        effectiveParsedEventProvider?.listEffectiveByRawSmsIds(rawSmsIds)
            ?: parsedEventRepository.listByRawSmsIds(rawSmsIds)

    private suspend fun loadUnlinkedTransfersReceivedBetween(
        startInclusive: Instant,
        endExclusive: Instant,
    ): List<ParsedEventRecord> =
        effectiveParsedEventProvider?.listUnlinkedTransfersEffectiveReceivedBetween(
            startInclusive,
            endExclusive,
        ) ?: parsedEventRepository.listUnlinkedTransfersReceivedBetween(startInclusive, endExclusive)

    private suspend fun loadUnlinkedTransfersOccurredLocalBetween(
        startInclusive: LocalDateTime,
        endExclusive: LocalDateTime,
    ): List<ParsedEventRecord> =
        effectiveParsedEventProvider?.listUnlinkedTransfersEffectiveOccurredLocalBetween(
            startInclusive,
            endExclusive,
        ) ?: parsedEventRepository.listUnlinkedTransfersOccurredLocalBetween(startInclusive, endExclusive)

    /**
     * Two matcher windows cover a competing leg that can pair with an in-window
     * counterpart. Receipt instants and SMS-local times are both anchors:
     * [TransactionMatcher] compares local times when both legs have them, receipt
     * times when neither does, and effective instants when the clocks are mixed.
     */
    private suspend fun transferCandidateWindows(transfers: List<ParsedEventRecord>): CandidateWindows {
        if (transfers.isEmpty()) return CandidateWindows(emptyList(), emptyList())
        val instantAnchors = mutableListOf<Pair<Instant, java.time.Duration>>()
        val localAnchors = mutableListOf<Pair<LocalDateTime, java.time.Duration>>()
        for (record in transfers) {
            // A leg that states a reference may pair with the same reference up to a day away.
            val span = TransactionMatcher.windowFor(record.details.transactionReference).multipliedBy(2)
            val receivedAt = rawSmsRepository.getById(record.event.rawSmsId)?.receivedAt ?: continue
            val persistedZone = financialTransactionRepository.findByRawSmsId(record.event.rawSmsId)
                ?.occurredAtZone
            val effective = TransactionTiming.effectiveOccurredAt(
                event = record.event,
                occurredAtLocal = record.details.occurredAtLocal,
                receivedAt = receivedAt,
                zoneId = zoneId,
                persistedZoneId = persistedZone,
            )
            instantAnchors += receivedAt to span
            instantAnchors += effective to span
            record.details.occurredAtLocal?.let { localAnchors += it to span }
            val zone = TransactionTiming.zoneFor(record.event.bank, persistedZone, zoneId)
            localAnchors += LocalDateTime.ofInstant(effective, zone) to span
        }
        return CandidateWindows(
            receipt = mergedWindows(instantAnchors),
            local = mergedLocalWindows(localAnchors),
        )
    }

    private fun mergedWindows(anchors: List<Pair<Instant, java.time.Duration>>): List<TimeRange> {
        if (anchors.isEmpty()) return emptyList()
        val sorted = anchors.map { (anchor, span) ->
            TimeRange(
                startInclusive = anchor.minus(span),
                endExclusive = anchor.plus(span).plusMillis(1),
            )
        }.sortedBy { it.startInclusive }
        val merged = mutableListOf<TimeRange>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last == null || range.startInclusive.isAfter(last.endExclusive)) {
                merged += range
            } else {
                val endExclusive = maxOf(last.endExclusive, range.endExclusive)
                if (endExclusive != last.endExclusive) {
                    merged[merged.lastIndex] = last.copy(endExclusive = endExclusive)
                }
            }
        }
        return merged
    }

    private fun mergedLocalWindows(anchors: List<Pair<LocalDateTime, java.time.Duration>>): List<LocalWindow> {
        if (anchors.isEmpty()) return emptyList()
        val sorted = anchors.map { (anchor, span) ->
            LocalWindow(
                startInclusive = anchor.minus(span),
                endExclusive = anchor.plus(span).plusSeconds(1),
            )
        }.sortedBy { it.startInclusive }
        val merged = mutableListOf<LocalWindow>()
        for (range in sorted) {
            val last = merged.lastOrNull()
            if (last == null || range.startInclusive.isAfter(last.endExclusive)) {
                merged += range
            } else if (range.endExclusive.isAfter(last.endExclusive)) {
                merged[merged.lastIndex] = last.copy(endExclusive = range.endExclusive)
            }
        }
        return merged
    }

    private suspend fun loadTransferScopedRecords(
        affected: List<ParsedEventRecord>,
        windows: CandidateWindows,
    ): List<ParsedEventRecord> {
        val merged = affected.associateBy { it.event.id }.toMutableMap()
        for (window in windows.receipt) {
            for (record in loadUnlinkedTransfersReceivedBetween(window.startInclusive, window.endExclusive)) {
                merged.putIfAbsent(record.event.id, record)
            }
        }
        for (window in windows.local) {
            for (record in loadUnlinkedTransfersOccurredLocalBetween(window.startInclusive, window.endExclusive)) {
                merged.putIfAbsent(record.event.id, record)
            }
        }
        val staleLegs = loadStaleTransferTransactions(windows.receipt)
        val linkedRawSmsIds = financialTransactionRepository.listRawSmsIdsForTransactions(
            staleLegs.map { it.id },
        )
        for (record in loadByRawSmsIds(linkedRawSmsIds)) {
            if (!record.event.messageFamily.isTransferFamily()) continue
            merged.putIfAbsent(record.event.id, record)
        }
        return merged.values.sortedBy { it.event.id }
    }

    private suspend fun loadStaleTransferTransactions(
        windows: List<TimeRange>,
    ): List<FinancialTransaction> {
        if (windows.isEmpty()) return emptyList()
        val types = listOf(
            FinancialTransactionType.EXTERNAL_TRANSFER_OUT,
            FinancialTransactionType.EXTERNAL_TRANSFER_IN,
            FinancialTransactionType.SELF_TRANSFER,
        )
        return windows.flatMap { window ->
            financialTransactionRepository.listByTypesOccurredBetween(
                types = types,
                startInclusive = window.startInclusive,
                endExclusive = window.endExclusive,
            )
        }.distinctBy { it.id }
            .filter { transaction ->
                transaction.type != FinancialTransactionType.SELF_TRANSFER ||
                    transaction.linkedParsedEventIds.size == 1
            }
    }

    private suspend fun reconcileRecordsDetailed(
        records: List<ParsedEventRecord>,
        scope: AffectedScope? = null,
    ): ReconciliationReport {
        if (scope == null) claimOwnCards(records)
        val evidence = records.associateBy { it.event.rawSmsId }
        val ownAccountsBefore = ownAccountFromHolder?.addedCount ?: 0
        var assembledSingle = 0
        var matchedPairs = 0
        var pendingMatch = 0
        var needsReview = 0
        var ignored = 0
        var alreadyLinked = 0
        var failed = 0
        val failedRawSmsIds = linkedSetOf<String>()

        val unresolvedTransfers = mutableListOf<TransferMatchCandidate>()
        val reviewCandidates = mutableListOf<ReconciliationReviewCandidate>()
        val settledRawSmsIds = linkedSetOf<String>()
        val postedSingleLegCounterparts = mutableListOf<TransferMatchCandidate>()

        for (record in records) {
            val event = record.event
            if (scope != null && event.rawSmsId !in scope.rawSmsIds) {
                observeUnlinkedTransfer(record)?.let { unresolvedTransfers += it }
                continue
            }
            var userConfirmed = record.automationConfirmed
            if (reviewRepository != null) {
                val review = reviewRepository.findByRawSmsId(event.rawSmsId)
                if (review?.status == ReviewStatus.RESOLVED &&
                    review.resolutionKind == ReviewResolutionKind.USER_NON_FINANCIAL
                ) {
                    ignored++
                    settledRawSmsIds += event.rawSmsId
                    continue
                }
                if (review?.status == ReviewStatus.RESOLVED &&
                    review.resolutionKind == ReviewResolutionKind.USER_EXTERNAL_TRANSFER
                ) {
                    alreadyLinked++
                    settledRawSmsIds += event.rawSmsId
                    continue
                }
                // Explicit "this SMS is financial" decision (e.g. restore from ignored).
                if (review?.resolutionKind == ReviewResolutionKind.USER_FINANCIAL_TYPE) {
                    userConfirmed = true
                }
            }
            val linkedBefore = financialTransactionRepository.findByRawSmsId(event.rawSmsId)
            if (linkedBefore != null) {
                if (
                    !preservesExplicitUserDecision(event.rawSmsId) &&
                    eventShouldNotProduceTransaction(event) &&
                    // Posted from its code because the card's limit proved it: the code message is its evidence.
                    linkedBefore.categoryId != com.baraa.masroof.domain.rules.CardLimitProof.CATEGORY &&
                    financialTransactionRepository.deleteIfExclusiveRawSmsLink(event.rawSmsId)
                ) {
                    // Stale transaction from a prior misclassification (e.g. OTP stored as a purchase).
                    // Family comes from the parsed event; the raw body is not reclassified.
                } else if (shouldReleaseStaleSelfTransferLink(record)) {
                    financialTransactionRepository.unlinkRawSms(event.rawSmsId)
                } else {
                    alreadyLinked++
                    settledRawSmsIds += event.rawSmsId
                    if (linkedBefore.type == FinancialTransactionType.SELF_TRANSFER &&
                        linkedBefore.linkedParsedEventIds.size == 1
                    ) {
                        transferCandidateFor(record, linkedBefore.occurredAtZone)?.let { postedSingleLegCounterparts += it }
                    }
                    continue
                }
            }

            val receivedAt = rawSmsRepository.getById(event.rawSmsId)?.receivedAt
                ?: continue
            val persistedZone = linkedBefore?.occurredAtZone
            val zone = TransactionTiming.zoneFor(event.bank, persistedZone, zoneId)
            val transactionOccurredAt = TransactionTiming.effectiveOccurredAt(
                event = event,
                occurredAtLocal = record.details.occurredAtLocal,
                receivedAt = receivedAt,
                zoneId = zoneId,
                persistedZoneId = persistedZone,
            )

            val sourceOwn = event.sourceAccountRef?.let { ownershipResolver.resolveAccount(it) }
                ?: OwnershipStatus.UNKNOWN
            val destOwn = event.destinationAccountRef?.let { ownershipResolver.resolveAccount(it) }
                ?: OwnershipStatus.UNKNOWN
            val cardOwn = event.cardRef?.let { ownershipResolver.resolveCard(it) }
                ?: OwnershipStatus.UNKNOWN
            val loanPaymentReview = confirmedLoanPayments?.reviewReason(record)
            if (loanPaymentReview != null) {
                needsReview++
                reviewCandidates += ReconciliationReviewCandidate(event.rawSmsId, ReviewKind.NEEDS_REVIEW, listOf(loanPaymentReview))
                continue
            }
            val ownershipReview = if (userConfirmed) null else MessageOwnershipPolicy.reviewReason(
                event.messageFamily, sourceOwn, destOwn, cardOwn, event.cardRef != null)
            if (ownershipReview != null) {
                if (event.parseStatus == com.baraa.masroof.domain.model.ParseStatus.SUCCESS && event.amount != null &&
                    MessageOwnershipPolicy.isConfirmedExternal(event.messageFamily, sourceOwn, destOwn, cardOwn, event.cardRef != null)) {
                    // Known other-holder activity is complete outside the personal ledger, not a recurring ownership question.
                    ignored++
                    settledRawSmsIds += event.rawSmsId
                    continue
                }
                needsReview++
                reviewCandidates += ReconciliationReviewCandidate(event.rawSmsId, ReviewKind.NEEDS_REVIEW,
                    listOf(ownershipReview))
                continue
            }
            maybeAutoConfirmLoanOwnership(event, sourceOwn, record.details.loanType, userConfirmed)
            val loanType = record.details.loanType
            val loanOwn = loanType?.let {
                ownershipResolver.resolveLoan(LoanReference(event.bank, it))
            } ?: OwnershipStatus.UNKNOWN

            when (event.messageFamily) {
                MessageFamily.TRANSFER_IN,
                MessageFamily.TRANSFER_OUT,
                -> {
                    val single = TransactionAssembler.assembleSingle(
                        event = event,
                        receivedAt = receivedAt,
                        sourceOwnership = sourceOwn,
                        destinationOwnership = destOwn,
                        cardOwnership = cardOwn,
                        loanOwnership = loanOwn,
                        loanType = loanType,
                        transactionOccurredAt = transactionOccurredAt,
                        userConfirmed = userConfirmed,
                        occurredAtZone = zone,
                        transferFee = record.details.transferFee,
                    )
                    when (single) {
                        is TransactionAssembler.Outcome.Assembled -> {
                            when (
                                persist(single.transaction, single.rawSmsIds, evidence, single.companions)
                            ) {
                                PersistOutcome.Saved -> {
                                    assembledSingle++
                                    settledRawSmsIds += event.rawSmsId
                                }

                                PersistOutcome.Already -> {
                                    alreadyLinked++
                                    settledRawSmsIds += event.rawSmsId
                                }

                                PersistOutcome.Failed -> {
                                    failed++
                                    failedRawSmsIds += event.rawSmsId
                                }
                            }
                        }

                        TransactionAssembler.Outcome.PendingMatch -> {
                            unresolvedTransfers += TransferMatchCandidate(
                                event = event,
                                transactionReference = record.details.transactionReference,
                                occurredAtLocal = record.details.occurredAtLocal,
                                receivedAt = receivedAt,
                                sourceOwnership = sourceOwn,
                                destinationOwnership = destOwn,
                                effectiveOccurredAt = transactionOccurredAt,
                                transferFee = record.details.transferFee,
                            )
                            pendingMatch++
                        }

                        is TransactionAssembler.Outcome.NeedsReview -> {
                            needsReview++
                            reviewCandidates += ReconciliationReviewCandidate(
                                rawSmsId = event.rawSmsId,
                                kind = ReviewKind.NEEDS_REVIEW,
                                reasons = single.reasons.ifEmpty { listOf("needs_review") },
                            )
                        }

                        TransactionAssembler.Outcome.Ignored -> {
                            ignored++
                            settledRawSmsIds += event.rawSmsId
                        }
                    }
                }

                else -> {
                    when (
                        val outcome = TransactionAssembler.assembleSingle(
                            event = event,
                            receivedAt = receivedAt,
                            sourceOwnership = sourceOwn,
                            destinationOwnership = destOwn,
                            cardOwnership = cardOwn,
                            loanOwnership = loanOwn,
                            loanType = loanType,
                            transactionOccurredAt = transactionOccurredAt,
                            userConfirmed = userConfirmed,
                            occurredAtZone = zone,
                            knownCardType = event.cardRef?.let { cardRegistry?.get(it)?.cardType },
                            transferFee = record.details.transferFee,
                        )
                    ) {
                        is TransactionAssembler.Outcome.Assembled -> {
                            when (persist(outcome.transaction, outcome.rawSmsIds, evidence, outcome.companions)) {
                                PersistOutcome.Saved -> {
                                    assembledSingle++
                                    settledRawSmsIds += event.rawSmsId
                                }

                                PersistOutcome.Already -> {
                                    alreadyLinked++
                                    settledRawSmsIds += event.rawSmsId
                                }

                                PersistOutcome.Failed -> {
                                    failed++
                                    failedRawSmsIds += event.rawSmsId
                                }
                            }
                        }

                        TransactionAssembler.Outcome.PendingMatch -> {
                            pendingMatch++
                            reviewCandidates += ReconciliationReviewCandidate(
                                rawSmsId = event.rawSmsId,
                                kind = ReviewKind.PENDING_MATCH,
                                reasons = listOf("transfer_pending_match"),
                            )
                        }

                        is TransactionAssembler.Outcome.NeedsReview -> {
                            needsReview++
                            reviewCandidates += ReconciliationReviewCandidate(
                                rawSmsId = event.rawSmsId,
                                kind = ReviewKind.NEEDS_REVIEW,
                                reasons = outcome.reasons.ifEmpty { listOf("needs_review") },
                            )
                        }

                        TransactionAssembler.Outcome.Ignored -> {
                            ignored++
                            settledRawSmsIds += event.rawSmsId
                        }
                    }
                }
            }
        }

        val stillOpen = unresolvedTransfers.filter {
            !financialTransactionRepository.isRawSmsLinked(it.event.rawSmsId)
        }

        val pairs = TransactionMatcher.findMutuallyUniquePairs(stillOpen)
        val matchedEventIds = mutableSetOf<String>()
        val matchedRawSmsIds = mutableSetOf<String>()
        val failedPairs = mutableListOf<Pair<String, String>>()
        for (pair in pairs) {
            if (pair.outgoing.event.id in matchedEventIds ||
                pair.incoming.event.id in matchedEventIds
            ) {
                continue
            }
            if (scope != null &&
                pair.outgoing.event.rawSmsId !in scope.rawSmsIds &&
                pair.incoming.event.rawSmsId !in scope.rawSmsIds
            ) {
                continue
            }
            if (financialTransactionRepository.isRawSmsLinked(pair.outgoing.event.rawSmsId) ||
                financialTransactionRepository.isRawSmsLinked(pair.incoming.event.rawSmsId)
            ) {
                continue
            }

            val outSourceOwn = pair.outgoing.sourceOwnership
            val inDestOwn = pair.incoming.destinationOwnership
            when (
                val outcome = TransactionAssembler.assembleMatchedPair(
                    pair = pair,
                    outgoingSourceOwnership = outSourceOwn,
                    incomingDestinationOwnership = inDestOwn,
                    fallbackZone = zoneId,
                )
            ) {
                is TransactionAssembler.Outcome.Assembled -> {
                    when (persist(outcome.transaction, outcome.rawSmsIds, evidence, outcome.companions)) {
                        PersistOutcome.Saved -> {
                            matchedPairs++
                            matchedEventIds += pair.outgoing.event.id
                            matchedEventIds += pair.incoming.event.id
                            matchedRawSmsIds += pair.outgoing.event.rawSmsId
                            matchedRawSmsIds += pair.incoming.event.rawSmsId
                            settledRawSmsIds += pair.outgoing.event.rawSmsId
                            settledRawSmsIds += pair.incoming.event.rawSmsId
                            pendingMatch = (pendingMatch - 2).coerceAtLeast(0)
                        }

                        PersistOutcome.Already -> {
                            alreadyLinked += 2
                            settledRawSmsIds += pair.outgoing.event.rawSmsId
                            settledRawSmsIds += pair.incoming.event.rawSmsId
                        }

                        PersistOutcome.Failed -> {
                            failed++
                            failedRawSmsIds += pair.outgoing.event.rawSmsId
                            failedRawSmsIds += pair.incoming.event.rawSmsId
                            failedPairs += pair.outgoing.event.rawSmsId to pair.incoming.event.rawSmsId
                            // Pairing wins: neither leg may be posted alone as spending or income in this pass.
                            matchedEventIds += pair.outgoing.event.id
                            matchedEventIds += pair.incoming.event.id
                            matchedRawSmsIds += pair.outgoing.event.rawSmsId
                            matchedRawSmsIds += pair.incoming.event.rawSmsId
                        }
                    }
                }

                else -> Unit
            }
        }

        for (open in stillOpen) {
            if (scope != null && open.event.rawSmsId !in scope.rawSmsIds) continue
            if (open.event.rawSmsId in matchedRawSmsIds) continue
            if (financialTransactionRepository.isRawSmsLinked(open.event.rawSmsId)) continue
            val candidate = toOwnHostedAccount(open)
            val ownSource = ownAccountFromHolder?.ownSource(candidate.event, candidate.destinationOwnership)
            when (
                val unmatched = if (ownSource != null || isCashDeposit(candidate.event, candidate.destinationOwnership)) {
                    TransactionAssembler.assembleTransferFromOwnAccount(candidate, ownSource, zoneId)
                } else TransactionAssembler.assembleUnmatchedOwnedTransfer(
                    candidate = candidate,
                    pendingCounterparts = stillOpen.filter {
                        it.event.rawSmsId != candidate.event.rawSmsId
                    } + postedSingleLegCounterparts,
                    fallbackZone = zoneId,
                )
            ) {
                is TransactionAssembler.Outcome.Assembled -> {
                    when (persist(unmatched.transaction, unmatched.rawSmsIds, evidence, unmatched.companions)) {
                        PersistOutcome.Saved -> {
                            assembledSingle++
                            pendingMatch = (pendingMatch - 1).coerceAtLeast(0)
                            settledRawSmsIds += candidate.event.rawSmsId
                        }

                        PersistOutcome.Already -> {
                            alreadyLinked++
                            pendingMatch = (pendingMatch - 1).coerceAtLeast(0)
                            settledRawSmsIds += candidate.event.rawSmsId
                        }

                        PersistOutcome.Failed -> {
                            failed++
                            failedRawSmsIds += candidate.event.rawSmsId
                            reviewCandidates += ReconciliationReviewCandidate(
                                rawSmsId = candidate.event.rawSmsId,
                                kind = ReviewKind.PENDING_MATCH,
                                reasons = listOf("transfer_pending_match"),
                            )
                        }
                    }
                }

                else -> {
                    reviewCandidates += ReconciliationReviewCandidate(
                        rawSmsId = candidate.event.rawSmsId,
                        kind = ReviewKind.PENDING_MATCH,
                        reasons = listOf("transfer_pending_match"),
                    )
                }
            }
        }

        val upgraded = upgradeStaleExternalPairs(records, scope)
        matchedPairs += upgraded.matchedPairs
        assembledSingle += upgraded.assembledSingle
        alreadyLinked += upgraded.alreadyLinked
        failed += upgraded.failed
        failedRawSmsIds += upgraded.failedRawSmsIds
        settledRawSmsIds += upgraded.settledRawSmsIds

        // A pair save loses a race when another pass posted one leg first. If the stale-leg
        // upgrade above then joined both legs into one transaction, the pair is complete.
        for ((outgoing, incoming) in failedPairs) {
            val joined = financialTransactionRepository.findByRawSmsId(outgoing)?.id
            if (joined == null || joined != financialTransactionRepository.findByRawSmsId(incoming)?.id) continue
            if (outgoing in upgraded.failedRawSmsIds || incoming in upgraded.failedRawSmsIds) continue
            failed--
            failedRawSmsIds -= outgoing
            failedRawSmsIds -= incoming
            settledRawSmsIds += outgoing
            settledRawSmsIds += incoming
        }

        if (scope == null) {
            val fees = upgradeIncludedTransferFees(records)
            failed += fees.failed
            failedRawSmsIds += fees.failedRawSmsIds
        }

        if (scope == null) {
            val refunds = upgradeCreditCardRefunds(records)
            failed += refunds.failed
            failedRawSmsIds += refunds.failedRawSmsIds
            val hosted = upgradeTransfersToOwnHostedAccounts(records)
            failed += hosted.failed
            failedRawSmsIds += hosted.failedRawSmsIds
            val lenders = upgradeFinanceCompanyPayments(records)
            failed += lenders.failed
            failedRawSmsIds += lenders.failedRawSmsIds
        }
        var fromOwnAccounts = upgradeIncomeFromOwnAccounts(records)
        // An account added in this pass (above, or by the upgrade itself) also explains its older transfers,
        // wherever they are in the history.
        if ((ownAccountFromHolder?.addedCount ?: 0) != ownAccountsBefore) {
            fromOwnAccounts = upgradeIncomeFromOwnAccounts(
                loadByRawSmsIds(financialTransactionRepository.listRawSmsIdsForTransactions(
                    financialTransactionRepository.listByTypes(listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN)).map { it.id })),
            )
        }
        failed += fromOwnAccounts.failed
        failedRawSmsIds += fromOwnAccounts.failedRawSmsIds

        val healedLoans = upgradeStaleFeeFinancingInstallments(records, scope)
        assembledSingle += healedLoans.assembledSingle
        alreadyLinked += healedLoans.alreadyLinked
        failed += healedLoans.failed
        failedRawSmsIds += healedLoans.failedRawSmsIds
        settledRawSmsIds += healedLoans.settledRawSmsIds
        val sameOperation = mergeSameOperationNotices(records)
        failed += sameOperation.failed
        failedRawSmsIds += sameOperation.failedRawSmsIds
        val filled = joinWalletFills(records, wholeHistory = scope == null)
        failed += filled.failed
        failedRawSmsIds += filled.failedRawSmsIds
        reviewCandidates.removeAll { it.rawSmsId in settledRawSmsIds }
        if (scope == null) {
            val inside = upgradeDebitsInsideFinancing()
            failed += inside.failed
            failedRawSmsIds += inside.failedRawSmsIds
        }

        val summary = ReconciliationSummary(
            assembledSingle = assembledSingle,
            matchedPairs = matchedPairs,
            pendingMatch = pendingMatch,
            needsReview = needsReview,
            ignored = ignored,
            alreadyLinked = alreadyLinked,
            failed = failed,
        )
        return ReconciliationReport(
            summary = summary,
            reviewCandidates = reviewCandidates
                .groupBy { it.rawSmsId }
                .map { (_, group) ->
                    val first = group.first()
                    ReconciliationReviewCandidate(
                        rawSmsId = first.rawSmsId,
                        kind = first.kind,
                        reasons = group.flatMap { it.reasons }.distinct().sorted(),
                    )
                },
            settledRawSmsIds = settledRawSmsIds,
            failedRawSmsIds = failedRawSmsIds,
        )
    }

    /**
     * Replace a posted single leg when a counterpart is mutually unique under
     * [TransactionMatcher]: shared reference, intra-bank accounts, or the
     * unknown-destination suffix, inside the matcher time window.
     *
     * The posted leg may be an external transfer or a single-evidence self-transfer.
     * Amount, endpoint, and timestamp equality alone never joins two transactions.
     */
    private suspend fun upgradeStaleExternalPairs(
        records: List<ParsedEventRecord>,
        scope: AffectedScope? = null,
    ): UpgradePassResult {
        val parsedById = records.associateBy { it.event.id }
        val evidence = records.associateBy { it.event.rawSmsId }
        val outs: List<FinancialTransaction>
        val ins: List<FinancialTransaction>
        val singleLegSelfTransfers: List<FinancialTransaction>
        if (scope != null) {
            val loaded = loadStaleTransferTransactions(scope.transferWindows)
            outs = loaded.filter { it.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT }
            ins = loaded.filter { it.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN }
            singleLegSelfTransfers = loaded.filter { it.type == FinancialTransactionType.SELF_TRANSFER }
        } else {
            outs = financialTransactionRepository.listByTypes(
                listOf(FinancialTransactionType.EXTERNAL_TRANSFER_OUT),
            )
            ins = financialTransactionRepository.listByTypes(
                listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN),
            )
            singleLegSelfTransfers = financialTransactionRepository.listByTypes(
                listOf(FinancialTransactionType.SELF_TRANSFER),
            ).filter { it.linkedParsedEventIds.size == 1 }
        }
        if (outs.isEmpty() && ins.isEmpty() && singleLegSelfTransfers.isEmpty()) return UpgradePassResult()

        data class StaleLeg(
            val transaction: FinancialTransaction?,
            val event: ParsedEvent,
            val record: ParsedEventRecord?,
        )

        suspend fun staleLegs(
            transactions: List<FinancialTransaction>,
            family: MessageFamily,
        ): List<StaleLeg> =
            transactions.mapNotNull { transaction ->
                val event = transaction.linkedParsedEventIds
                    .mapNotNull { parsedById[it]?.event }
                    .firstOrNull { it.messageFamily == family }
                    ?: return@mapNotNull null
                val record = parsedById[event.id]
                if (!TransactionAssembler.isAutomationEligible(event, record?.automationConfirmed == true)) {
                    return@mapNotNull null
                }
                if (preservesExplicitUserDecision(event.rawSmsId)) return@mapNotNull null
                StaleLeg(
                    transaction = transaction,
                    event = event,
                    record = record,
                )
            }

        val unlinkedOutLegs = mutableListOf<StaleLeg>()
        val unlinkedInLegs = mutableListOf<StaleLeg>()
        for (record in records) {
            val event = record.event
            if (!event.messageFamily.isTransferFamily()) continue
            if (preservesExplicitUserDecision(event.rawSmsId)) continue
            if (!TransactionAssembler.isAutomationEligible(event, record.automationConfirmed)) continue
            if (financialTransactionRepository.isRawSmsLinked(event.rawSmsId)) continue
            val leg = StaleLeg(transaction = null, event = event, record = record)
            when (event.messageFamily) {
                MessageFamily.TRANSFER_OUT -> unlinkedOutLegs += leg
                MessageFamily.TRANSFER_IN -> unlinkedInLegs += leg
                else -> Unit
            }
        }

        val outLegs = (
            staleLegs(outs, MessageFamily.TRANSFER_OUT) +
                staleLegs(singleLegSelfTransfers, MessageFamily.TRANSFER_OUT) +
                unlinkedOutLegs
            )
            .associateBy { it.event.id }
            .values
            .toList()
        val inLegs = (
            staleLegs(ins, MessageFamily.TRANSFER_IN) +
                staleLegs(singleLegSelfTransfers, MessageFamily.TRANSFER_IN) +
                unlinkedInLegs
            )
            .associateBy { it.event.id }
            .values
            .toList()
        if (outLegs.isEmpty() || inLegs.isEmpty()) return UpgradePassResult()

        val outByEventId = outLegs.associateBy { it.event.id }
        val inByEventId = inLegs.associateBy { it.event.id }

        val candidates = buildList {
            for (leg in outLegs + inLegs) {
                val receivedAt = rawSmsRepository.getById(leg.event.rawSmsId)?.receivedAt
                    ?: leg.transaction?.occurredAt
                    ?: continue
                val sourceOwn = leg.event.sourceAccountRef?.let { ownershipResolver.resolveAccount(it) }
                    ?: OwnershipStatus.UNKNOWN
                val destOwn = leg.event.destinationAccountRef?.let { ownershipResolver.resolveAccount(it) }
                    ?: OwnershipStatus.UNKNOWN
                add(
                    TransferMatchCandidate(
                        event = leg.event,
                        transactionReference = leg.record?.details?.transactionReference,
                        occurredAtLocal = leg.record?.details?.occurredAtLocal,
                        receivedAt = receivedAt,
                        sourceOwnership = sourceOwn,
                        destinationOwnership = destOwn,
                        effectiveOccurredAt = TransactionTiming.effectiveOccurredAt(
                            event = leg.event,
                            occurredAtLocal = leg.record?.details?.occurredAtLocal,
                            receivedAt = receivedAt,
                            zoneId = zoneId,
                            persistedZoneId = leg.transaction?.occurredAtZone,
                        ),
                        transferFee = leg.record?.details?.transferFee,
                    ),
                )
            }
        }
        val pairs = TransactionMatcher.findMutuallyUniquePairs(candidates)
            .filter { pair ->
                pair.outgoing.sourceOwnership == OwnershipStatus.OWNED &&
                    pair.incoming.destinationOwnership == OwnershipStatus.OWNED
            }

        var matchedPairs = 0
        var assembledSingle = 0
        var alreadyLinked = 0
        var failed = 0
        val failedRawSmsIds = linkedSetOf<String>()
        val settledRawSmsIds = linkedSetOf<String>()

        for (pair in pairs) {
            val outLeg = outByEventId[pair.outgoing.event.id] ?: continue
            val inLeg = inByEventId[pair.incoming.event.id] ?: continue
            if (scope != null &&
                outLeg.event.rawSmsId !in scope.rawSmsIds &&
                inLeg.event.rawSmsId !in scope.rawSmsIds
            ) {
                continue
            }
            val hasStaleExternal =
                outLeg.transaction?.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT ||
                    inLeg.transaction?.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN
            val joinsSingleLegSelfTransfer = listOfNotNull(outLeg.transaction, inLeg.transaction)
                .any { posted ->
                    posted.type == FinancialTransactionType.SELF_TRANSFER &&
                        posted.linkedParsedEventIds.size == 1
                }
            if (!hasStaleExternal && !joinsSingleLegSelfTransfer) continue
            val sourceOwn = pair.outgoing.sourceOwnership
            val destOwn = pair.incoming.destinationOwnership
            val healZone = listOfNotNull(
                outLeg.transaction?.occurredAtZone,
                inLeg.transaction?.occurredAtZone,
            ).firstNotNullOfOrNull { stored ->
                runCatching { ZoneId.of(stored) }.getOrNull()
            } ?: zoneId

            when (
                val outcome = TransactionAssembler.assembleMatchedPair(
                    pair = pair,
                    outgoingSourceOwnership = sourceOwn,
                    incomingDestinationOwnership = destOwn,
                    fallbackZone = healZone,
                )
            ) {
                is TransactionAssembler.Outcome.Assembled -> {
                    val rawSmsIds = listOf(outLeg.event.rawSmsId, inLeg.event.rawSmsId)
                        .distinct()
                        .sorted()
                    when (upgradePersist(outcome.transaction, outcome.rawSmsIds, rawSmsIds, evidence, outcome.companions)) {
                        UpgradePersistOutcome.Saved -> {
                            matchedPairs++
                            assembledSingle++
                            settledRawSmsIds += rawSmsIds
                        }

                        UpgradePersistOutcome.Already -> {
                            alreadyLinked += 2
                            settledRawSmsIds += rawSmsIds
                        }

                        UpgradePersistOutcome.Kept -> Unit

                        UpgradePersistOutcome.Failed -> {
                            failed++
                            failedRawSmsIds += rawSmsIds
                        }
                    }
                }

                else -> {
                    failed++
                    failedRawSmsIds += outLeg.event.rawSmsId
                    failedRawSmsIds += inLeg.event.rawSmsId
                }
            }
        }

        return UpgradePassResult(
            matchedPairs = matchedPairs,
            assembledSingle = assembledSingle,
            alreadyLinked = alreadyLinked,
            failed = failed,
            failedRawSmsIds = failedRawSmsIds,
            settledRawSmsIds = settledRawSmsIds,
        )
    }

    private suspend fun upgradeStaleFeeFinancingInstallments(
        records: List<ParsedEventRecord>,
        scope: AffectedScope? = null,
    ): UpgradePassResult {
        val parsedById = records.associateBy { it.event.id }
        val evidence = records.associateBy { it.event.rawSmsId }
        val staleFees = if (scope != null) {
            records
                .filter { it.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT }
                .filter { it.event.rawSmsId in scope.rawSmsIds }
                .mapNotNull { financialTransactionRepository.findByRawSmsId(it.event.rawSmsId) }
                .filter { it.type == FinancialTransactionType.FEE }
                .distinctBy { it.id }
        } else {
            financialTransactionRepository.listAll().filter { transaction ->
                transaction.type == FinancialTransactionType.FEE &&
                    transaction.linkedParsedEventIds.any {
                        parsedById[it]?.event?.messageFamily == MessageFamily.FINANCING_INSTALLMENT
                    }
            }
        }
        if (staleFees.isEmpty()) return UpgradePassResult()

        var assembledSingle = 0
        var alreadyLinked = 0
        var failed = 0
        val failedRawSmsIds = linkedSetOf<String>()
        val settledRawSmsIds = linkedSetOf<String>()
        fun keepFee(rawSmsId: String) {
            alreadyLinked++
            settledRawSmsIds += rawSmsId
        }

        for (existing in staleFees) {
            val record = existing.linkedParsedEventIds
                .mapNotNull { parsedById[it] }
                .firstOrNull { it.event.messageFamily == MessageFamily.FINANCING_INSTALLMENT }
                ?: continue
            val event = record.event
            if(preservesExplicitUserDecision(event.rawSmsId)) {
                alreadyLinked++
                settledRawSmsIds += event.rawSmsId
                continue
            }
            if (!TransactionAssembler.isAutomationEligible(event, record.automationConfirmed)) continue
            val receivedAt = rawSmsRepository.getById(event.rawSmsId)?.receivedAt ?: existing.occurredAt
            val sourceOwn = event.sourceAccountRef?.let { ownershipResolver.resolveAccount(it) }
                ?: OwnershipStatus.UNKNOWN
            val destOwn = event.destinationAccountRef?.let { ownershipResolver.resolveAccount(it) }
                ?: OwnershipStatus.UNKNOWN
            val cardOwn = event.cardRef?.let { ownershipResolver.resolveCard(it) }
                ?: OwnershipStatus.UNKNOWN
            maybeAutoConfirmLoanOwnership(event, sourceOwn, record.details.loanType, record.automationConfirmed)
            val loanType = record.details.loanType
            val loanOwn = loanType?.let {
                ownershipResolver.resolveLoan(LoanReference(event.bank, it))
            } ?: OwnershipStatus.UNKNOWN
            val transactionOccurredAt = TransactionTiming.effectiveOccurredAt(
                event = event,
                occurredAtLocal = record.details.occurredAtLocal,
                receivedAt = receivedAt,
                zoneId = zoneId,
                persistedZoneId = existing.occurredAtZone,
            )
            val zone = TransactionTiming.zoneFor(event.bank, existing.occurredAtZone, zoneId)
            when (
                val outcome = TransactionAssembler.assembleSingle(
                    event = event,
                    receivedAt = receivedAt,
                    sourceOwnership = sourceOwn,
                    destinationOwnership = destOwn,
                    cardOwnership = cardOwn,
                    loanOwnership = loanOwn,
                    loanType = loanType,
                    transactionOccurredAt = transactionOccurredAt,
                    userConfirmed = record.automationConfirmed,
                    occurredAtZone = zone,
                )
            ) {
                is TransactionAssembler.Outcome.Assembled -> {
                    if (outcome.transaction.type != FinancialTransactionType.LOAN_REPAYMENT) {
                        keepFee(event.rawSmsId)
                        continue
                    }
                    // A plain transfer notice joined to it stays joined.
                    val healed = outcome.transaction.copy(id = existing.id,
                        linkedParsedEventIds = (outcome.transaction.linkedParsedEventIds + existing.linkedParsedEventIds).distinct())
                    val update = guardedWrite(listOf(event.rawSmsId), evidence) {
                        if (financialTransactionRepository.update(healed)) FinancialTransactionSaveResult.Saved
                        else FinancialTransactionSaveResult.Conflict(event.rawSmsId,"update_failed")
                    }
                    if (update == FinancialTransactionSaveResult.Saved) {
                        assembledSingle++
                        settledRawSmsIds += event.rawSmsId
                    } else {
                        failed++
                        failedRawSmsIds += event.rawSmsId
                    }
                }

                // Missing loan type, a source that is not owned, or an external loan: no repayment can be
                // built. The FEE row already counts as a repayment, so it is kept rather than failed forever.
                else -> keepFee(event.rawSmsId)
            }
        }

        return UpgradePassResult(
            assembledSingle = assembledSingle,
            alreadyLinked = alreadyLinked,
            failed = failed,
            failedRawSmsIds = failedRawSmsIds,
            settledRawSmsIds = settledRawSmsIds,
        )
    }

    /**
     * Incoming transfers posted as money from someone else before their sending account was known as the
     * owner's ([OwnAccountFromHolder]), or before a cash deposit stopped being income: each is re-saved under its
     * own id as a self-transfer (from that account, or from cash).
     * A row the user decided by hand, and a row whose sender is still unknown, stay as they are.
     */
    private suspend fun upgradeIncomeFromOwnAccounts(records: List<ParsedEventRecord>): UpgradePassResult {
        val finder = ownAccountFromHolder
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for (record in records) {
            val event = record.event
            if (event.messageFamily != MessageFamily.TRANSFER_IN) continue
            val posted = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: continue
            if (posted.type != FinancialTransactionType.EXTERNAL_TRANSFER_IN || posted.linkedParsedEventIds.size != 1) continue
            if (preservesExplicitUserDecision(event.rawSmsId)) continue
            val destinationOwnership = event.destinationAccountRef?.let { ownershipResolver.resolveAccount(it) } ?: continue
            val sourceId = if (isCashDeposit(event, destinationOwnership)) null else {
                val ownSource = finder?.ownSource(event, destinationOwnership) ?: continue
                FinancialContainerIdFactory.accountId(ownSource)?.takeIf { it != posted.destinationContainerId } ?: continue
            }
            val healed = posted.copy(type = FinancialTransactionType.SELF_TRANSFER, sourceContainerId = sourceId)
            if (!financialTransactionRepository.update(healed)) {
                failed++
                failedIds += event.rawSmsId
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /** Refunds of a credit card posted to a current account before [TransactionAssembler.refundDestination]: moved to the card. */
    private suspend fun upgradeCreditCardRefunds(records: List<ParsedEventRecord>): UpgradePassResult {
        val cards = cardRegistry ?: return UpgradePassResult()
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for (record in records) {
            val event = record.event
            val card = event.cardRef ?: continue
            if (event.messageFamily != MessageFamily.REFUND) continue
            val cardId = FinancialContainerIdFactory.cardId(card) ?: continue
            if (cards.get(card)?.cardType != com.baraa.masroof.domain.model.CardType.CREDIT) continue
            val posted = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: continue
            if (posted.type != FinancialTransactionType.REFUND || posted.destinationContainerId == cardId) continue
            if (preservesExplicitUserDecision(event.rawSmsId)) continue
            if (!financialTransactionRepository.update(posted.copy(destinationContainerId = cardId))) {
                failed++
                failedIds += event.rawSmsId
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /**
     * The owner's account behind a transfer out «عبر» a bank that only hosts its IBAN: the IBAN's last digits are the
     * digits of the owner's account in a bank [TransactionMatcher.banksHostedBy] lists. Null for every other transfer.
     */
    private suspend fun ownHostedAccount(event: ParsedEvent): AccountReference? {
        if (event.messageFamily != MessageFamily.TRANSFER_OUT) return null
        val stated = event.destinationAccountRef ?: return null
        val digits = stated.maskedNumber?.filter(Char::isDigit).orEmpty()
        if (digits.length < HOSTED_SUFFIX_DIGITS) return null
        for (bank in TransactionMatcher.banksHostedBy(stated.bank)) {
            for (masked in listOfNotNull(digits, stated.maskedNumber?.trim()).distinct()) {
                val reference = AccountReference(bank, masked)
                if (ownershipResolver.resolveAccount(reference) == OwnershipStatus.OWNED) return reference
            }
        }
        return null
    }

    /** A transfer that went to the owner's own hosted account is a move between own accounts, with or without its second message. */
    private suspend fun toOwnHostedAccount(candidate: TransferMatchCandidate): TransferMatchCandidate {
        if (candidate.sourceOwnership != OwnershipStatus.OWNED || candidate.destinationOwnership != OwnershipStatus.UNKNOWN) return candidate
        val own = ownHostedAccount(candidate.event) ?: return candidate
        return candidate.copy(event = candidate.event.copy(destinationAccountRef = own), destinationOwnership = OwnershipStatus.OWNED)
    }

    /** Transfers posted as money to someone else before [ownHostedAccount]: re-saved under their own id as own transfers. */
    private suspend fun upgradeTransfersToOwnHostedAccounts(records: List<ParsedEventRecord>): UpgradePassResult {
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for (record in records) {
            val event = record.event
            if (event.messageFamily != MessageFamily.TRANSFER_OUT) continue
            if (TransactionMatcher.banksHostedBy(event.destinationAccountRef?.bank ?: continue).isEmpty()) continue
            val own = ownHostedAccount(event) ?: continue
            val destinationId = FinancialContainerIdFactory.accountId(own) ?: continue
            val posted = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: continue
            if (posted.type != FinancialTransactionType.EXTERNAL_TRANSFER_OUT || posted.linkedParsedEventIds.size != 1) continue
            if (posted.sourceContainerId == null || posted.sourceContainerId == destinationId) continue
            if (preservesExplicitUserDecision(event.rawSmsId)) continue
            val healed = posted.copy(type = FinancialTransactionType.SELF_TRANSFER, destinationContainerId = destinationId)
            if (!financialTransactionRepository.update(healed)) {
                failed++
                failedIds += event.rawSmsId
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /**
     * What a finance company sent the owner and an older version posted as income: the financing itself. It runs with every
     * pass, so it reads only the incoming transfers that name one. Returns how many changed.
     */
    suspend fun correctMoneyFromLenders(): Int {
        if (!correctsFunding()) return 0
        val named = financialTransactionRepository.listByTypes(listOf(FinancialTransactionType.EXTERNAL_TRANSFER_IN)).filter { FinanceCompanyPolicy.asFunding(it) != it }
        if (named.isEmpty()) return 0
        upgradeFinanceCompanyPayments(loadByRawSmsIds(named.flatMap { financialTransactionRepository.listRawSmsIds(it.id) }))
        return named.count { financialTransactionRepository.getById(it.id)?.type == FinancialTransactionType.ADJUSTMENT }
    }

    /** Money to or from a finance company posted before [FinanceCompanyPolicy] knew it: re-saved as a commitment payment, or as the financing itself. */
    private suspend fun upgradeFinanceCompanyPayments(records: List<ParsedEventRecord>): UpgradePassResult {
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for (record in records) {
            val event = record.event
            if (event.messageFamily != MessageFamily.PURCHASE && event.messageFamily != MessageFamily.BILL_PAYMENT &&
                event.messageFamily != MessageFamily.TRANSFER_OUT && event.messageFamily != MessageFamily.TRANSFER_IN) continue
            val names = listOfNotNull(event.merchant, event.counterparty, record.details.biller)
            if (names.none(FinanceCompanyPolicy::isFinanceCompany)) continue
            val posted = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: continue
            if (posted.linkedParsedEventIds.size != 1) continue
            val healed = FinanceCompanyPolicy.classify(posted, listOfNotNull(record.details.biller),
                salary = SalaryIncomeHeuristics.isSalaryIncome(posted, mapOf(event.id to record)) || !correctsFunding())
            if (healed == posted || preservesExplicitUserDecision(event.rawSmsId)) continue
            if (!financialTransactionRepository.update(healed)) {
                failed++
                failedIds += event.rawSmsId
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /**
     * One debit the bank reports twice: a plain «outgoing transfer» with no beneficiary, then within minutes the
     * same amount from the same account as an installment or a fee. Both were posted, so the money left twice.
     * The specific notice stands for the operation: the plain transfer's message joins it and its own row goes.
     * Only a mutually unique pair joins (each has one counterpart in the window); a row the user decided by hand,
     * a transfer that names where the money went, and a row with more than one message are left alone.
     */
    private suspend fun mergeSameOperationNotices(records: List<ParsedEventRecord>): UpgradePassResult {
        val anchors = records.filter { it.event.messageFamily in SAME_OPERATION_SPECIFIC || it.event.messageFamily == MessageFamily.TRANSFER_OUT }
        if (anchors.isEmpty()) return UpgradePassResult()
        val known = records.associateBy { it.event.rawSmsId }.toMutableMap()
        suspend fun soleRecord(row: FinancialTransaction): ParsedEventRecord? {
            if (row.linkedParsedEventIds.size != 1) return null
            val raw = financialTransactionRepository.listRawSmsIds(row.id).singleOrNull() ?: return null
            return known[raw] ?: loadByRawSmsIds(listOf(raw)).singleOrNull()?.also { known[raw] = it }
        }
        suspend fun specific(row: FinancialTransaction): ParsedEventRecord? {
            if (row.sourceContainerId == null) return null
            if (row.type != FinancialTransactionType.LOAN_REPAYMENT && row.type != FinancialTransactionType.FEE &&
                FinanceCompanyPolicy.insideOriginalType(row) == null) return null
            return soleRecord(row)?.takeIf { it.event.messageFamily in SAME_OPERATION_SPECIFIC }
        }
        suspend fun plainTransfer(row: FinancialTransaction): ParsedEventRecord? {
            if (row.type != FinancialTransactionType.EXTERNAL_TRANSFER_OUT || row.sourceContainerId == null || row.destinationContainerId != null) return null
            return soleRecord(row)?.takeIf { it.event.messageFamily == MessageFamily.TRANSFER_OUT && it.event.destinationAccountRef == null &&
                // A name is where the money went, even without an account number: that is a transfer to a person.
                it.event.counterparty.isNullOrBlank() && joins.allowed(it.event.rawSmsId) }
        }
        suspend fun counterparts(row: FinancialTransaction, wantSpecific: Boolean): List<Pair<FinancialTransaction, ParsedEventRecord>> =
            financialTransactionRepository.listOccurredBetween(row.occurredAt.minus(SAME_OPERATION_WINDOW), row.occurredAt.plus(SAME_OPERATION_WINDOW).plusMillis(1))
                .filter { it.id != row.id && it.sourceContainerId == row.sourceContainerId && it.amount == row.amount }
                .mapNotNull { other -> (if (wantSpecific) specific(other) else plainTransfer(other))?.let { other to it } }

        val pairs = linkedMapOf<String, Triple<FinancialTransaction, FinancialTransaction, List<ParsedEventRecord>>>()
        for (anchor in anchors) {
            val row = financialTransactionRepository.findByRawSmsId(anchor.event.rawSmsId) ?: continue
            val (keep, drop) = when {
                specific(row) != null -> counterparts(row, wantSpecific = false).singleOrNull()?.let { row to it.first } ?: continue
                plainTransfer(row) != null -> counterparts(row, wantSpecific = true).singleOrNull()?.let { it.first to row } ?: continue
                else -> continue
            }
            // Mutually unique: the transfer has no other installment or fee to belong to either.
            if (counterparts(drop, wantSpecific = true).singleOrNull()?.first?.id != keep.id) continue
            val keepRecord = specific(keep) ?: continue
            val dropRecord = plainTransfer(drop) ?: continue
            if (keepRecord.event.bank != dropRecord.event.bank) continue
            pairs[keep.id] = Triple(keep, drop, listOf(keepRecord, dropRecord))
        }
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for ((keep, drop, legs) in pairs.values) {
            val rawIds = legs.map { it.event.rawSmsId }
            if (rawIds.any { preservesExplicitUserDecision(it) }) continue
            joins.beforeJoin(keep, legs[1].event)
            val merged = keep.copy(linkedParsedEventIds = (keep.linkedParsedEventIds + drop.linkedParsedEventIds).distinct())
            val evidence = legs.associateBy { it.event.rawSmsId }
            val result = guardedWrite(rawIds, evidence, postedLegs = rawIds.toSet()) {
                financialTransactionRepository.replaceExclusiveStaleLinks(merged, rawIds, listOf(legs[1].event.rawSmsId))
            }
            if (result is FinancialTransactionSaveResult.Conflict) {
                failed++
                failedIds += rawIds
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /**
     * A wallet filled from the owner's own card in another bank reports twice: the wallet says money came from card
     * ••1234, and that card's bank says a purchase. Counted apart, the filling is spending and then so is everything
     * the wallet pays. The two join as one move from the card to the wallet when the wallet's message names the last
     * digits of the very card that paid, for the same amount within minutes, and each fits no other.
     */
    private suspend fun joinWalletFills(records: List<ParsedEventRecord>, wholeHistory: Boolean): UpgradePassResult {
        suspend fun fill(row: FinancialTransaction): Pair<ParsedEventRecord, String>? {
            if (row.type != FinancialTransactionType.SELF_TRANSFER || row.sourceContainerId != null || row.linkedParsedEventIds.size != 1) return null
            val raw = financialTransactionRepository.listRawSmsIds(row.id).singleOrNull() ?: return null
            val card = CashDepositPolicy.fillingCard(rawSmsRepository.getById(raw)?.body) ?: return null
            return loadByRawSmsIds(listOf(raw)).singleOrNull()?.let { it to card }
        }
        // The message says which card paid; the row may sit on the account behind it when the message names both.
        suspend fun paidBy(row: FinancialTransaction, card: String): ParsedEventRecord? {
            if (row.type != FinancialTransactionType.EXPENSE || row.linkedParsedEventIds.size != 1 || row.categoryId != null) return null
            val raw = financialTransactionRepository.listRawSmsIds(row.id).singleOrNull() ?: return null
            return loadByRawSmsIds(listOf(raw)).singleOrNull()?.takeIf { it.event.cardRef?.last4 == card }
        }
        suspend fun near(row: FinancialTransaction) = financialTransactionRepository
            .listOccurredBetween(row.occurredAt.minus(SAME_OPERATION_WINDOW), row.occurredAt.plus(SAME_OPERATION_WINDOW).plusMillis(1))
            .filter { it.id != row.id && it.amount == row.amount }
        val fills = linkedMapOf<String, Triple<FinancialTransaction, ParsedEventRecord, String>>()
        for (record in records) {
            val row = financialTransactionRepository.findByRawSmsId(record.event.rawSmsId) ?: continue
            // Either message may come first, so a new purchase looks for the wallet's message beside it too; over the
            // whole history every wallet message is here already.
            val rows = when {
                record.event.messageFamily == MessageFamily.TRANSFER_IN -> listOf(row)
                !wholeHistory && record.event.messageFamily == MessageFamily.PURCHASE && row.type == FinancialTransactionType.EXPENSE &&
                    record.event.cardRef != null ->
                    near(row).filter { it.type == FinancialTransactionType.SELF_TRANSFER && it.sourceContainerId == null }
                else -> continue
            }
            for (candidate in rows) if (candidate.id !in fills) fill(candidate)?.let { (leg, card) -> fills[candidate.id] = Triple(candidate, leg, card) }
        }
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for ((row, leg, card) in fills.values) {
            val (purchase, paid) = near(row).mapNotNull { other -> paidBy(other, card)?.let { other to it } }.singleOrNull() ?: continue
            if (near(purchase).count { other -> fill(other)?.second == card } != 1) continue
            if (paid.event.bank.id.equals(FinancialContainerIdParser.accountBankId(row.destinationContainerId), ignoreCase = true)) continue
            val purchaseRaw = paid.event.rawSmsId
            val rawIds = listOf(leg.event.rawSmsId, purchaseRaw)
            if (rawIds.any { preservesExplicitUserDecision(it) } || !joins.allowed(purchaseRaw)) continue
            joins.beforeJoin(row, paid.event)
            val joined = row.copy(sourceContainerId = purchase.sourceContainerId,
                linkedParsedEventIds = (row.linkedParsedEventIds + purchase.linkedParsedEventIds).distinct())
            val result = guardedWrite(rawIds, listOf(leg, paid).associateBy { it.event.rawSmsId }, postedLegs = rawIds.toSet()) {
                financialTransactionRepository.replaceExclusiveStaleLinks(joined, rawIds, listOf(purchaseRaw))
            }
            if (result is FinancialTransactionSaveResult.Conflict) {
                failed++
                failedIds += rawIds
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /**
     * Installments and fees debited inside a financing account from money an earlier payment already put there
     * ([LiabilityFundingLedger]): marked so they count nowhere. The whole history is worked out again each time, so
     * a mark comes off when the payment behind it is gone. A row the user decided by hand is left alone.
     */
    private suspend fun upgradeDebitsInsideFinancing(): UpgradePassResult {
        val rows = financialTransactionRepository.listByTypes(
            listOf(FinancialTransactionType.LOAN_REPAYMENT, FinancialTransactionType.FEE, FinancialTransactionType.ADJUSTMENT),
        )
        fun loanBank(id: String?): String? = id?.takeIf { it.startsWith("loan:") }?.split(':')?.getOrNull(1)
        fun containerBank(id: String?): String? =
            FinancialContainerIdParser.accountBankId(id) ?: FinancialContainerIdParser.cardBankId(id)
        val funding = rows.filter { row ->
            val bank = loanBank(row.destinationContainerId)
            row.type == FinancialTransactionType.LOAN_REPAYMENT && bank != null && row.sourceContainerId != null &&
                !containerBank(row.sourceContainerId).equals(bank, ignoreCase = true)
        }
        // Marks left by a payment that is no longer one still have to come off.
        if (funding.isEmpty() && rows.none { FinanceCompanyPolicy.insideOriginalType(it) != null }) return UpgradePassResult()
        val fundingIds = funding.mapTo(hashSetOf()) { it.id }
        val candidates = rows.filter { row ->
            row.id !in fundingIds && row.linkedParsedEventIds.size in 1..2 &&
                (row.type != FinancialTransactionType.ADJUSTMENT || FinanceCompanyPolicy.insideOriginalType(row) != null)
        }
        val recordsByEvent = loadByRawSmsIds(financialTransactionRepository.listRawSmsIdsForTransactions(candidates.map { it.id }))
            .associateBy { it.event.id }
        val fundedBanks = funding.mapNotNullTo(hashSetOf()) { loanBank(it.destinationContainerId) }
        val debits = candidates.mapNotNull { row ->
            val legs = row.linkedParsedEventIds.map { recordsByEvent[it] ?: return@mapNotNull null }
            // Two messages only when one is the plain transfer notice [mergeSameOperationNotices] joined to it.
            if (legs.size == 2 && legs.none { it.event.messageFamily == MessageFamily.TRANSFER_OUT }) return@mapNotNull null
            val record = legs.firstOrNull { it.event.messageFamily != MessageFamily.TRANSFER_OUT } ?: return@mapNotNull null
            val family = record.event.messageFamily
            if (family != MessageFamily.FINANCING_INSTALLMENT && family != MessageFamily.FEE) return@mapNotNull null
            val bank = record.event.bank.id
            if (bank !in fundedBanks && FinanceCompanyPolicy.insideOriginalType(row) == null) return@mapNotNull null
            val sourceBank = containerBank(row.sourceContainerId)
            if (sourceBank != null && !sourceBank.equals(bank, ignoreCase = true)) return@mapNotNull null
            Triple(row, record, bank)
        }
        fun movement(row: FinancialTransaction, bank: String, isFunding: Boolean) = LiabilityMovement(
            id = row.id, bankId = bank, day = row.occurredAt.atZone(zoneId).toLocalDate(), at = row.occurredAt,
            amount = row.amount.amount, funding = isFunding,
        )
        val covered = LiabilityFundingLedger.coveredDebits(
            funding.filter { it.amount.currency == Currency.SAR }.map { movement(it, requireNotNull(loanBank(it.destinationContainerId)), true) } +
                debits.filter { it.first.amount.currency == Currency.SAR }.map { (row, _, bank) -> movement(row, bank, false) },
        )
        var failed = 0
        val failedIds = linkedSetOf<String>()
        for ((row, record, _) in debits) {
            val marked = FinanceCompanyPolicy.insideOriginalType(row) != null
            val healed = when {
                row.id in covered && !marked -> FinanceCompanyPolicy.markInside(row)
                row.id !in covered && marked -> FinanceCompanyPolicy.unmarkInside(row)
                else -> continue
            }
            if (preservesExplicitUserDecision(record.event.rawSmsId)) continue
            if (!financialTransactionRepository.update(healed)) {
                failed++
                failedIds += record.event.rawSmsId
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    /** Cash put into the owner's own account ([CashDepositPolicy]): the message names no sender and its title says so. */
    private suspend fun isCashDeposit(event: ParsedEvent, destinationOwnership: OwnershipStatus): Boolean =
        event.messageFamily == MessageFamily.TRANSFER_IN && event.sourceAccountRef == null &&
            destinationOwnership == OwnershipStatus.OWNED &&
            CashDepositPolicy.isCashDeposit(rawSmsRepository.getById(event.rawSmsId)?.body)

    private enum class UpgradePersistOutcome { Saved, Already, Kept, Failed }

    private companion object {
        /** [com.baraa.masroof.application.interpretation.AutomaticInterpretationWriteGuard] refusals of outdated evidence. */
        val STALE_EVIDENCE_REFUSALS = setOf("stale_family_inference", "stale_pattern_definition")
        /** An IBAN's last digits name an account only when at least this many are written. */
        const val HOSTED_SUFFIX_DIGITS = 4
        /** The bank's two notices of one debit arrive within this of each other (measured: up to a quarter hour). */
        val SAME_OPERATION_WINDOW: java.time.Duration = java.time.Duration.ofMinutes(20)
        val SAME_OPERATION_SPECIFIC = setOf(MessageFamily.FINANCING_INSTALLMENT, MessageFamily.FEE)
    }

    private suspend fun upgradePersist(
        transaction: FinancialTransaction,
        rawSmsIds: List<String>,
        staleRawSmsIds: List<String>,
        evidence: Map<String,ParsedEventRecord>,
        companions: List<FinancialTransaction> = emptyList(),
    ): UpgradePersistOutcome {
        when (persist(transaction, rawSmsIds, evidence, companions)) {
            PersistOutcome.Saved -> return UpgradePersistOutcome.Saved
            PersistOutcome.Already -> return UpgradePersistOutcome.Already
            PersistOutcome.Failed -> Unit
        }

        return when (
            // The posted legs being replaced keep their stored, already authorized facts.
            val result = guardedWrite(rawSmsIds, evidence, postedLegs = staleRawSmsIds.toSet()) {
                if (companions.isEmpty()) financialTransactionRepository.replaceExclusiveStaleLinks(transaction, rawSmsIds, staleRawSmsIds)
                else financialTransactionRepository.replaceExclusiveStaleLinks(transaction, rawSmsIds, staleRawSmsIds, companions)
            }
        ) {
            FinancialTransactionSaveResult.Saved -> UpgradePersistOutcome.Saved
            FinancialTransactionSaveResult.AlreadyExists -> UpgradePersistOutcome.Already
            is FinancialTransactionSaveResult.Conflict ->
                // Evidence read by an older definition may not authorize a new included-fee join;
                // the posted legs stay as they are instead of blocking maintenance.
                if (companions.isNotEmpty() && result.existingTransactionId in STALE_EVIDENCE_REFUSALS) UpgradePersistOutcome.Kept
                else UpgradePersistOutcome.Failed
        }
    }

    /**
     * Posted SNB transfers saved before [BankTransferFeePolicy]: a pair's fee companion
     * still at the bare 0.25/0.50, or a lone transfer still holding its fee inside the
     * amount. Each is re-saved under the same id with the fee the bank kept. Rows already
     * carrying that fee, and every other bank, are left alone.
     */
    private suspend fun upgradeIncludedTransferFees(records: List<ParsedEventRecord>): UpgradePassResult {
        val byEventId = records.associateBy { it.event.id }
        val evidence = records.associateBy { it.event.rawSmsId }
        var failed = 0
        val failedIds = mutableSetOf<String>()
        val transfers = financialTransactionRepository.listByTypes(
            listOf(FinancialTransactionType.SELF_TRANSFER, FinancialTransactionType.EXTERNAL_TRANSFER_OUT),
        )
        for (tx in transfers) {
            val legs = tx.linkedParsedEventIds.mapNotNull { byEventId[it] }
            val outgoing = legs.firstOrNull { it.event.messageFamily == MessageFamily.TRANSFER_OUT }?.event ?: continue
            if (outgoing.bank != BankTransferFeePolicy.BANK_SNB) continue
            val companionId = TransactionAssembler.feeCompanionId(tx.id)
            val companion = financialTransactionRepository.getById(companionId)
            val upgraded: Pair<FinancialTransaction, Money>? = when {
                companion != null && BankTransferFeePolicy.isBareFee(companion.amount) ->
                    tx to BankTransferFeePolicy.chargedFee(outgoing.bank, companion.amount)
                tx.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT && legs.size == 1 && tx.amount == outgoing.amount ->
                    BankTransferFeePolicy.includedFee(outgoing)?.let { included ->
                        tx.copy(amount = tx.amount - included) to BankTransferFeePolicy.chargedFee(outgoing.bank, included)
                    }
                else -> null
            }
            val (transfer, fee) = upgraded ?: continue
            val feeRow = FinancialTransaction(
                id = companionId, type = FinancialTransactionType.FEE, amount = fee, occurredAt = transfer.occurredAt,
                sourceContainerId = transfer.sourceContainerId, destinationContainerId = null, merchant = null,
                counterparty = transfer.counterparty, categoryId = null, linkedParsedEventIds = emptyList(),
                occurredAtZone = transfer.occurredAtZone,
            )
            val rawSmsIds = financialTransactionRepository.listRawSmsIds(tx.id)
            if (persist(transfer, rawSmsIds, evidence, listOf(feeRow)) == PersistOutcome.Failed) {
                failed++
                failedIds += rawSmsIds
            }
        }
        return UpgradePassResult(failed = failed, failedRawSmsIds = failedIds)
    }

    private data class UpgradePassResult(
        val matchedPairs: Int = 0,
        val assembledSingle: Int = 0,
        val alreadyLinked: Int = 0,
        val failed: Int = 0,
        val failedRawSmsIds: Set<String> = emptySet(),
        val settledRawSmsIds: Set<String> = emptySet(),
    )

    private suspend fun persist(
        transaction: FinancialTransaction,
        rawSmsIds: List<String>,
        evidence: Map<String,ParsedEventRecord>,
        companions: List<FinancialTransaction> = emptyList(),
    ): PersistOutcome =
        when (guardedWrite(rawSmsIds, evidence) {
            val confirmed = confirmedLoanPayments?.attribute(transaction, rawSmsIds.map { evidence.getValue(it) }) ?: transaction
            // Money to a finance company settles a commitment, whichever account or card paid it; money from one is no income.
            val told = rawSmsIds.mapNotNull(evidence::get)
            val attributed = FinanceCompanyPolicy.classify(confirmed, told.mapNotNull { it.details.biller },
                SalaryIncomeHeuristics.isSalaryIncome(confirmed, told.associateBy { it.event.id }))
            if (companions.isEmpty()) financialTransactionRepository.save(attributed, rawSmsIds)
            else financialTransactionRepository.save(attributed, rawSmsIds, companions)
        }) {
            FinancialTransactionSaveResult.Saved -> PersistOutcome.Saved
            FinancialTransactionSaveResult.AlreadyExists -> PersistOutcome.Already
            is FinancialTransactionSaveResult.Conflict -> PersistOutcome.Failed
        }

    private suspend fun guardedWrite(ids: List<String>, evidence: Map<String,ParsedEventRecord>, postedLegs: Set<String> = emptySet(),
        write: suspend () -> FinancialTransactionSaveResult): FinancialTransactionSaveResult {
        val guard = automaticWrite ?: return write()
        val missing = ids.firstOrNull { it !in evidence }
        if(missing != null) return FinancialTransactionSaveResult.Conflict(missing,"missing_evidence_snapshot")
        return guard(ids.map { evidence.getValue(it) }, postedLegs, write)
    }

    private data class LegacyReleaseResult(
        val releasedRawSmsIds: Set<String> = emptySet(),
        val skippedRawSmsIds: Set<String> = emptySet(),
        val failedCount: Int = 0,
        val failedRawSmsIds: Set<String> = emptySet(),
    )

    /**
     * Pre-M1 assemblers posted each owned-owned transfer SMS as its own
     * self-transfer. Upgrade-only: uniquely pairable legs stay for
     * [upgradeStaleExternalPairs], and irreducibly ambiguous exclusive legs are
     * unlinked so the following reconcile can put them in PENDING_MATCH.
     *
     * A false delete is rechecked. A protected, shared, or already-settled row is
     * a skip. A row that still needs release counts as a failure. Explicit user
     * resolutions, two-evidence self-transfers, and lone legs are not touched.
     */
    private suspend fun releaseAmbiguousPostedSelfTransfers(
        records: List<ParsedEventRecord>,
    ): LegacyReleaseResult {
        val postedSingleLeg = mutableListOf<ParsedEventRecord>()
        val skipped = linkedSetOf<String>()
        val postedZones = mutableMapOf<String, String?>()
        for (record in records) {
            val event = record.event
            if (!event.messageFamily.isTransferFamily()) continue
            val linked = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: continue
            postedZones[event.rawSmsId] = linked.occurredAtZone
            if (linked.type != FinancialTransactionType.SELF_TRANSFER) continue
            if (linked.linkedParsedEventIds.size != 1) continue
            if (shouldProtectFromAutomaticUnlink(event.rawSmsId)) {
                skipped += event.rawSmsId
                continue
            }
            postedSingleLeg += record
        }
        if (postedSingleLeg.isEmpty()) {
            return LegacyReleaseResult(skippedRawSmsIds = skipped)
        }

        val candidates = records.mapNotNull { transferCandidateFor(it, postedZones[it.event.rawSmsId]) }
        if (candidates.isEmpty()) return LegacyReleaseResult(skippedRawSmsIds = skipped)
        val uniquelyPairedEventIds = TransactionMatcher.findMutuallyUniquePairs(candidates)
            .flatMap { pair -> listOf(pair.outgoing.event.id, pair.incoming.event.id) }
            .toSet()

        val released = linkedSetOf<String>()
        val failedRawSmsIds = linkedSetOf<String>()
        var failed = 0
        for (record in postedSingleLeg) {
            val event = record.event
            if (event.id in uniquelyPairedEventIds) continue
            val candidate = candidates.firstOrNull { it.event.id == event.id } ?: continue
            if (!TransactionMatcher.hasPendingIntraBankCounterpart(candidate, candidates)) continue
            val deleted = try {
                financialTransactionRepository.deleteIfExclusiveRawSmsLink(event.rawSmsId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
                failedRawSmsIds += event.rawSmsId
                continue
            }
            if (deleted) {
                released += event.rawSmsId
            } else if (ambiguousReleaseStillRequired(event.rawSmsId)) {
                failed++
                failedRawSmsIds += event.rawSmsId
            } else {
                skipped += event.rawSmsId
            }
        }
        return LegacyReleaseResult(
            releasedRawSmsIds = released,
            skippedRawSmsIds = skipped,
            failedCount = failed,
            failedRawSmsIds = failedRawSmsIds,
        )
    }

    /**
     * True when an exclusive single-leg self-transfer is still posted after a
     * delete that returned false. Shared links and rows that already moved are skips.
     */
    private suspend fun ambiguousReleaseStillRequired(rawSmsId: String): Boolean {
        if (shouldProtectFromAutomaticUnlink(rawSmsId)) return false
        val linked = financialTransactionRepository.findByRawSmsId(rawSmsId) ?: return false
        if (linked.type != FinancialTransactionType.SELF_TRANSFER) return false
        if (linked.linkedParsedEventIds.size != 1) return false
        return financialTransactionRepository.listRawSmsIds(linked.id).size == 1
    }

    /**
     * A resolved user choice is left as stored. Automatic reconcile and legacy
     * repair must not delete, unlink, re-pair, or replace that SMS.
     */
    private suspend fun preservesExplicitUserDecision(rawSmsId: String): Boolean {
        if (heldByStatement(rawSmsId)) return true
        val review = reviewRepository?.findByRawSmsId(rawSmsId) ?: return false
        if (review.status != ReviewStatus.RESOLVED) return false
        return when (review.resolutionKind) {
            ReviewResolutionKind.USER_NON_FINANCIAL,
            ReviewResolutionKind.USER_EXTERNAL_TRANSFER,
            ReviewResolutionKind.USER_FINANCIAL_TYPE,
            ReviewResolutionKind.USER_SELF_TRANSFER_PAIR,
            ReviewResolutionKind.USER_CORRECTION,
            -> true
            else -> false
        }
    }

    private suspend fun shouldProtectFromAutomaticUnlink(rawSmsId: String): Boolean =
        preservesExplicitUserDecision(rawSmsId)

    private suspend fun observeUnlinkedTransfer(record: ParsedEventRecord): TransferMatchCandidate? {
        if (financialTransactionRepository.isRawSmsLinked(record.event.rawSmsId)) return null
        return transferCandidateFor(record)
    }

    private suspend fun transferCandidateFor(
        record: ParsedEventRecord,
        persistedZoneId: String? = null,
    ): TransferMatchCandidate? {
        val event = record.event
        if (!event.messageFamily.isTransferFamily()) return null
        var userConfirmed = record.automationConfirmed
        if (reviewRepository != null) {
            val review = reviewRepository.findByRawSmsId(event.rawSmsId)
            if (review?.status == ReviewStatus.RESOLVED &&
                review.resolutionKind == ReviewResolutionKind.USER_NON_FINANCIAL
            ) {
                return null
            }
            if (review?.resolutionKind == ReviewResolutionKind.USER_FINANCIAL_TYPE) {
                userConfirmed = true
            }
        }
        if (!TransactionAssembler.isAutomationEligible(event, userConfirmed)) return null
        val receivedAt = rawSmsRepository.getById(event.rawSmsId)?.receivedAt ?: return null
        val sourceOwn = event.sourceAccountRef?.let { ownershipResolver.resolveAccount(it) }
            ?: OwnershipStatus.UNKNOWN
        val destOwn = event.destinationAccountRef?.let { ownershipResolver.resolveAccount(it) }
            ?: OwnershipStatus.UNKNOWN
        return TransferMatchCandidate(
            event = event,
            transactionReference = record.details.transactionReference,
            occurredAtLocal = record.details.occurredAtLocal,
            receivedAt = receivedAt,
            sourceOwnership = sourceOwn,
            destinationOwnership = destOwn,
            effectiveOccurredAt = TransactionTiming.effectiveOccurredAt(
                event = event,
                occurredAtLocal = record.details.occurredAtLocal,
                receivedAt = receivedAt,
                zoneId = zoneId,
                persistedZoneId = persistedZoneId,
            ),
            transferFee = record.details.transferFee,
        )
    }

    private suspend fun shouldReleaseStaleSelfTransferLink(
        record: ParsedEventRecord,
    ): Boolean {
        val event = record.event
        if (event.messageFamily != MessageFamily.TRANSFER_IN &&
            event.messageFamily != MessageFamily.TRANSFER_OUT
        ) {
            return false
        }
        if (preservesExplicitUserDecision(event.rawSmsId)) return false
        val linked = financialTransactionRepository.findByRawSmsId(event.rawSmsId) ?: return false
        if (linked.type != FinancialTransactionType.SELF_TRANSFER) return false
        val receivedAt = rawSmsRepository.getById(event.rawSmsId)?.receivedAt ?: return false
        val expectedAt = TransactionTiming.effectiveOccurredAt(
            event = event,
            occurredAtLocal = record.details.occurredAtLocal,
            receivedAt = receivedAt,
            zoneId = zoneId,
            persistedZoneId = linked.occurredAtZone,
        )
        if (linked.linkedParsedEventIds.size < 2) return linked.occurredAt != expectedAt
        // A pair carries one leg's time; a leg outside the pairing window was merged onto another movement.
        return java.time.Duration.between(linked.occurredAt, expectedAt).abs() > TransactionMatcher.windowFor(record.details.transactionReference) &&
            !joins.stands(event.rawSmsId)
    }

    /**
     * Legacy cleanup only: a transaction linked to a message the parser now
     * calls informational is removed. Financial and [MessageFamily.UNKNOWN]
     * families are never dropped because of SMS wording.
     */
    private fun eventShouldNotProduceTransaction(event: ParsedEvent): Boolean =
        InformationalMessagePolicy.shouldAutoIgnore(event)

    private suspend fun maybeAutoConfirmLoanOwnership(
        event: ParsedEvent,
        sourceOwnership: OwnershipStatus,
        loanType: LoanType?,
        userConfirmed: Boolean,
    ) {
        if (event.messageFamily != MessageFamily.FINANCING_INSTALLMENT) return
        // Confirming ownership is a write, so unvalidated evidence must not make it.
        if (!TransactionAssembler.isAutomationEligible(event, userConfirmed)) return
        if (sourceOwnership != OwnershipStatus.OWNED) return
        val resolvedLoanType = loanType ?: return
        val reference = LoanReference(event.bank, resolvedLoanType)
        if (ownershipResolver.resolveLoan(reference) != OwnershipStatus.UNKNOWN) return
        ownershipConfirmationService?.confirmLoanOwned(reference)
    }

    private enum class PersistOutcome { Saved, Already, Failed }

    private data class TimeRange(
        val startInclusive: Instant,
        val endExclusive: Instant,
    )

    private data class LocalWindow(
        val startInclusive: LocalDateTime,
        val endExclusive: LocalDateTime,
    )

    private data class CandidateWindows(
        val receipt: List<TimeRange>,
        val local: List<LocalWindow>,
    )

    private data class AffectedScope(
        val rawSmsIds: Set<String>,
        val transferWindows: List<TimeRange>,
    )
}
