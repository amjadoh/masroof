package com.baraa.masroof.application.transaction

import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.ids.FinancialContainerIdParser
import com.baraa.masroof.domain.matching.TransactionMatcher
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.model.ReviewResolutionKind
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import com.baraa.masroof.domain.repository.ReviewRepository
import com.baraa.masroof.domain.repository.UserCorrectionRepository
import com.baraa.masroof.parsing.repository.ParsedEventRepository
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * A transfer whose other party is the owner himself, by a name his banks already wrote on moves between his accounts, is
 * neither spending nor income, whatever account it names. When the other account's own message stands beside it as money
 * from nobody (or from him), the two are one move.
 *
 * Only the general type the app gave by itself changes. What the owner decided, a movement a statement corrected, and a
 * name seen on someone else's account stay. Each change is in the decision log, and one taken back is never made again.
 */
class OwnerNamedTransfers(
    private val transactions: FinancialTransactionRepository,
    private val accounts: AccountRegistryRepository,
    private val reviews: ReviewRepository,
    private val corrections: UserCorrectionRepository,
    private val decisions: AutoDecisionStore,
    private val ownerNames: suspend () -> Set<String>,
    private val heldByStatement: (String) -> Boolean = { false },
    private val parsed: ParsedEventRepository,
    private val joins: MessageJoinLog = MessageJoinLog.NONE,
    private val now: () -> Instant = Instant::now,
) {
    /** [waiting]: already his by the name alone, and still without the other bank's message, which may come later. */
    private class Row(val tx: FinancialTransaction, val rawSmsId: String, val named: Boolean, val waiting: Boolean) {
        val out get() = if (waiting) tx.sourceContainerId != null else tx.type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT
        val account: String? get() = if (out) tx.sourceContainerId else tx.destinationContainerId
    }

    /** Returns how many movements changed. */
    suspend fun run(): Int {
        val names = ownerNames().filterNot(::namesABank)
        val others = accounts.listAll().filter { it.ownership == OwnershipStatus.EXTERNAL }
            .mapNotNullTo(hashSetOf()) { FinancialContainerIdFactory.accountId(AccountReference(it.bank, it.maskedNumber)) }
        val strangers = transactions.listByTypes(TYPES).filter { it.sourceContainerId in others || it.destinationContainerId in others }.mapNotNull { it.counterparty }
        fun his(name: String?) = names.any { TransactionMatcher.sameHolderName(it, name) } && strangers.none { TransactionMatcher.sameHolderName(it, name) }
        return arrivals(::his) + if (names.isEmpty()) 0 else named(::his)
    }

    /**
     * One side of a transfer, with nobody (or him by name) on the other, beside a move of his told by the other bank alone
     * that names this very account: within the hour, for the same sum or that sum and the transfer's fee. It is that
     * move's other message, not income or spending beside it, whichever of the two came first.
     */
    private suspend fun arrivals(his: (String?) -> Boolean): Int {
        val waiting = waiting()
        val moves = transactions.listByTypes(listOf(FinancialTransactionType.SELF_TRANSFER)).filter { it.linkedParsedEventIds.size == 1 && it.sourceContainerId != null && it.destinationContainerId != null }
        val halves = halves(his, waiting) { tx, _ -> moves.any { (tx.sourceContainerId ?: tx.destinationContainerId).let { end -> end == it.sourceContainerId || end == it.destinationContainerId } &&
            Duration.between(it.occurredAt, tx.occurredAt).abs() <= SAME_MOVE_WITHIN } }
        fun same(move: FinancialTransaction, half: Row): Boolean {
            val (debited, credited) = if (half.out) half.tx to move else move to half.tx
            return half.account == (if (half.out) move.sourceContainerId else move.destinationContainerId) && debited.amount.currency == credited.amount.currency &&
                (debited.amount.amount - credited.amount.amount) in BigDecimal.ZERO..TRANSFER_FEE &&
                Duration.between(debited.occurredAt, credited.occurredAt).abs() <= SAME_MOVE_WITHIN
        }
        // Money does not arrive before it left. A sender's message with no time in it only says when it came, which may be late.
        suspend fun inOrder(move: FinancialTransaction, half: Row): Boolean {
            val (debited, credited) = if (half.out) half.tx to move else move to half.tx
            return Duration.between(debited.occurredAt, credited.occurredAt) >= CLOCKS_APART || !statesItsTime(debited)
        }
        var count = 0
        for (half in halves) {
            val move = moves.filter { same(it, half) && inOrder(it, half) }.singleOrNull()?.takeIf { found -> halves.count { same(found, it) && inOrder(found, it) } == 1 } ?: continue
            if (!joins.allowed(half.rawSmsId)) continue
            val told = transactions.listRawSmsIds(move.id).singleOrNull()?.takeIf { undecided(it) } ?: continue
            val event = parsed.findByRawSmsId(half.rawSmsId)?.event ?: continue
            if (parsed.findByRawSmsId(told)?.event?.bank == event.bank) continue
            joins.beforeJoin(move, event)
            // The sum is the one that left, with its fee, whichever message told of it.
            if (transactions.replaceExclusiveStaleLinks(move.copy(amount = if (half.out) half.tx.amount else move.amount,
                    linkedParsedEventIds = (move.linkedParsedEventIds + half.tx.linkedParsedEventIds).distinct()),
                    listOf(told, half.rawSmsId), listOf(half.rawSmsId)) is FinancialTransactionSaveResult.Conflict) continue
            // The join's own record undoes it from now on.
            decisions.update { log -> log.copy(records = log.records.filterNot { it.id == ID + half.rawSmsId && it.undoneAtEpochMillis == null }) }
            count++
        }
        return count
    }

    /** The bank's own words hold the time; an instant without them is only when the message came. */
    private suspend fun statesItsTime(tx: FinancialTransaction): Boolean = transactions.listRawSmsIds(tx.id).singleOrNull()?.let { parsed.findByRawSmsId(it) }
        ?.let { it.details.occurredAtLocal != null } != false

    /** Messages of moves that are his by the name alone, still without the other bank's message. */
    private fun waiting(): Set<String> = decisions.load().records.filter { it.kind == AutoDecisionRecord.KIND_OWN_TRANSFER && it.undoneAtEpochMillis == null && it.patternId == null }
        .mapNotNullTo(hashSetOf()) { it.rawSmsId }

    /** Movements of his or of nobody, with one end only and one message nobody decided about; [worth] spares looking the rest up. */
    private suspend fun halves(his: (String?) -> Boolean, waiting: Set<String>, worth: (FinancialTransaction, List<FinancialTransaction>) -> Boolean): List<Row> {
        val open = transactions.listByTypes(TYPES + FinancialTransactionType.SELF_TRANSFER).filter { it.categoryId == null && it.linkedParsedEventIds.size == 1 && when (it.type) {
            FinancialTransactionType.EXTERNAL_TRANSFER_OUT -> it.destinationContainerId == null
            FinancialTransactionType.EXTERNAL_TRANSFER_IN -> it.sourceContainerId == null
            else -> waiting.isNotEmpty() && (it.sourceContainerId == null) != (it.destinationContainerId == null)
        } }
        val named = open.filter { his(it.counterparty) }
        return (named + open.filter { it.counterparty.isNullOrBlank() }).filter { worth(it, named) }.mapNotNull { tx ->
            val self = tx.type == FinancialTransactionType.SELF_TRANSFER
            free(tx)?.takeIf { !self || it in waiting }?.let { Row(tx, it, !tx.counterparty.isNullOrBlank(), self) }
        }
    }

    private suspend fun named(his: (String?) -> Boolean): Int {
        // A movement with no name is looked at only beside one that has his.
        val rows = halves(his, waiting()) { tx, named -> named.any { it.amount == tx.amount } }
        val gone = hashSetOf<String>()
        var count = 0
        for (row in rows.filter { it.named }.sortedBy { it.tx.occurredAt }) {
            if (row.tx.id in gone) continue
            val other = rows.filter { it.tx.id !in gone && oneMove(row, it) }.singleOrNull()
                ?.takeIf { found -> rows.count { it.tx.id !in gone && (it.named || found.named) && oneMove(found, it) } == 1 }
            if (row.waiting && other == null) continue
            val (out, into) = if (row.out) row to other else other to row
            val self = row.tx.copy(type = FinancialTransactionType.SELF_TRANSFER)
            val before = decisions.load().records.filter { it.id == ID + row.rawSmsId || it.id == ID + other?.rawSmsId }
            record(row, other)
            val done = if (out == null || into == null) transactions.update(self) else transactions.replaceExclusiveStaleLinks(
                out.tx.copy(type = FinancialTransactionType.SELF_TRANSFER, destinationContainerId = into.tx.destinationContainerId,
                    counterparty = out.tx.counterparty ?: into.tx.counterparty, linkedParsedEventIds = (out.tx.linkedParsedEventIds + into.tx.linkedParsedEventIds).distinct()),
                listOf(out.rawSmsId, into.rawSmsId), listOf(into.rawSmsId)) !is FinancialTransactionSaveResult.Conflict
            if (!done) {
                decisions.update { log -> log.copy(records = log.records.filterNot { it.id == ID + row.rawSmsId || it.id == ID + other?.rawSmsId } + before) }
                continue
            }
            gone += row.tx.id
            other?.let { gone += it.tx.id }
            count++
        }
        return count
    }

    /** The movement as its message alone tells it, and never again by the name. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val raws = listOfNotNull(record.rawSmsId, record.patternId)
        val tx = raws.firstNotNullOfOrNull { transactions.findByRawSmsId(it) }?.takeIf { it.type == FinancialTransactionType.SELF_TRANSFER } ?: return false
        decisions.update { it.copy(blockedPatterns = it.blockedPatterns + raws.map { raw -> TAKEN_BACK + raw }) }
        // Two messages part again: the next pass posts each as its own words say.
        return if (raws.size > 1) raws.all { transactions.unlinkRawSms(it) }
            else transactions.update(tx.copy(type = if (record.incoming == true) FinancialTransactionType.EXTERNAL_TRANSFER_IN else FinancialTransactionType.EXTERNAL_TRANSFER_OUT))
    }

    /** The one message behind a movement nobody decided about. */
    private suspend fun free(tx: FinancialTransaction): String? =
        transactions.listRawSmsIds(tx.id).singleOrNull()?.takeIf { TAKEN_BACK + it !in decisions.load().blockedPatterns && !heldByStatement(it) && undecided(it) }

    /** The owner said nothing about this message himself. */
    private suspend fun undecided(raw: String): Boolean =
        reviews.findByRawSmsId(raw)?.resolutionKind.let { it == null || it == ReviewResolutionKind.AUTO_NO_LONGER_REQUIRED } && corrections.listForRawSmsId(raw).isEmpty()

    /** His name in both messages gives the money a day to arrive; beside one that names nobody it has an hour. */
    private fun oneMove(a: Row, b: Row): Boolean = a.out != b.out && a.tx.amount == b.tx.amount && a.account != null && b.account != null &&
        bank(a.account) != bank(b.account) && (if (a.out) Duration.between(a.tx.occurredAt, b.tx.occurredAt) else Duration.between(b.tx.occurredAt, a.tx.occurredAt)) in
            CLOCKS_APART..(if (a.named && b.named) ARRIVES_WITHIN else SAME_MOVE_WITHIN)

    private fun bank(container: String?) = FinancialContainerIdParser.accountBankId(container)

    /** «BARQ SAFEGUARDING»: a wallet's bank writes its own name for every customer. */
    private fun namesABank(name: String): Boolean = name.uppercase().split(' ').any { it in BANK_WORDS }

    /** One record for the move: made with the first message, and it names the second once that is here. */
    private fun record(row: Row, other: Row?) = decisions.update { log ->
        val ids = listOfNotNull(row.rawSmsId, other?.rawSmsId).map { ID + it }
        val made = log.records.firstOrNull { it.id in ids && it.undoneAtEpochMillis == null }
        val base = made ?: AutoDecisionRecord(id = ID + row.rawSmsId, kind = AutoDecisionRecord.KIND_OWN_TRANSFER, atEpochMillis = now().toEpochMilli(),
            bankId = bank(row.account), reason = AutoDecisionRecord.REASON_OWNER_NAME, rawSmsId = row.rawSmsId, incoming = !row.out,
            messageCount = 1, postedCount = 1, amount = row.tx.amount.amount.toPlainString(), currency = row.tx.amount.currency.name,
            messageAtEpochMillis = row.tx.occurredAt.toEpochMilli())
        val full = if (other == null) base else base.copy(patternId = if (base.rawSmsId == row.rawSmsId) other.rawSmsId else row.rawSmsId, messageCount = 2)
        log.copy(records = log.records.filterNot { it.id in ids && it.undoneAtEpochMillis == null } + full)
    }

    private companion object {
        const val ID = "own-transfer:"
        const val TAKEN_BACK = "own-transfer|"
        val TYPES = listOf(FinancialTransactionType.EXTERNAL_TRANSFER_OUT, FinancialTransactionType.EXTERNAL_TRANSFER_IN)
        /** Two banks' clocks differ by a few minutes; a transfer to another bank arrives within the day. */
        val CLOCKS_APART: Duration = Duration.ofMinutes(-10)
        /** The two messages of a move whose both accounts are known, when nothing else fits either. */
        val SAME_MOVE_WITHIN: Duration = Duration.ofHours(1)
        val ARRIVES_WITHIN: Duration = Duration.ofDays(1)
        /** The most a bank takes for a transfer to another bank, with its tax. */
        val TRANSFER_FEE: BigDecimal = BigDecimal("1.15")
        val BANK_WORDS = setOf("BARQ", "STC", "BANK", "WALLET", "ACCOUNT", "بنك", "البنك", "مصرف", "برق", "محفظة")
    }
}
