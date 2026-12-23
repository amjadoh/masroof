package com.baraa.masroof.application.statement

import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.data.autoreview.RemovedStatementLine
import com.baraa.masroof.domain.ids.FinancialContainerIdFactory
import com.baraa.masroof.domain.model.AccountReference
import com.baraa.masroof.domain.model.CardReference
import com.baraa.masroof.domain.model.CardType
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.model.OwnershipStatus
import com.baraa.masroof.domain.repository.AccountRegistryRepository
import com.baraa.masroof.domain.repository.CardRegistryRepository
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository
import com.baraa.masroof.domain.repository.FinancialTransactionSaveResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The owner adds a line from a statement because no message told of it. When its message is read after all (a later
 * version knows the format, or it arrives late), the same money would count twice. The line then gives way to the
 * message's movement, which says more, and can be put back from the decision log.
 *
 * Only a certain pair counts: one movement and one line, each fitting no other, on the same account, the same way, for
 * the same amount, on the line's day or the day before it: a bank prints a purchase on its day or later, never earlier,
 * so a movement of the next day is another one. A line the owner put back is never taken off again. A movement that already stood beside the line when it was first seen is another
 * operation the owner knew about, so that line is never touched.
 */
class StatementLinesCovered(
    private val transactions: FinancialTransactionRepository,
    private val accounts: AccountRegistryRepository,
    private val cards: CardRegistryRepository,
    private val commitments: CommitmentRepository,
    private val decisions: AutoDecisionStore,
    private val now: () -> Instant,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    /** Rows an uploaded statement added: [StatementUploads.meetLateMessages] settles those, from the days the statement covers. */
    private val uploaded: () -> Set<String> = { emptySet() },
) {
    /** Notes for each line not seen before whether an equal movement stands beside it already. Call before messages are read again. */
    suspend fun observe() {
        val ledger = load() ?: return
        val known = decisions.load().blockedPatterns
        val fresh = ledger.lines.filter { OPEN + it.id !in known && STANDS + it.id !in known }
        if (fresh.isEmpty()) return
        val notes = fresh.map { line -> (if (ledger.movementsOf(line).isEmpty()) OPEN else STANDS) + line.id }
        decisions.update { it.copy(blockedPatterns = it.blockedPatterns + notes) }
    }

    /** Takes off each line whose message was read since, and returns how many. */
    suspend fun run(): Int {
        observe()
        val ledger = load() ?: return 0
        val known = decisions.load().blockedPatterns
        return ledger.lines.count { line ->
            // A type the owner gave the line is his word: it stays.
            if (OPEN + line.id !in known || STANDS + line.id in known || line.type !in ADDED_AS) return@count false
            val movement = ledger.movementsOf(line).singleOrNull() ?: return@count false
            ledger.lines.singleOrNull { movement in ledger.movementsOf(it) } != null && giveWay(line, movement)
        }
    }

    /** Puts the line back for good. */
    suspend fun undo(record: AutoDecisionRecord): Boolean {
        val id = record.patternId ?: return false
        val line = record.removedLine ?: return false
        decisions.update { it.copy(blockedPatterns = it.blockedPatterns + (STANDS + id)) }
        return transactions.saveWithoutSms(line.toTransaction(id)) !is FinancialTransactionSaveResult.Conflict
    }

    private suspend fun giveWay(line: FinancialTransaction, movement: FinancialTransaction): Boolean {
        val record = AutoDecisionRecord(id = "statement-line:${line.id}", kind = AutoDecisionRecord.KIND_STATEMENT_LINE_COVERED,
            atEpochMillis = now().toEpochMilli(), bankId = line.accountId()?.split(':')?.getOrNull(1), reason = AutoDecisionRecord.REASON_SAME_OPERATION,
            patternId = line.id, messageCount = 1, postedCount = 1, amount = line.amount.amount.toPlainString(), currency = line.amount.currency.name,
            messageAtEpochMillis = movement.occurredAt.toEpochMilli(), removedLine = RemovedStatementLine.of(line))
        // What puts it back is written first, so no line goes without a way back.
        decisions.update { log -> log.copy(records = log.records.filterNot { it.id == record.id } + record) }
        if (!transactions.deleteWithoutSms(line.id)) {
            decisions.update { log -> log.copy(records = log.records.filterNot { it.id == record.id }) }
            return false
        }
        commitments.getBySourceTransactionId(line.id)?.let { promised ->
            if (commitments.getBySourceTransactionId(movement.id) == null) commitments.update(promised.copy(sourceTransactionId = movement.id))
        }
        return true
    }

    private suspend fun load(): Ledger? {
        val all = transactions.listAll()
        val others = uploaded()
        val lines = all.filter { it.id.startsWith(StatementLines.ID_PREFIX) && it.id !in others && it.linkedParsedEventIds.isEmpty() }
        return if (lines.isEmpty()) null else Ledger(lines, all.filter { it.linkedParsedEventIds.isNotEmpty() }, debitCards())
    }

    /** Each debit card's container, with the account its money comes from: the statement prints the account only. */
    private suspend fun debitCards(): Map<String, String> {
        val owned = accounts.listAll().filter { it.ownership == OwnershipStatus.OWNED }.groupBy { it.bank }
        return cards.listAll().filter { it.cardType == CardType.DEBIT }.mapNotNull { card ->
            val account = card.linkedAccountMaskedNumber ?: owned[card.bank]?.singleOrNull()?.maskedNumber ?: return@mapNotNull null
            val from = FinancialContainerIdFactory.cardId(CardReference(card.bank, card.last4)) ?: return@mapNotNull null
            from to (FinancialContainerIdFactory.accountId(AccountReference(card.bank, account)) ?: return@mapNotNull null)
        }.toMap()
    }

    private inner class Ledger(val lines: List<FinancialTransaction>, val movements: List<FinancialTransaction>, val accountOfCard: Map<String, String>) {
        fun movementsOf(line: FinancialTransaction): List<FinancialTransaction> = movements.filter { movement ->
            movement.amount == line.amount && ChronoUnit.DAYS.between(movement.day(), line.day()) in 0..1 &&
                if (line.sourceContainerId != null) movement.sourceContainerId.account() == line.sourceContainerId
                else line.destinationContainerId != null && movement.destinationContainerId.account() == line.destinationContainerId
        }

        private fun String?.account(): String? = this?.let { accountOfCard[it] ?: it }
    }

    private fun FinancialTransaction.accountId() = sourceContainerId ?: destinationContainerId

    private fun FinancialTransaction.day(): LocalDate =
        occurredAt.atZone(occurredAtZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zoneId).toLocalDate()

    private companion object {
        const val OPEN = "statement-line-open|"
        const val STANDS = "statement-line-stands|"
        val ADDED_AS = setOf(FinancialTransactionType.EXPENSE, FinancialTransactionType.INCOME)
    }
}
