package com.baraa.masroof.application.commitment

import com.baraa.masroof.domain.ids.TransactionIdFactory
import com.baraa.masroof.domain.repository.CommitmentRepository
import com.baraa.masroof.domain.repository.FinancialTransactionRepository

/**
 * A commitment is made from a movement and keeps its id. When that movement's message is later joined with another one
 * into a single movement, the id it had is gone: the commitment follows the message to its new row.
 */
class CommitmentSources(private val commitments: CommitmentRepository, private val transactions: FinancialTransactionRepository) {
    suspend fun followMovedMovements() {
        val lost = commitments.listAll().filter { transactions.getById(it.sourceTransactionId) == null }
        if (lost.isEmpty()) return
        // A movement of one message is named by that message.
        val joined = transactions.listAll().filter { it.linkedParsedEventIds.size > 1 }
            .flatMap { row -> transactions.listRawSmsIds(row.id).map { TransactionIdFactory.fromRawSmsIds(listOf(it)) to row.id } }.toMap()
        for (commitment in lost) {
            val now = joined[commitment.sourceTransactionId] ?: continue
            if (commitments.getBySourceTransactionId(now) == null) commitments.update(commitment.copy(sourceTransactionId = now))
        }
    }
}
