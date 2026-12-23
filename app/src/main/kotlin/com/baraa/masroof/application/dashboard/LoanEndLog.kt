package com.baraa.masroof.application.dashboard

import com.baraa.masroof.data.autoreview.AutoDecisionRecord
import com.baraa.masroof.data.autoreview.AutoDecisionStore
import com.baraa.masroof.domain.model.LoanType
import java.time.Instant

/** Every loan the app closed from the messages is in the decision log, with its reason and day, and can be taken back there. */
class LoanEndLog(private val store: AutoDecisionStore, private val marks: LoanMarkStore, private val now: () -> Instant) {
    fun onLoansRead(overview: LoansOverview) {
        val found = (overview.loans + overview.finished).filter { loan ->
            loan.end != null && loan.end.reason != LoanEndReason.OWNER_SAID && loan.end.reason != LoanEndReason.OWNER_STOPPED &&
                // It decided nothing: the loan is not said to be paid.
                loan.end.reason != LoanEndReason.WENT_SILENT
        }.associateBy { id(it.bank.id, it.loanType, it.end!!.proof) }
        val kept = marks.load().filter { it.kind == LoanMark.Kind.KEPT_OPEN }.mapTo(hashSetOf()) { id(it.bankId, it.loanType, it.at) }
        val known = store.load().records.filter { it.kind == AutoDecisionRecord.KIND_LOAN_CLOSED }.associateBy { it.id }
        val changed = known.values.any { it.id in kept && it.undoneAtEpochMillis == null || it.id in found && it.undoneAtEpochMillis != null }
        val added = found.filterKeys { it !in known }
        if (!changed && added.isEmpty()) return
        val at = now().toEpochMilli()
        store.update { log ->
            log.copy(records = log.records.map { record ->
                when {
                    record.kind != AutoDecisionRecord.KIND_LOAN_CLOSED -> record
                    record.id in kept && record.undoneAtEpochMillis == null -> record.copy(undoneAtEpochMillis = at)
                    record.id in found && record.undoneAtEpochMillis != null -> record.copy(undoneAtEpochMillis = null)
                    else -> record
                }
            } + added.map { (id, loan) ->
                AutoDecisionRecord(id = id, kind = AutoDecisionRecord.KIND_LOAN_CLOSED, atEpochMillis = at, bankId = loan.bank.id,
                    reason = loan.end!!.reason.name, patternId = loan.loanType.name, messageAtEpochMillis = loan.end.proof.toEpochMilli())
            })
        }
    }

    /** The loan runs again, and this proof never ends it again. */
    fun undo(record: AutoDecisionRecord): Boolean {
        val bank = record.bankId ?: return false
        val type = LoanType.entries.firstOrNull { it.name == record.patternId } ?: return false
        marks.add(LoanMark(bank, type, LoanMark.Kind.KEPT_OPEN, Instant.ofEpochMilli(record.messageAtEpochMillis ?: return false)))
        return true
    }

    private fun id(bankId: String, type: LoanType, proof: Instant) = "loan-closed:$bankId:${type.name}:${proof.toEpochMilli()}"
}
