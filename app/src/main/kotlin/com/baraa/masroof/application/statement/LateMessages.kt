package com.baraa.masroof.application.statement

import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.data.statement.StatementJournalStore
import com.baraa.masroof.data.statement.StoredCorrection
import com.baraa.masroof.data.statement.StoredEnd
import com.baraa.masroof.data.statement.StoredJoin
import com.baraa.masroof.data.statement.StoredMovement
import com.baraa.masroof.data.statement.StoredUpload
import com.baraa.masroof.domain.assembly.TransactionAssembler
import com.baraa.masroof.domain.model.Bank
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate

/**
 * A message may arrive, or be read at last, after a statement told of its movement. Every movement of the covered days
 * already has its line, so the new row is about one of the ends the statement left open, and nothing counts twice:
 *
 * - the statement's own row gives way to it; the message keeps its time and names, the statement its amount and its ends;
 * - when the row is another message's, the two are the two sides of one move and become one movement;
 * - when the owner decided about the message, his word stands as it is, and only the statement's side of it gives way.
 *
 * Which end a message is about is the planner's to say, by the rules that match a statement.
 */
internal class LateMessages(
    private val planner: StatementPlanner,
    private val facts: PlannerFactsSource,
    private val transactions: FinancialTransactionRepository,
    private val journal: StatementJournalStore,
    private val inTransaction: suspend (suspend () -> Unit) -> Unit,
    private val moveCommitment: suspend (from: String, to: String) -> Unit,
) {
    /** How many movements met their line. */
    suspend fun meet(marginDays: Long): Int {
        val uploads = journal.applied().filter { it.ends.isNotEmpty() }
        if (uploads.isEmpty()) return 0
        val first = uploads.minOf { upload -> upload.coverage.minOf { LocalDate.parse(it.start) } }
        val settled = uploads.flatMapTo(hashSetOf()) { it.settled.values + it.joined.map(StoredJoin::into) }
        val stood = uploads.fold(hashMapOf<String, String>()) { all, upload -> all.apply { putAll(upload.unmatched) } }
        fun isLate(tx: FinancialTransaction) = tx.linkedParsedEventIds.isNotEmpty() && tx.id !in settled && stood[tx.id] != content(tx)
        // The costly reading of the ledger is for when something did come late.
        if (transactions.listAll().none(::isLate)) return 0
        val known = facts.load(first.minusDays(marginDays))
        val rows = known.ledger.associateBy { it.transaction.id }
        val late = known.ledger.filter { !it.inferred && isLate(it.transaction) }
        if (late.isEmpty()) return 0
        val lateIds = late.mapTo(hashSetOf()) { it.transaction.id }
        val fees = lateIds.mapNotNull { rows[TransactionAssembler.feeCompanionId(it)] }
        // An end whose movement is gone (its messages were matched anew) is open again.
        val open = uploads.flatMap { it.ends }.filter { !it.answered || it.movement !in rows }.distinctBy { it.line ?: (it.movement to it.account) }
        val coverage = uploads.flatMap { it.coverage }.groupBy({ it.containerId }, { StatementCoverage(LocalDate.parse(it.start), LocalDate.parse(it.end)) })
        val ends = open.associateBy { it.toDomain() }
        val met = planner.late(ends.keys.toList(), known.copy(ledger = late + fees), coverage)
        // A message with a fee of its own is settled before that fee, which goes where its message goes.
        val order = met.groupBy { it.movementId }.entries.sortedBy { (id, _) -> id !in lateIds }
        val joinedAway = hashSetOf<String>()
        // Several messages met at once: where a row went for one of them is where the next finds its end.
        val went = hashMapOf<String, String>()
        fun now(id: String): String = generateSequence(id) { went[it] }.last()
        var count = 0
        for ((id, meetings) in order) {
            if (id in joinedAway) continue
            val fact = rows.getValue(id)
            val taken = meetings.map { ends.getValue(it.end) }.map { it.copy(movement = now(it.movement)) }
            joinedAway += withContext(NonCancellable) { settle(went, fact, taken, meetings.firstNotNullOfOrNull { it.fee }, rows[TransactionAssembler.feeCompanionId(id)]?.transaction, known.ownerNames) }
            count++
        }
        return count
    }

    /** Returns the rows that went away with it. */
    private suspend fun settle(went: MutableMap<String, String>, fact: LedgerFact, taken: List<StoredEnd>, feeInside: String?, fee: FinancialTransaction?,
        ownerNames: Set<String>): Set<String> {
        val message = transactions.getById(fact.transaction.id) ?: return emptySet()
        val current = taken.map { it.movement }.distinct().mapNotNull { id -> transactions.getById(id) }.filter { it.id != message.id }
        val (told, written) = current.partition { it.linkedParsedEventIds.isNotEmpty() }
        val gone = linkedMapOf<String, String>()
        val changes = mutableListOf<suspend () -> Unit>()
        var join: StoredJoin? = null
        val corrections = mutableListOf<StoredCorrection>()
        val rewritten = hashMapOf<String, FinancialTransaction>()
        val addedFee = mutableListOf<StoredMovement>()
        val other = told.firstOrNull()
        when {
            fact.decided -> {
                for (row in written) halfOf(row, taken)?.let { half -> rewritten[row.id] = half; changes += { check(transactions.update(half)) { "The statement's row could not change" } } }
                    ?: run { gone[row.id] = message.id; changes += { giveWay(row, message.id) } }
                for (row in told) withoutEnd(row, taken).copy(type = typeBefore(row)).let { less -> rewritten[row.id] = less; changes += { check(transactions.update(less)) { "The joined move could not be parted" } } }
            }
            other != null -> {
                val raws = transactions.listRawSmsIds(message.id)
                val kept = fee?.takeIf { it.id != feeInside }?.copy(id = FEE_PREFIX + message.id)
                kept?.let { addedFee += StoredMovement.of(it) }
                join = StoredJoin(StoredMovement.of(message), raws, other.id, fee?.let(StoredMovement::of))
                gone[message.id] = other.id
                written.forEach { gone[it.id] = other.id }
                changes += {
                    moveCommitment(message.id, other.id)
                    for (one in written) giveWay(one, other.id)
                    relink(raws, other.id)
                    kept?.let { transactions.saveWithoutSms(it) }
                }
            }
            else -> {
                val row = written.firstOrNull { it.type != FinancialTransactionType.FEE } ?: written.firstOrNull()
                for (one in written) { gone[one.id] = message.id; changes += { giveWay(one, message.id) } }
                val joined = joined(message, row, taken, ownerNames, wholeInside = feeInside != null || taken.map { it.account }.distinct().size < taken.size)
                if (joined != message) {
                    corrections += StoredCorrection(StoredMovement.of(message), StoredMovement.of(joined), transactions.listRawSmsIds(message.id))
                    changes += { check(transactions.update(joined)) { "The late message could not take the statement's facts" } }
                }
            }
        }
        inTransaction { changes.forEach { it() } }
        val target = other?.id?.takeUnless { fact.decided } ?: message.id
        journal.update { log -> log.copy(uploads = log.uploads.map { upload -> upload.after(taken, target, gone, rewritten, corrections, join, addedFee) }) }
        went += gone
        return if (join != null) setOfNotNull(message.id, fee?.id) else emptySet()
    }

    /** The messages [raws] of a row of their own move to [into], and that row goes. */
    private suspend fun relink(raws: List<String>, into: String) {
        for (raw in raws) check(if (raws.size == 1) transactions.deleteIfExclusiveRawSmsLink(raw) else transactions.unlinkRawSms(raw)) { "The second message could not leave its own row" }
        for (raw in raws) check(transactions.linkRawSmsIfAbsent(into, raw)) { "The second message could not join its move" }
    }

    /** Joins the second side of a move a statement showed to be one. */
    suspend fun join(join: PlannedJoin, raws: List<String>) {
        moveCommitment(join.row.id, join.into)
        relink(raws, join.into)
    }

    private suspend fun giveWay(row: FinancialTransaction, to: String) {
        moveCommitment(row.id, to)
        check(transactions.deleteWithoutSms(row.id)) { "The statement's row could not give way" }
    }

    private fun joined(message: FinancialTransaction, row: FinancialTransaction?, taken: List<StoredEnd>, ownerNames: Set<String>, wholeInside: Boolean): FinancialTransaction {
        // What the owner made of the row since is his word, and it goes with it.
        val renamed = row != null && journal.applied().firstNotNullOfOrNull { upload -> upload.added.firstOrNull { it.id == row.id } }?.let { !same(row, it) } == true
        val known = row != null && knowsBetter(row, message, taken, ownerNames)
        fun end(out: Boolean) = taken.firstOrNull { it.signed.startsWith("-") == out }?.toDomain()?.account?.containerId
        val source = message.sourceContainerId ?: row?.sourceContainerId ?: end(true)
        val destination = message.destinationContainerId ?: row?.destinationContainerId ?: end(false)
        return message.copy(
            // A line that holds a transfer and its fee stands for the message's two rows as they are.
            amount = if (wholeInside) message.amount else Money(BigDecimal(taken.first().signed).abs(), Currency.SAR),
            type = if (row != null && (renamed || known || row.sourceContainerId != null && row.destinationContainerId != null)) row.type else worded(message, taken),
            categoryId = if (renamed || known) row.categoryId else message.categoryId, sourceContainerId = source, destinationContainerId = destination)
    }

    /**
     * Money of his own that only changed place, and a financing paid out to him: the statement can tell, where a message can
     * only say that money came or went. One that names who sent it is right all the same.
     */
    private fun knowsBetter(row: FinancialTransaction, message: FinancialTransaction, taken: List<StoredEnd>, ownerNames: Set<String>): Boolean {
        if (message.type !in SAID_TO_MOVE) return false
        val unnamed = StatementPlanner.namesNoOther(message, ownerNames)
        val cash = taken.any { it.kind == StatementLineKind.CASH_DEPOSIT.name }
        val otherEnd = if (row.sourceContainerId != null) message.destinationContainerId else message.sourceContainerId
        return when (row.type) {
            FinancialTransactionType.SELF_TRANSFER -> otherEnd == null && if (cash) unnamed else !StatementPlanner.namesAnother(message, ownerNames)
            FinancialTransactionType.ADJUSTMENT -> row.categoryId == StatementPlanner.FUNDED_CATEGORY && unnamed
            else -> false
        }
    }

    /** The bank's plain wording of its line, where the message had no more than a general one: as when the message came first. */
    private fun worded(message: FinancialTransaction, taken: List<StoredEnd>): FinancialTransactionType = when {
        message.type != FinancialTransactionType.EXPENSE || taken.any { it.card } -> message.type
        taken.all { it.kind == StatementLineKind.FEE.name } -> FinancialTransactionType.FEE
        taken.all { it.kind == StatementLineKind.CASH_WITHDRAWAL.name } -> FinancialTransactionType.CASH_WITHDRAWAL
        else -> message.type
    }

    /** [row] without the ends the owner's own movement now tells of; null when nothing of it is left. */
    private fun halfOf(row: FinancialTransaction, taken: List<StoredEnd>): FinancialTransaction? =
        withoutEnd(row, taken).takeIf { it.sourceContainerId != null || it.destinationContainerId != null }

    private fun withoutEnd(row: FinancialTransaction, taken: List<StoredEnd>): FinancialTransaction {
        val out = taken.any { it.movement == row.id && it.signed.startsWith("-") }
        val into = taken.any { it.movement == row.id && !it.signed.startsWith("-") }
        return row.copy(sourceContainerId = row.sourceContainerId.takeUnless { out }, destinationContainerId = row.destinationContainerId.takeUnless { into })
    }

    /** What the move was before a statement gave it its second end. */
    private fun typeBefore(row: FinancialTransaction): FinancialTransactionType =
        journal.applied().firstNotNullOfOrNull { upload -> upload.corrected.firstOrNull { it.after.id == row.id } }?.let { FinancialTransactionType.valueOf(it.before.type) } ?: row.type

    private fun StoredUpload.after(taken: List<StoredEnd>, target: String, gone: Map<String, String>, rewritten: Map<String, FinancialTransaction>,
        corrections: List<StoredCorrection>, join: StoredJoin?, addedFee: List<StoredMovement>): StoredUpload {
        val mine = taken.any { it in ends }
        fun moved(id: String) = gone[id] ?: id
        return copy(
            settled = settled.mapValues { (line, id) -> if (taken.any { it.line == line }) target else moved(id) } +
                if (mine) taken.mapNotNull { end -> end.line?.takeIf { it !in settled }?.let { it to target } } else emptyList(),
            ends = ends.map { end -> if (end in taken) end.copy(movement = target, answered = true) else end.copy(movement = moved(end.movement)) },
            added = added.filterNot { it.id in gone }.map { row -> rewritten[row.id]?.let(StoredMovement::of) ?: row } + if (mine) addedFee else emptyList(),
            corrected = corrected.map { fix -> rewritten[fix.after.id]?.let { fix.copy(after = StoredMovement.of(it)) } ?: fix } + if (mine) corrections else emptyList(),
            joined = joined + listOfNotNull(join.takeIf { mine }),
        )
    }

    companion object {
        /** The fee of a message that joined another's movement, kept as a row of its own. */
        const val FEE_PREFIX = "statement:fee:"

        /** What tells whether a movement still says what it said. */
        fun content(tx: FinancialTransaction): String = listOf(tx.type.name, tx.amount.amount.stripTrailingZeros().toPlainString(), tx.amount.currency.name,
            tx.occurredAt.toEpochMilli() / DAY_MILLIS, tx.sourceContainerId, tx.destinationContainerId).joinToString("|")

        /** The rate a foreign amount was shown with, or a message that joined, may have come since; neither is a change of the owner's. */
        fun same(now: FinancialTransaction, stored: StoredMovement): Boolean =
            StoredMovement.of(now).copy(rate = null, rateSource = null, events = emptyList()) == stored.copy(rate = null, rateSource = null, events = emptyList())

        private val SAID_TO_MOVE = setOf(FinancialTransactionType.INCOME, FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.EXTERNAL_TRANSFER_OUT)
        private const val DAY_MILLIS = 86_400_000L
    }
}

internal fun MovementEnd.toStored() = StoredEnd(movementId, "${account.bank.id}:${account.accountMasked}", account.card, signed.toPlainString(), date.toString(), kind.name, lineId, answered)

internal fun StoredEnd.toDomain() = MovementEnd(movement, QualifiedAccount(Bank.fromId(account.substringBefore(':')), account.substringAfter(':'), card), BigDecimal(signed),
    LocalDate.parse(date), StatementLineKind.valueOf(kind), line, answered)
