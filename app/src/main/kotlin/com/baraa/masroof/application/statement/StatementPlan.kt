package com.baraa.masroof.application.statement

import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.StatementActuals
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementInstallments
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/** One line of the uploaded statements, once, whatever number of files print it. [id] is the same in every later upload. */
data class StatementLine(val id: String, val entry: BankStatementEntry, val kind: StatementLineKind) {
    val account: QualifiedAccount get() = entry.account
    val date: LocalDate get() = entry.bookedDate
    val signed: BigDecimal get() = if (entry.direction == StatementDirection.DEBIT) entry.amount.amount.negate() else entry.amount.amount
}

/** A posted movement with what the planner must know beside the row itself. */
data class LedgerFact(
    val transaction: FinancialTransaction,
    /** What it is in riyals, or null when that is not known. */
    val riyals: BigDecimal?,
    /** The bank whose message told of it. */
    val bankId: String?,
    /** The owner decided or corrected it himself: it may match a line, and is never changed. */
    val decided: Boolean,
    /** Worked out or expected, not reported: the statement's own lines take its place. */
    val inferred: Boolean = false,
    /** Its own message or name says it is a salary. */
    val salary: Boolean = false,
)

/** A message that is no movement: the owner ignored it, or it was set aside as doubtful. */
data class SetAsideFact(val rawSmsId: String, val amount: BigDecimal, val incoming: Boolean, val bankId: String?, val last4: String?,
    val at: Instant, val ignoredByOwner: Boolean)

data class PlannerFacts(
    val ledger: List<LedgerFact>,
    val setAside: List<SetAsideFact>,
    val own: List<QualifiedAccount>,
    /** A debit or prepaid card's container id, and the account its money leaves. */
    val cardAccounts: Map<String, String>,
    val ownerNames: Set<String>,
    /** Lines an earlier upload settled, and the movement each one belongs to. */
    val settled: Map<String, String> = emptyMap(),
    /** The owner's debit cards no account is known for. A statement whose lines they made says which one it is. */
    val unlinkedCards: Set<QualifiedAccount> = emptySet(),
    /** His accounts the app knows by their last digits only, because no message named their bank: container id and digits. */
    val unnamedAccounts: Map<String, String> = emptyMap(),
)

/**
 * One end of a movement, on one account or card. [answered] when a message told of this very end; until one does, a
 * message that comes later about it belongs to [movementId] and is no new movement. [lineId] is null for the end on an
 * account that only the other side's statement named.
 */
data class MovementEnd(val movementId: String, val account: QualifiedAccount, val signed: BigDecimal, val date: LocalDate, val kind: StatementLineKind,
    val lineId: String?, val answered: Boolean)

enum class CorrectionReason { AMOUNT, ACCOUNT, TYPE, OTHER_SIDE }

data class PlannedCorrection(val before: FinancialTransaction, val after: FinancialTransaction, val reasons: Set<CorrectionReason>)

/** One account or card of the plan. [closing] is the statement's own last balance; on a card, what was owed. */
data class AccountPlan(val account: QualifiedAccount, val coverage: StatementCoverage, val lines: Int, val closing: BigDecimal?,
    /** The balance after applying: the statement's closing and whatever happened after it. Null on a card. */
    val balanceAfter: BigDecimal?,
    /** Every movement up to here is inside [closing]. */
    val closedAt: Instant, val isNew: Boolean = false,
    /** Made by the last days of the statement and not printed on it yet: [closing] does not hold them. */
    val unprinted: BigDecimal = BigDecimal.ZERO)

/**
 * What applying the uploaded statements would do. Nothing here is written yet. Every line is in [settled] or in
 * [leftByOwner], so a statement that was applied always matches the ledger line for line.
 */
data class StatementPlan(
    val accounts: List<AccountPlan>,
    val lines: List<StatementLine>,
    val added: List<FinancialTransaction>,
    val corrected: List<PlannedCorrection>,
    /** Worked-out movements the real lines replace. */
    val replaced: List<FinancialTransaction>,
    /** Doubtful messages the added lines now stand for. */
    val covered: List<SetAsideFact>,
    val settled: Map<String, String>,
    /** Lines whose message the owner ignored: his word stands, and the page says so. */
    val leftByOwner: List<StatementLine>,
    /** Movements inside the covered days that no line shows: shown, never removed by the app. */
    val appOnly: List<FinancialTransaction>,
    /** Every movement that stood beside the statement and met no line, whatever kept it from one: none of them is a late message. */
    val unmatched: Set<String> = emptySet(),
    /** Debit cards whose movements are this statement's own lines, and the account they spend from. */
    val cardLinks: Map<QualifiedAccount, QualifiedAccount> = emptyMap(),
    /** Lines that may be a movement already here in a currency whose rate is not known yet. Not added, and nobody is asked. */
    val undetermined: List<StatementLine> = emptyList(),
    val ends: List<MovementEnd> = emptyList(),
    /** Accounts whose bank was not known, and the account of the statement each turned out to be. */
    val identified: Map<String, QualifiedAccount> = emptyMap(),
    /** Movements that are the other side of one that stays, as two messages told of the two sides: row and the id it joins. */
    val joins: List<PlannedJoin> = emptyList(),
    /** Dated payments the files define that are not in the app yet. */
    val installments: List<StatementInstallments> = emptyList(),
    /** What the owner's banks show now, unless all of it is here already. */
    val actuals: StatementActuals? = null,
    /** What the services' lists change among his orders. */
    val orders: List<PlannedOrder> = emptyList(),
    /** Accounts of [actuals] the app does not know as his yet: they are added with it. */
    val newlyOwned: Set<QualifiedAccount> = emptySet(),
) {
    val changesNothing: Boolean get() = actuals == null && identified.isEmpty() && installments.isEmpty() && cardLinks.isEmpty() && added.isEmpty() && corrected.isEmpty() && replaced.isEmpty() && covered.isEmpty() && accounts.none { it.isNew }
}

/** [row] is the second side of the move [into]: its messages go there and the row goes. */
data class PlannedJoin(val row: FinancialTransaction, val into: String)

/** One order of a pay-later service: over, not known until now, or not as it was. [remaining] is what is left of it. */
data class PlannedOrder(val store: String, val change: Change, val remaining: Money) {
    enum class Change { OVER, NEW, CHANGED }
}
