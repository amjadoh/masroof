package com.baraa.masroof.application.statement

import com.baraa.masroof.application.dashboard.AccountHiddenMoves
import com.baraa.masroof.core.money.Currency
import com.baraa.masroof.core.money.Money
import com.baraa.masroof.domain.assembly.TransactionAssembler
import com.baraa.masroof.domain.matching.TransactionMatcher
import com.baraa.masroof.domain.model.FinancialTransaction
import com.baraa.masroof.domain.model.FinancialTransactionType
import com.baraa.masroof.domain.rules.FinanceCompanyPolicy
import com.baraa.masroof.domain.statement.BankStatementEntry
import com.baraa.masroof.domain.statement.ParsedBankStatement
import com.baraa.masroof.domain.statement.StatementDirection
import com.baraa.masroof.domain.statement.StatementCoverage
import com.baraa.masroof.domain.statement.StatementMatchPolicy.QualifiedAccount
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * Compares proven statements with the ledger, line by line and one to one, and says what would make the ledger agree.
 *
 * The bank's statement is the truth about its own account: a line with no movement is added, a movement that says
 * something else is corrected, and a movement that was only worked out gives way to the real line. What the owner
 * decided is never changed, and a movement no line shows is only shown to him. It reads and decides; it writes nothing.
 */
class StatementPlanner(private val zone: ZoneId) {
    /** One end of a movement on one account or card. */
    private inner class Side(val fact: LedgerFact, val container: String?, val signed: BigDecimal, val exact: Boolean) {
        val tx get() = fact.transaction
        /** In a foreign currency whose rate that day is not known: [signed] tells its side only. */
        val guessed get() = !exact && fact.riyals == null
        val bankId: String? get() = container?.let { it.split(':').getOrNull(1) } ?: fact.bankId
        val date: LocalDate = dateOf(tx)
    }

    private fun dateOf(tx: FinancialTransaction): LocalDate =
        tx.occurredAt.atZone(tx.occurredAtZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zone).toLocalDate()

    private fun days(a: LocalDate, b: LocalDate): Int = abs(ChronoUnit.DAYS.between(a, b)).toInt()

    fun plan(statements: List<ParsedBankStatement>, facts: PlannerFacts, newAccounts: Set<QualifiedAccount> = emptySet()): StatementPlan =
        Run(StatementLines.merge(statements), statements, facts, newAccounts,
            statements.flatMap { s -> s.accounts.map { it.containerId to s.coverage } }.groupBy({ it.first }, { it.second })).plan()

    /** A message that came after its line. [fee] is the row of its own fee, when the line held both. */
    data class LateMeeting(val end: MovementEnd, val movementId: String, val fee: String? = null)

    /**
     * Which of [ends] the movements of [facts] are about, by the same rules that match a statement: every movement of the
     * days in [coverage] has its line already, so one that fits an open end is that end's.
     */
    fun late(ends: List<MovementEnd>, facts: PlannerFacts, coverage: Map<String, List<StatementCoverage>>): List<LateMeeting> {
        val byLine = ends.withIndex().associate { (i, end) -> "end:$i" to end }
        val lines = byLine.map { (id, end) -> StatementLine(id, BankStatementEntry(0, end.account.bank, end.account.accountMasked, end.date, null, "",
            if (end.signed.signum() < 0) StatementDirection.DEBIT else StatementDirection.CREDIT, Money(end.signed.abs(), Currency.SAR), "", null, end.account.card), end.kind) }
        return Run(lines, emptyList(), facts, emptySet(), coverage, late = byLine.filterValues { it.lineId != null }.keys).meetings().map { (line, met) -> LateMeeting(byLine.getValue(line), met.first, met.second) }
    }

    private inner class Run(private val lines: List<StatementLine>, private val statements: List<ParsedBankStatement>, private val facts: PlannerFacts,
        private val newAccounts: Set<QualifiedAccount>, private val coverage: Map<String, List<StatementCoverage>>,
        /** For messages that came late: the ends a printed line stands for. Null when statements are being compared. */
        private val late: Set<String>? = null) {
        private val unplacedCards = facts.unlinkedCards.mapTo(hashSetOf()) { it.containerId }
        /** The statement of an account a transfer named by its last digits alone says which bank it is in. */
        private val identified: Map<String, QualifiedAccount> = facts.unnamedAccounts.mapNotNull { (id, digits) ->
            statements.flatMap { it.accounts }.distinct().filter { !it.card && it.accountMasked.takeLast(digits.length) == digits }.singleOrNull()?.let { id to it } }.toMap()
        private val byContainer = (facts.own.filter { it.containerId !in identified } + newAccounts + lines.map { it.account }).associateBy { it.containerId }
        private val byId = facts.ledger.associateBy { it.transaction.id }
        private val cardLinks = provenLinks()
        private val cardAccounts = identified.mapValues { it.value.containerId } + facts.cardAccounts + cardLinks.map { (card, account) -> card.containerId to account.containerId }
        private val sides = facts.ledger.filterNot { it.inferred }.flatMap(::sidesOf)

        private val open = lines.toMutableList()
        private val free = sides.toMutableList()
        private val settled = linkedMapOf<String, String>()
        private val changed = linkedMapOf<String, FinancialTransaction>()
        private val reasons = hashMapOf<String, MutableSet<CorrectionReason>>()
        private val added = linkedMapOf<String, FinancialTransaction>()
        /** Lines a message of their own side told of. */
        private val answered = hashSetOf<String>()
        private val known = hashSetOf<String>()
        private val feesInside = hashMapOf<String, String>()

        init { nameTheirBank() }

        /** Movements of an account whose bank is known now move to it; nothing else about them changes. */
        private fun nameTheirBank() {
            if (identified.isEmpty()) return
            for (fact in facts.ledger) {
                val tx = fact.transaction
                val after = tx.copy(sourceContainerId = identified[tx.sourceContainerId]?.containerId ?: tx.sourceContainerId,
                    destinationContainerId = identified[tx.destinationContainerId]?.containerId ?: tx.destinationContainerId)
                if (after == tx) continue
                changed[tx.id] = after
                reasons.getOrPut(tx.id) { linkedSetOf() } += CorrectionReason.ACCOUNT
            }
        }

        private val undetermined = mutableListOf<StatementLine>()
        private val joins = mutableListOf<PlannedJoin>()
        /** Movements an undetermined line may be: they are still looked at when their rate is known. */
        private val doubted = hashSetOf<String>()

        /** The lines that met a movement by likeness alone: line, movement, and the fee's own row inside the line. */
        fun meetings(): Map<String, Pair<String, String?>> {
            pairAll(weak = false)
            return settled.filterKeys { it in answered }.mapValues { (line, movement) -> movement to feesInside[line] }
        }

        private fun pairAll(weak: Boolean) {
            for (days in listOf(0, 1, 3, 5)) pair(days)
            for (days in listOf(0, 1, 3)) pairPlaceless(days)
            pairFeesInside()
            fun here(line: StatementLine, side: Side) = side.container == line.account.containerId
            fun same(line: StatementLine, side: Side) = side.exact && side.signed.compareTo(line.signed) == 0
            fun apart(line: StatementLine, side: Side) = (line.signed - side.signed).abs()
            // The same movement, a few halalas or a bank's own rate apart: the bank's figure stands. Every movement of these
            // days has a line, so among several alike each takes the nearest one that is free and none is added beside its own.
            pairGroups(1, CorrectionReason.AMOUNT) { line, side -> if (side.exact && here(line, side) && close(line.signed, side.signed)) apart(line, side) else null }
            // One part in a hundred away weighs as much as a day away.
            pairGroups(3, CorrectionReason.AMOUNT) { line, side ->
                if (!side.exact && !side.guessed && here(line, side) && converted(line.signed, side.signed) && !side.date.isAfter(line.date.plusDays(1)))
                    apart(line, side).multiply(BigDecimal(100)).divide(line.signed.abs(), 4, java.math.RoundingMode.HALF_UP) + BigDecimal(distance(line, side)) else null }
            pairWithoutRate()
            if (!weak) return
            pairUnique(1, CorrectionReason.TYPE) { line, side -> side.exact && here(line, side) && surelyPrinted(side) && side.signed.negate().compareTo(line.signed) == 0 }
            pairGroups(1, CorrectionReason.ACCOUNT) { line, side -> if (onWrongAccount(line, side) && surelyPrinted(side) && same(line, side)) BigDecimal.ZERO else null }
        }

        fun plan(): StatementPlan {
            settleKnown()
            pairAll(weak = true)
            val left = mutableListOf<StatementLine>()
            val covered = mutableListOf<SetAsideFact>()
            meetSetAside(left, covered)
            otherSides()
            joinToldSides()
            open.toList().forEach { add(listOf(it), single(it)) }
            val replaced = facts.ledger.filter { fact -> fact.inferred && listOfNotNull(fact.transaction.sourceContainerId, fact.transaction.destinationContainerId)
                .any { covers(it, dateOf(fact.transaction), 1) } }.map { it.transaction }
            val corrected = changed.mapNotNull { (id, after) ->
                val before = byId.getValue(id).transaction
                if (before == after) null else PlannedCorrection(before, after, reasons[id].orEmpty())
            }
            return StatementPlan(accounts(), lines, added.values.toList(), corrected, replaced, covered, settled.toMap(), left, appOnly(),
                facts.ledger.mapTo(linkedSetOf()) { it.transaction.id } - settled.values.toSet() - replaced.map { it.id }.toSet() - doubted - joins.map { it.row.id }.toSet(), cardLinks, undetermined, ends(), identified, joins)
        }

        /**
         * A debit card spends from one account of its bank. With several accounts there, the statement itself says which:
         * nearly every movement of the card is a line of its own there, and of no other uploaded account.
         */
        private fun provenLinks(): Map<QualifiedAccount, QualifiedAccount> {
            val links = linkedMapOf<QualifiedAccount, QualifiedAccount>()
            for (card in facts.unlinkedCards) {
                val spent = facts.ledger.filter { !it.inferred && it.transaction.sourceContainerId == card.containerId && it.transaction.destinationContainerId == null &&
                    it.transaction.amount.currency == Currency.SAR }.map { it.transaction }
                val accounts = statements.flatMap { it.accounts }.distinct().filter { !it.card && it.bank == card.bank }.filter { account ->
                    val days = statements.filter { account in it.accounts }.map { it.coverage }
                    val covered = spent.filter { tx -> days.any { val day = dateOf(tx); !day.isBefore(it.periodStart) && !day.plusDays(ACCOUNT_POSTING_DAYS).isAfter(it.periodEnd) } }
                    val printed = lines.filter { it.account == account && it.signed.signum() < 0 }.toMutableList()
                    val met = covered.sortedBy { it.occurredAt }.count { tx ->
                        printed.filter { it.signed.abs().compareTo(tx.amount.amount) == 0 && ChronoUnit.DAYS.between(dateOf(tx), it.date) in 0..LINK_DAYS }
                            .minByOrNull { days(it.date, dateOf(tx)) }?.let(printed::remove) == true
                    }
                    met >= LINK_MOVEMENTS && met * 10 >= covered.size * 9
                }
                accounts.singleOrNull()?.let { links[card] = it }
            }
            return links
        }

        // region meeting lines and movements

        private fun settle(line: StatementLine, tx: FinancialTransaction) {
            settled[line.id] = tx.id
            open.remove(line)
        }

        private fun current(side: Side) = changed[side.tx.id] ?: side.tx

        /** Lines an earlier upload settled stay with their movement while it is still there. */
        private fun settleKnown() {
            for (line in lines) {
                // A row of this very line that an undone upload left, because the owner had changed it, is still its row.
                val fact = facts.settled[line.id]?.let(byId::get)?.also { known += line.id } ?: byId[line.id] ?: continue
                settle(line, fact.transaction)
                // The statement's own row of a transfer he sent himself, written before the app could tell: the same file puts it right.
                if (fact.transaction.id == line.id && !fact.decided && fact.transaction.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN) sentByHim(line)?.let { his ->
                    changed[line.id] = fact.transaction.copy(type = FinancialTransactionType.SELF_TRANSFER, sourceContainerId = his.from)
                    reasons.getOrPut(line.id) { linkedSetOf() } += CorrectionReason.TYPE
                }
                // So does a financing an older version took for income, in the statement's own row or in the message it settled.
                if (!fact.decided && fact.transaction.id !in changed && financing(fact.transaction, line)) {
                    changed[fact.transaction.id] = funded(fact.transaction)
                    reasons.getOrPut(fact.transaction.id) { linkedSetOf() } += CorrectionReason.TYPE
                }
                // One end of a move between two accounts is taken; the other end still meets its own line.
                free.firstOrNull { it.tx.id == fact.transaction.id && (it.container == line.account.containerId || it.container == null) }?.let(free::remove)
            }
        }

        private fun distance(line: StatementLine, side: Side): Int = days(line.date, side.date)

        /**
         * Whether [side]'s day lets it be the movement [line] printed. One made after the line can only be when the days the
         * statement surely holds pass it, or it is a new movement the next statement will print. A late message has its line
         * only on a day a statement covered; an end no line was printed for has no such days.
         */
        private fun inTime(line: StatementLine, side: Side): Boolean {
            if (late != null && line.id !in late) return true
            val account = line.account.containerId
            if (side.date.isAfter(line.date)) return covers(account, side.date, 0) && covers(account, side.date.plusDays(posting(line.account)), 0)
            // One of the night before the first covered day is printed on that day, as when its message came first.
            return late == null || covers(account, side.date, 0) || covers(account, side.date.plusDays(posting(line.account)), 0)
        }

        private fun posting(account: QualifiedAccount?) = if (account?.card == true) CARD_POSTING_DAYS else ACCOUNT_POSTING_DAYS

        /** Equal amounts on nearby days are interchangeable, so the nearest day and the best fitting wording win. */
        private fun pair(within: Int) {
            // A bank prints a movement on its day or later. One made after its line can only be that line's when the days
            // the statement surely holds pass it, for then it has no line of its own (a message past midnight).
            fun fits(line: StatementLine, side: Side) = inTime(line, side) && (!side.date.isAfter(line.date) || distance(line, side) <= 1)
            val byPlace = free.filter { it.exact && it.container != null }.groupBy { it.container to it.signed.stripTrailingZeros() }
            val edges = open.flatMap { line -> byPlace[line.account.containerId to line.signed.stripTrailingZeros()].orEmpty()
                .filter { distance(line, it) <= within && fits(line, it) }
                .map { Triple(distance(line, it) * 10 + unlike(line, it) + (if (it.date.isAfter(line.date)) AFTER_COST else 0), line, it) } }
            for ((_, line, side) in edges.sortedBy { it.first }) {
                if (line.id !in settled && side in free) meet(line, side, null)
            }
        }

        /**
         * A message that named no account, or a debit card no account is known for: its bank's statement says which. Like
         * [pair], equal ones are interchangeable.
         */
        private fun pairPlaceless(within: Int) {
            fun placeless(side: Side) = side.container == null || side.container in unplacedCards && within <= 1
            val edges = open.flatMap { line -> if (line.account.card) emptyList() else free.filter { it.exact && placeless(it) && it.bankId == line.account.bank.id && it.signed.compareTo(line.signed) == 0 &&
                distance(line, it) <= within && inTime(line, it) && (!it.date.isAfter(line.date) || distance(line, it) <= 1) }
                .map { Triple(distance(line, it) * 10 + unlike(line, it) + (if (it.date.isAfter(line.date)) AFTER_COST else 0), line, it) } }
            for ((_, line, side) in edges.sortedBy { it.first }) if (line.id !in settled && side in free) meet(line, side, CorrectionReason.ACCOUNT.takeIf { side.container == null })
        }

        /** Gives as many lines as possible a movement each, the likest first. [unlikeness] is null when the two cannot be one. */
        private fun pairGroups(within: Int, reason: CorrectionReason, unlikeness: (StatementLine, Side) -> BigDecimal?) {
            class Edge(val line: StatementLine, val side: Side, val days: Int, val apart: BigDecimal)
            val edges = open.flatMap { line -> free.filter { distance(line, it) <= within && inTime(line, it) }.mapNotNull { side -> unlikeness(line, side)?.let { Edge(line, side, distance(line, side), it) } } }
                .sortedWith(compareBy<Edge> { it.apart }.thenBy { it.days })
            val byLine = edges.groupBy { it.line.id }
            val taken = linkedMapOf<Side, Edge>()
            // Nearest first; a line left without one may still have it when another line can take its second choice.
            fun place(line: String, seen: MutableSet<Side>): Boolean = byLine[line].orEmpty().any { edge ->
                seen.add(edge.side) && (edge.side !in taken || place(taken.getValue(edge.side).line.id, seen)).also { if (it) taken[edge.side] = edge }
            }
            for (edge in edges) if (edge.side !in taken && taken.values.none { it.line.id == edge.line.id }) taken[edge.side] = edge
            for (line in byLine.keys) if (taken.values.none { it.line.id == line }) place(line, hashSetOf())
            taken.values.toList().forEach { meet(it.line, it.side, reason) }
        }

        /**
         * A foreign amount whose rate is not known yet is only roughly some riyals. When no more lines than such movements
         * fit, they are theirs. When more do, which one is not known: those lines wait, neither added nor asked about.
         */
        private fun pairWithoutRate() {
            fun fits(line: StatementLine, side: Side) = side.guessed && side.container == line.account.containerId && side.signed.signum() == line.signed.signum() &&
                line.signed.abs().toDouble() / side.fact.transaction.amount.amount.toDouble() in ROUGH_RATES.getValue(side.fact.transaction.amount.currency) && distance(line, side) <= 3 && inTime(line, side)
            while (true) {
                val side = free.firstOrNull { side -> open.any { fits(it, side) } } ?: return
                val group = linkedSetOf(side)
                var lines: List<StatementLine>
                do {
                    lines = open.filter { line -> group.any { fits(line, it) } }
                } while (group.addAll(free.filter { other -> lines.any { fits(it, other) } }))
                if (lines.size <= group.size) {
                    pairGroups(3, CorrectionReason.AMOUNT) { line, other -> if (line in lines && other in group && fits(line, other)) BigDecimal(distance(line, other)) else null }
                    if (open.any { it in lines }) undetermine(open.filter { it in lines }, group)
                } else undetermine(lines, group)
                free.removeAll(group)
            }
        }

        private fun undetermine(lines: List<StatementLine>, may: Collection<Side>) {
            undetermined += lines
            open.removeAll(lines)
            doubted += may.map { it.tx.id }
        }

        /** For weaker likeness: only when neither the line nor the movement has another choice. */
        private fun pairUnique(within: Int, reason: CorrectionReason, fits: (StatementLine, Side) -> Boolean) {
            val edges = open.flatMap { line -> free.filter { distance(line, it) <= within && fits(line, it) }.map { line to it } }
            val lineChoices = edges.groupingBy { it.first.id }.eachCount()
            val sideChoices = edges.groupingBy { it.second }.eachCount()
            for ((line, side) in edges) if (lineChoices[line.id] == 1 && sideChoices[side] == 1) meet(line, side, reason)
        }

        private fun meet(line: StatementLine, side: Side, reason: CorrectionReason?) {
            settle(line, side.tx)
            answered += line.id
            free.remove(side)
            if (side.fact.decided) return
            val before = current(side)
            val after = when (reason) {
                CorrectionReason.AMOUNT -> before.copy(amount = line.entry.amount)
                CorrectionReason.ACCOUNT -> onAccount(before, line)
                CorrectionReason.TYPE -> single(line).copy(id = before.id, occurredAt = before.occurredAt, occurredAtZone = before.occurredAtZone,
                    merchant = before.merchant, counterparty = before.counterparty, linkedParsedEventIds = before.linkedParsedEventIds)
                else -> before
            }
            val typed = typed(after, line)
            if (typed == before) return
            val why = reasons.getOrPut(side.tx.id) { linkedSetOf() }
            if (after != before && reason != null) why += reason
            if (typed != after) why += CorrectionReason.TYPE
            changed[side.tx.id] = typed
        }

        /**
         * A bank may print one line for a transfer and its fee that the app keeps as two rows, or a fee and its tax as
         * two lines for the app's one row. Either way nothing is added twice.
         */
        private fun pairFeesInside() {
            for (line in open.toList()) {
                val near = free.filter { it.exact && it.container == line.account.containerId && distance(line, it) <= 1 && inTime(line, it) && it.signed.signum() == line.signed.signum() }
                val fees = near.filter { it.tx.type == FinancialTransactionType.FEE }
                val whole = near.filter { it.tx.type != FinancialTransactionType.FEE }.flatMap { side ->
                    fees.filter { (side.signed + it.signed).compareTo(line.signed) == 0 }.map { side to it } }
                val chosen = whole.firstOrNull { (side, fee) -> fee.tx.id == TransactionAssembler.feeCompanionId(side.tx.id) } ?: whole.singleOrNull() ?: continue
                settle(line, chosen.first.tx)
                answered += line.id
                feesInside[line.id] = chosen.second.tx.id
                free.remove(chosen.first)
                free.remove(chosen.second)
            }
            for (side in free.toList().filter { it.exact && it.container != null && it.signed.signum() < 0 }) {
                val near = open.filter { it.account.containerId == side.container && distance(it, side) <= 1 && inTime(it, side) && it.signed.signum() < 0 }
                val parts = near.flatMap { line -> near.filter { it.kind == StatementLineKind.FEE && it !== line && (line.signed + it.signed).compareTo(side.signed) == 0 }
                    .map { setOf(line, it) } }.distinct().singleOrNull() ?: continue
                parts.forEach { settle(it, side.tx); answered += it.id }
                free.remove(side)
            }
        }

        private fun close(line: BigDecimal, side: BigDecimal): Boolean = line.signum() == side.signum() &&
            (line - side).abs() <= NEAR && (line - side).abs() <= line.abs().multiply(NEAR_SHARE).max(HALALAS)

        private fun converted(line: BigDecimal, side: BigDecimal): Boolean = line.signum() == side.signum() && side.signum() != 0 &&
            line.toDouble() / side.toDouble() in CONVERSION

        /** The app put it on another account of the same bank, whose own statement for that day does not show it. */
        private fun onWrongAccount(line: StatementLine, side: Side): Boolean {
            val container = side.container ?: return false
            val account = byContainer[container] ?: return false
            return container != line.account.containerId && account.bank == line.account.bank && account.card == line.account.card && covers(container, side.date, 0)
        }

        private fun unlike(line: StatementLine, side: Side): Int = when (line.kind) {
            StatementLineKind.FEE -> if (side.tx.type == FinancialTransactionType.FEE) 0 else 2
            StatementLineKind.CARD_PAYMENT -> if (side.tx.type == FinancialTransactionType.CREDIT_CARD_PAYMENT) 0 else 1
            StatementLineKind.CASH_WITHDRAWAL -> if (side.tx.type == FinancialTransactionType.CASH_WITHDRAWAL) 0 else 1
            StatementLineKind.TRANSFER -> if (side.tx.type in TRANSFERS) 0 else 1
            else -> if (side.tx.type == FinancialTransactionType.FEE) 2 else 0
        }

        private fun meetSetAside(left: MutableList<StatementLine>, covered: MutableList<SetAsideFact>) {
            val waiting = facts.setAside.toMutableList()
            for (line in open.toList()) {
                val cards = cardAccounts.filterValues { it == line.account.containerId }.keys.mapTo(hashSetOf()) { it.takeLast(4) }
                val digits = cards + line.account.accountMasked.takeLast(4)
                fun distance(fact: SetAsideFact) = days(line.date, fact.at.atZone(zone).toLocalDate())
                val met = waiting.filter { it.bankId == line.account.bank.id && it.incoming == line.signed.signum() > 0 && it.amount.compareTo(line.signed.abs()) == 0 &&
                    (it.last4 == null || it.last4.takeLast(4) in digits) && distance(it) <= SET_ASIDE_DAYS }.minByOrNull(::distance) ?: continue
                waiting.remove(met)
                if (met.ignoredByOwner) { left += line; open.remove(line) } else covered += met
            }
        }

        // endregion
        // region moves between the owner's own accounts

        /** Fills in the other end of a move whose first end is a movement, or another line, of the owner's. */
        private fun otherSides() {
            val used = hashSetOf<String>()
            for (line in open.toList()) {
                fun fits(line: StatementLine) = sides.filter { side -> side.exact && side.container != null && side.container != line.account.containerId && !side.fact.decided &&
                    side.tx.id !in used && side.container in byContainer && missesOtherEnd(current(side), line) && opposite(line.signed, side.signed) &&
                    distance(line, side) <= window(line) && related(line, side) }
                val sides = fits(line)
                // Two equal transfers and their two lines go together in order; one line that could be either stays alone.
                val alike = open.count { it.account == line.account && it.signed.compareTo(line.signed) == 0 && fits(it).any(sides::contains) }
                val side = sides.singleOrNull() ?: sides.takeIf { alike == it.size }?.minByOrNull { distance(line, it) } ?: continue
                used += side.tx.id
                val before = current(side)
                settle(line, side.tx)
                changed[side.tx.id] = before.copy(
                    type = if (line.account.card || byContainer.getValue(requireNotNull(side.container)).card) FinancialTransactionType.CREDIT_CARD_PAYMENT else FinancialTransactionType.SELF_TRANSFER,
                    sourceContainerId = if (line.signed.signum() < 0) line.account.containerId else before.sourceContainerId,
                    destinationContainerId = if (line.signed.signum() > 0) line.account.containerId else before.destinationContainerId,
                    categoryId = null)
                reasons.getOrPut(side.tx.id) { linkedSetOf() } += CorrectionReason.OTHER_SIDE
            }
            for (out in open.filter { it.signed.signum() < 0 }) {
                val into = open.filter { it.signed.signum() > 0 && it.account != out.account && opposite(it.signed, out.signed) &&
                    days(it.date, out.date) <= window(it) && related(out, it) }.minByOrNull { days(it.date, out.date) } ?: continue
                add(listOf(out, into), row(out, if (into.account.card) FinancialTransactionType.CREDIT_CARD_PAYMENT else FinancialTransactionType.SELF_TRANSFER,
                    out.account.containerId, into.account.containerId))
            }
        }

        /**
         * Two messages told of the two sides of one move, too far apart in time to be taken for one, so it stood as spending
         * and as income. The two lines say whose they are. Only a pair that fits no other is joined.
         */
        private fun joinToldSides() {
            fun row(line: StatementLine) = settled[line.id]?.let(byId::get)?.takeIf { !it.inferred && !it.decided && it.transaction.id !in added && line.id !in known }
            fun half(line: StatementLine): FinancialTransaction? {
                val tx = (row(line) ?: return null).transaction.let { changed[it.id] ?: it }
                val out = line.signed.signum() < 0
                return tx.takeIf { it.type in TRANSFERS && !line.account.card && (if (out) it.sourceContainerId else it.destinationContainerId).let { id -> cardAccounts[id] ?: id } == line.account.containerId &&
                    (if (out) it.destinationContainerId else it.sourceContainerId) == null &&
                    // The side that goes takes nothing else with it; the one that stays keeps the fee its message told of.
                    (out || TransactionAssembler.feeCompanionId(it.id) !in byId) }
            }
            val halves = lines.filter { half(it) != null }
            fun fits(out: StatementLine, into: StatementLine) = out.account != into.account && opposite(out.signed, into.signed) && days(out.date, into.date) <= 1 && related(out, into)
            val (outs, ins) = halves.partition { it.signed.signum() < 0 }
            for (out in outs) {
                val into = ins.singleOrNull { fits(out, it) } ?: continue
                if (outs.count { fits(it, into) } != 1) continue
                val stays = half(out) ?: continue
                val goes = half(into) ?: continue
                if (stays.id == goes.id) continue
                changed[stays.id] = stays.copy(type = FinancialTransactionType.SELF_TRANSFER, sourceContainerId = out.account.containerId, destinationContainerId = into.account.containerId, categoryId = null)
                reasons.getOrPut(stays.id) { linkedSetOf() } += CorrectionReason.OTHER_SIDE
                changed.remove(goes.id)
                joins += PlannedJoin(byId.getValue(goes.id).transaction, stays.id)
                settled[into.id] = stays.id
            }
        }

        /**
         * A movement on [other] that may be this transfer as that account's own message told of it, or as the owner decided
         * it, and that was not joined with it: writing [other] as the second end would move its money twice.
         */
        private fun toldElsewhere(line: StatementLine, other: String): Boolean = sides.any { side -> side.container == other && side.exact && opposite(line.signed, side.signed) &&
            distance(line, side) <= CARD_PAYMENT_DAYS && settled[line.id] != side.tx.id && current(side).let { it.sourceContainerId == null || it.destinationContainerId == null || side.fact.decided } }

        private fun window(line: StatementLine) = if (line.account.card) CARD_PAYMENT_DAYS else 1

        private fun opposite(a: BigDecimal, b: BigDecimal) = a.signum() != 0 && (a + b).signum() == 0

        private fun missesOtherEnd(tx: FinancialTransaction, line: StatementLine): Boolean = when (tx.type) {
            FinancialTransactionType.EXTERNAL_TRANSFER_OUT, FinancialTransactionType.EXPENSE -> line.signed.signum() > 0 && tx.destinationContainerId == null
            FinancialTransactionType.CREDIT_CARD_PAYMENT, FinancialTransactionType.SELF_TRANSFER ->
                if (line.signed.signum() > 0) tx.destinationContainerId == null else tx.sourceContainerId == null
            FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.INCOME -> line.signed.signum() < 0 && tx.sourceContainerId == null
            else -> false
        }

        /** The two ends name each other, or the owner, or are a card's repayment from its own bank. Equal amounts alone prove nothing. */
        private fun related(line: StatementLine, side: Side): Boolean {
            val other = byContainer.getValue(requireNotNull(side.container))
            if (line.account.card) return line.kind == StatementLineKind.CARD_PAYMENT && other.bank == line.account.bank &&
                (side.tx.type == FinancialTransactionType.CREDIT_CARD_PAYMENT || lineOf(side)?.kind == StatementLineKind.CARD_PAYMENT)
            // The card's own message told of the repayment this line paid.
            if (line.kind == StatementLineKind.CARD_PAYMENT) return other.card && other.bank == line.account.bank && side.tx.type == FinancialTransactionType.CREDIT_CARD_PAYMENT &&
                own(line).let { it == null || it.account == other }
            if (line.kind != StatementLineKind.TRANSFER && line.kind != StatementLineKind.OTHER) return false
            return own(line)?.account == other || lineOf(side)?.let { own(it)?.account } == line.account ||
                StatementLineReading.namesOwner(line.entry, facts.ownerNames) || namesOwner(side.tx)
        }

        private fun related(out: StatementLine, into: StatementLine): Boolean {
            val named = own(out)?.account
            // Cash advanced by the card and put into the account: the card's line and the account's are one move.
            if (out.account.card && StatementLineReading.fromHisCard(into.entry.description)) return out.account.bank == into.account.bank && out.kind == StatementLineKind.CASH_WITHDRAWAL
            if (into.account.card) return into.kind == StatementLineKind.CARD_PAYMENT && out.kind == StatementLineKind.CARD_PAYMENT &&
                out.account.bank == into.account.bank && (named == null || named == into.account)
            if (listOf(out, into).any { it.kind != StatementLineKind.TRANSFER && it.kind != StatementLineKind.OTHER }) return false
            return named == into.account || own(into)?.account == out.account ||
                StatementLineReading.namesOwner(out.entry, facts.ownerNames) && StatementLineReading.namesOwner(into.entry, facts.ownerNames)
        }

        private fun lineOf(side: Side): StatementLine? = lines.firstOrNull { settled[it.id] == side.tx.id && it.account.containerId == side.container }

        private fun namesOwner(tx: FinancialTransaction) = tx.counterparty.let { name -> facts.ownerNames.any { TransactionMatcher.sameHolderName(it, name) } }

        private fun own(line: StatementLine) = StatementLineReading.ownNamed(line.entry, line.kind, byContainer.values)

        private val transfers by lazy { lines.filter { it.kind == StatementLineKind.TRANSFER }.groupBy { it.account to (it.signed.signum() < 0) } }
        /** What follows each word, by account: the bank's own wording comes before many words, a name before one. */
        private val followers by lazy {
            lines.groupBy { it.account }.mapValues { (_, printed) ->
                val next = hashMapOf<String, MutableSet<String>>()
                printed.forEach { line -> StatementLineReading.tokens(line.entry).zipWithNext { a, b -> next.getOrPut(a) { hashSetOf() } += b } }
                next
            }
        }

        private fun namesHim(line: StatementLine) = StatementLineReading.partyIsOwner(line.entry, facts.ownerNames) { (followers[line.account]?.get(it)?.size ?: 0) >= LEADS_IN }

        /**
         * Money the owner sent himself, to a bank the line gives no number for. Money in may print him as the one it reached,
         * and a bank that prints the holder on most transfers says nothing by it.
         */
        private fun toHimself(line: StatementLine): Boolean {
            if (line.kind != StatementLineKind.TRANSFER || line.signed.signum() > 0 || facts.ownerNames.isEmpty() || !namesHim(line)) return false
            val alike = transfers.getValue(line.account to (line.signed.signum() < 0))
            return alike.count(::namesHim) * 2 <= alike.size
        }

        private inner class SentByHim(val from: String?)

        /** Money in that the owner sent from his account in the bank the line names; [SentByHim.from] is that account when he has one there. */
        private fun sentByHim(line: StatementLine): SentByHim? {
            fun bank(it: StatementLine) = StatementLineReading.sentByOwnerFrom(it.entry, facts.ownerNames)?.takeIf { bank -> bank != it.account.bank }
            if (line.kind != StatementLineKind.TRANSFER || line.signed.signum() < 0 || line.account.card || facts.ownerNames.isEmpty()) return null
            val bank = bank(line) ?: return null
            val alike = transfers.getValue(line.account to false)
            if (alike.count { bank(it) != null } * 2 > alike.size) return null
            val his = byContainer.values.filter { !it.card && it.bank == bank }
            if (his.isEmpty()) return null
            return SentByHim(his.singleOrNull()?.containerId?.takeUnless { toldElsewhere(line, it) })
        }

        // endregion
        // region the rows

        private fun add(of: List<StatementLine>, tx: FinancialTransaction) {
            added[tx.id] = tx
            of.forEach { settle(it, tx) }
        }

        private fun row(line: StatementLine, type: FinancialTransactionType, source: String?, destination: String?, category: String? = null): FinancialTransaction {
            val name = StatementLineReading.name(line.entry)
            val person = type == FinancialTransactionType.EXTERNAL_TRANSFER_IN || type == FinancialTransactionType.EXTERNAL_TRANSFER_OUT
            return FinancialTransaction(id = line.id, type = type, amount = line.entry.amount,
                occurredAt = (line.entry.bookedAtTime ?: line.date.atTime(NOON)).atZone(zone).toInstant(),
                sourceContainerId = source, destinationContainerId = destination, merchant = name.takeUnless { person }, counterparty = name.takeIf { person },
                categoryId = category, linkedParsedEventIds = emptyList(), occurredAtZone = zone.id)
        }

        /** A line that stands alone, as the bank's wording and side say. */
        private fun single(line: StatementLine): FinancialTransaction {
            val here = line.account.containerId
            val out = line.signed.signum() < 0
            val named = own(line)?.takeIf { it.sure || StatementLineReading.namesOwner(line.entry, facts.ownerNames) }?.account?.containerId
            val own = named?.takeUnless { toldElsewhere(line, it) }
            fun on(type: FinancialTransactionType, category: String? = null) = row(line, type, here.takeIf { out }, here.takeUnless { out }, category)
            val row = when (line.kind) {
                StatementLineKind.INSTALLMENT_PLAN -> on(FinancialTransactionType.ADJUSTMENT, PLAN_CATEGORY)
                StatementLineKind.FEE -> on(FinancialTransactionType.FEE)
                StatementLineKind.FEE_RETURNED -> on(if (out) FinancialTransactionType.FEE else FinancialTransactionType.REFUND)
                StatementLineKind.CASH_WITHDRAWAL -> on(if (out) FinancialTransactionType.CASH_WITHDRAWAL else FinancialTransactionType.REFUND)
                // Cash the owner put in is his own money changing place.
                StatementLineKind.CASH_DEPOSIT -> on(if (out) FinancialTransactionType.EXPENSE else FinancialTransactionType.SELF_TRANSFER)
                StatementLineKind.CARD_PAYMENT -> if (out) row(line, FinancialTransactionType.CREDIT_CARD_PAYMENT, here, own)
                    else on(if (line.account.card) FinancialTransactionType.CREDIT_CARD_PAYMENT else FinancialTransactionType.REFUND)
                StatementLineKind.BILL -> on(if (out) FinancialTransactionType.BILL_PAYMENT else FinancialTransactionType.REFUND)
                // Money that reaches a financing's own account is the owner's payment arriving, not income.
                // A transfer to the lender by name pays the financing off, as when a message tells of it; a deduction is an installment.
                StatementLineKind.LOAN -> if (out && StatementLineReading.isTransfer(line.entry) && FinanceCompanyPolicy.companyIn(line.entry.description) != null)
                    on(FinancialTransactionType.EXTERNAL_TRANSFER_OUT).copy(counterparty = FinanceCompanyPolicy.companyIn(line.entry.description))
                    else if (out) on(FinancialTransactionType.LOAN_REPAYMENT) else on(FinancialTransactionType.ADJUSTMENT, FUNDED_CATEGORY)
                StatementLineKind.SALARY -> on(FinancialTransactionType.INCOME)
                StatementLineKind.TRANSFER, StatementLineKind.OTHER -> when {
                    own != null -> row(line, FinancialTransactionType.SELF_TRANSFER, if (out) here else own, if (out) own else here)
                    named != null || toHimself(line) -> on(FinancialTransactionType.SELF_TRANSFER)
                    sentByHim(line) != null -> row(line, FinancialTransactionType.SELF_TRANSFER, sentByHim(line)?.from, here)
                    fromALender(line) -> on(FinancialTransactionType.ADJUSTMENT, FUNDED_CATEGORY)
                    line.kind == StatementLineKind.OTHER -> on(if (out) FinancialTransactionType.EXPENSE else FinancialTransactionType.INCOME)
                    else -> on(if (out) FinancialTransactionType.EXTERNAL_TRANSFER_OUT else FinancialTransactionType.EXTERNAL_TRANSFER_IN)
                }
                StatementLineKind.PURCHASE, StatementLineKind.REFUND -> on(if (out) FinancialTransactionType.EXPENSE else FinancialTransactionType.REFUND)
            }
            return FinanceCompanyPolicy.asRepayment(row)
        }

        /** Money in that its line words as a plain transfer, or as nothing at all, from a finance company: the financing itself. */
        private fun fromALender(line: StatementLine): Boolean = line.signed.signum() > 0 && !line.account.card &&
            (line.kind == StatementLineKind.TRANSFER || line.kind == StatementLineKind.OTHER) && FinanceCompanyPolicy.isLenderCutAfter(StatementLineReading.wholeName(line.entry), StatementLineReading.NAME_WORDS)

        /** Income by its row, and by its line money from a finance company. A salary is not: he may work for one. */
        private fun financing(tx: FinancialTransaction, line: StatementLine): Boolean =
            (tx.type == FinancialTransactionType.EXTERNAL_TRANSFER_IN || tx.type == FinancialTransactionType.INCOME && tx.id == line.id && line.kind == StatementLineKind.OTHER) &&
                tx.sourceContainerId == null && !salary(tx) && (tx.id == line.id || namesNoOther(tx, facts.ownerNames)) && fromALender(line)

        private fun salary(tx: FinancialTransaction): Boolean = byId[tx.id]?.salary == true

        private fun funded(tx: FinancialTransaction) = tx.copy(type = FinancialTransactionType.ADJUSTMENT, categoryId = FUNDED_CATEGORY)

        private fun onAccount(tx: FinancialTransaction, line: StatementLine): FinancialTransaction =
            if (line.signed.signum() < 0) tx.copy(sourceContainerId = line.account.containerId) else tx.copy(destinationContainerId = line.account.containerId)

        /** The type only changes when the bank's wording is plain and the app had no more than a general one. */
        private fun typed(tx: FinancialTransaction, line: StatementLine): FinancialTransaction {
            if (tx.type !in GENERAL || line.account.card) return tx
            val out = line.signed.signum() < 0
            val named = own(line)?.takeUnless { toldElsewhere(line, it.account.containerId) }
            val otherEnd = if (out) tx.destinationContainerId else tx.sourceContainerId
            val his = !namesAnother(tx, facts.ownerNames)
            val unnamed = namesNoOther(tx, facts.ownerNames)
            return when {
                line.kind == StatementLineKind.TRANSFER && named?.sure == true && otherEnd == null -> tx.copy(type = FinancialTransactionType.SELF_TRANSFER, categoryId = null,
                    sourceContainerId = if (out) tx.sourceContainerId else named.account.containerId, destinationContainerId = if (out) named.account.containerId else tx.destinationContainerId)
                line.kind == StatementLineKind.TRANSFER && otherEnd == null && toHimself(line) && his -> tx.copy(type = FinancialTransactionType.SELF_TRANSFER, categoryId = null)
                otherEnd == null && sentByHim(line) != null && his ->
                    tx.copy(type = FinancialTransactionType.SELF_TRANSFER, sourceContainerId = sentByHim(line)?.from, categoryId = null)
                // Its message could only say it came in: cash of his own, or a financing paid out to him, is no income.
                !out && line.kind == StatementLineKind.CASH_DEPOSIT && otherEnd == null && unnamed -> tx.copy(type = FinancialTransactionType.SELF_TRANSFER, categoryId = null)
                !out && line.kind == StatementLineKind.LOAN && unnamed && !salary(tx) -> funded(tx)
                financing(tx, line) -> funded(tx)
                line.kind == StatementLineKind.CARD_PAYMENT && out && named != null ->
                    tx.copy(type = FinancialTransactionType.CREDIT_CARD_PAYMENT, destinationContainerId = named.account.containerId, categoryId = null)
                line.kind == StatementLineKind.CASH_WITHDRAWAL && out -> tx.copy(type = FinancialTransactionType.CASH_WITHDRAWAL, destinationContainerId = null)
                line.kind == StatementLineKind.FEE && tx.type == FinancialTransactionType.EXPENSE -> tx.copy(type = FinancialTransactionType.FEE)
                else -> tx
            }
        }

        // endregion

        /** Every end the plan settled, and the named other ends no line of this upload speaks for. */
        private fun ends(): List<MovementEnd> {
            val ofLines = lines.filter { it.id in settled && it.id !in known }.map { MovementEnd(settled.getValue(it.id), it.account, it.signed, it.date, it.kind, it.id, it.id in answered) }
            val spoken = ofLines.mapTo(hashSetOf()) { it.movementId to it.account.containerId }
            fun named(tx: FinancialTransaction, before: FinancialTransaction?) = listOf(tx.sourceContainerId to true, tx.destinationContainerId to false).mapNotNull { (id, out) ->
                val account = byContainer[cardAccounts[id] ?: id ?: return@mapNotNull null] ?: return@mapNotNull null
                if (tx.id to account.containerId in spoken || before != null && id == (if (out) before.sourceContainerId else before.destinationContainerId).let { identified[it]?.containerId ?: it }) return@mapNotNull null
                MovementEnd(tx.id, account, if (out) tx.amount.amount.negate() else tx.amount.amount, dateOf(tx),
                    if (tx.type == FinancialTransactionType.CREDIT_CARD_PAYMENT) StatementLineKind.CARD_PAYMENT else StatementLineKind.TRANSFER, null, answered = false)
            }
            val waiting = undetermined.map { MovementEnd("", it.account, it.signed, it.date, it.kind, it.id, answered = false) }
            return ofLines + waiting + added.values.flatMap { named(it, null) } + changed.values.flatMap { named(it, byId.getValue(it.id).transaction) }
        }

        private fun sidesOf(fact: LedgerFact): List<Side> {
            val tx = fact.transaction
            val exact = tx.amount.currency == Currency.SAR
            val riyals = if (exact) tx.amount.amount else fact.riyals ?: tx.amount.amount
            fun container(id: String) = cardAccounts[id] ?: id
            val out = tx.sourceContainerId?.let { Side(fact, container(it), riyals.negate(), exact) }
            val into = tx.destinationContainerId?.let { Side(fact, container(it), riyals, exact) }
            // From an account to the card that spends from it: nothing moves on the account's own statement.
            if (out != null && into != null && out.container == into.container) return emptyList()
            if (out != null || into != null) return listOfNotNull(out, into)
            return listOf(Side(fact, null, if (tx.type in INCOMING) riyals else riyals.negate(), exact))
        }

        private fun covers(container: String, date: LocalDate, slack: Long): Boolean = coverage[cardAccounts[container] ?: container].orEmpty()
            .any { !date.isBefore(it.periodStart.minusDays(slack)) && !date.isAfter(it.periodEnd.plusDays(slack)) }

        /** The last days of a statement may still be on their way to the bank, so what they miss is not said to be missing. */
        private fun appOnly(): List<FinancialTransaction> = free.filter { !it.fact.decided && it.tx.id !in doubted && surelyPrinted(it) }.map { it.tx }.distinctBy { it.id }

        private fun surelyPrinted(side: Side): Boolean {
            val container = side.container ?: return false
            return covers(container, side.date, 0) && covers(container, side.date.plusDays(posting(byContainer[container])), 0)
        }

        private fun accounts(): List<AccountPlan> = statements.flatMap { s -> s.accounts.map { it to s } }.groupBy({ it.first }, { it.second }).map { (account, files) ->
            val newest = files.maxBy { it.coverage.periodEnd }
            val end = newest.coverage.periodEnd
            val inside = lines.filter { it.account == account }
            val known = inside.mapNotNullTo(hashSetOf()) { settled[it.id] }
            // The last covered day may hold movements made after the statement was: they come after its last line.
            val last = known.mapNotNull { id -> (changed[id] ?: added[id] ?: byId[id]?.transaction)?.occurredAt }.filter { it.atZone(zone).toLocalDate() == end }.maxOrNull()
            val closedAt = newest.madeAt?.takeIf { it.atZone(zone).toLocalDate() == end } ?: last ?: end.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1)
            val closing = newest.proof?.closing ?: newest.balances.firstOrNull { it.accountMasked == account.accountMasked }?.closing?.amount
            fun sum(of: List<Side>) = of.fold(BigDecimal.ZERO) { sum, side -> sum + side.signed }
            val open = sides.filter { it.container == account.containerId && it.tx.id !in known && !it.guessed }
            val later = sum(open.filter { it.tx.occurredAt.isAfter(closedAt) })
            // Bought by the last days and still on its way to the bank's books: the closing does not hold it.
            val unprinted = sum(open.filter { !it.tx.occurredAt.isAfter(closedAt) && covers(account.containerId, it.date, 0) && !surelyPrinted(it) })
            val paying = AccountHiddenMoves.payingAccounts(facts.ledger.map { it.transaction })
            val arrived = AccountHiddenMoves.arrivals(account.containerId, facts.ledger.map { it.transaction }.filter { it.occurredAt.isAfter(closedAt) }, paying)
            AccountPlan(account, StatementCoverage(files.minOf { it.coverage.periodStart }, end), inside.size, closing,
                closing?.takeUnless { account.card }?.add(later)?.add(unprinted)?.add(arrived), closedAt, account in newAccounts, unprinted)
        }
    }

    companion object {
        /** A purchase moved to installments, and each installment of it: the purchase was counted when it was made. */
        /** A message that names someone else in full knows whose money it was better than the wording of a line. */
        fun namesAnother(tx: FinancialTransaction, ownerNames: Set<String>): Boolean =
            TransactionMatcher.isFullHolderName(tx.counterparty) && ownerNames.none { TransactionMatcher.sameHolderName(tx.counterparty, it) }

        /**
         * Nobody is named but the owner or a finance company. Money from anyone else is income (D-010), however short the
         * name, so only then does a line's wording make what came in cash of his own or a financing.
         */
        fun namesNoOther(tx: FinancialTransaction, ownerNames: Set<String>): Boolean =
            tx.counterparty.isNullOrBlank() || FinanceCompanyPolicy.isLender(tx.counterparty) ||
                ownerNames.any { TransactionMatcher.sameHolderName(tx.counterparty, it) }

        const val PLAN_CATEGORY = "statement:installment-plan"
        /** The owner's own payment as it reaches the financing's account; it was counted where it left. */
        const val FUNDED_CATEGORY = FinanceCompanyPolicy.FUNDED
        private val NOON: LocalTime = LocalTime.NOON
        private val NEAR = BigDecimal("1.00")
        private val HALALAS = BigDecimal("0.10")
        private val NEAR_SHARE = BigDecimal("0.02")
        private val CONVERSION = 0.97..1.15
        private const val SET_ASIDE_DAYS = 3
        private const val CARD_PAYMENT_DAYS = 3
        /** How late a movement may reach the bank's own books. */
        internal const val CARD_POSTING_DAYS = 4L
        internal const val ACCOUNT_POSTING_DAYS = 1L
        private const val AFTER_COST = 25
        /** What a unit may have cost in riyals, the bank's own share included, when that day's rate is not known. */
        private val ROUGH_RATES = mapOf(Currency.USD to 3.6..4.35, Currency.EUR to 3.6..5.4, Currency.GBP to 4.2..6.2, Currency.SAR to 1.0..1.0)
        private const val LINK_DAYS = 3L
        private const val LEADS_IN = 4
        private const val LINK_MOVEMENTS = 3
        private val TRANSFERS = setOf(FinancialTransactionType.SELF_TRANSFER, FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.EXTERNAL_TRANSFER_OUT)
        private val INCOMING = setOf(FinancialTransactionType.INCOME, FinancialTransactionType.EXTERNAL_TRANSFER_IN, FinancialTransactionType.REFUND)
        private val GENERAL = setOf(FinancialTransactionType.EXPENSE, FinancialTransactionType.INCOME, FinancialTransactionType.UNKNOWN,
            FinancialTransactionType.EXTERNAL_TRANSFER_OUT, FinancialTransactionType.EXTERNAL_TRANSFER_IN)
    }
}

/** The lines of several statements, each movement once. */
object StatementLines {
    const val ID_PREFIX = "statement:"

    /**
     * Two files may cover the same days. A movement is then printed in both, so on each day an amount counts as often as
     * the file that shows it most. The id is the account, day, side, amount and place among equal ones: the same line
     * in a later or longer statement is the same id. A card purchase that reached the bank late is printed in the cycle
     * after its own day; it is no repetition of an equal one the cycle before printed, so it also carries its cycle.
     */
    fun merge(statements: List<ParsedBankStatement>): List<StatementLine> {
        val lines = linkedMapOf<String, StatementLine>()
        for (statement in statements) {
            val seen = hashMapOf<String, Int>()
            for (entry in StatementFeeNetting.net(statement).entries) {
                val key = listOf(entry.account.containerId, entry.bookedDate, entry.direction,
                    entry.amount.amount.setScale(Money.SCALE).toPlainString(), entry.amount.currency,
                    statement.coverage.periodStart.takeIf { entry.account.card && entry.bookedDate.isBefore(it) }?.let { "late $it" }).filterNotNull().joinToString("|")
                val place = (seen[key] ?: 0) + 1
                seen[key] = place
                val id = ID_PREFIX + MessageDigest.getInstance("SHA-256").digest("$key|$place".toByteArray()).joinToString("") { "%02x".format(it) }
                lines.putIfAbsent(id, StatementLine(id, entry, StatementLineReading.kind(entry)))
            }
        }
        return lines.values.toList()
    }
}
