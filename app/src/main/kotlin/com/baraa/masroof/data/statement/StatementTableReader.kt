package com.baraa.masroof.data.statement

import com.baraa.masroof.domain.statement.StatementRejection
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** One movement of a statement: [signed] is what it did to the account's balance, or to what is left of the card's limit. */
data class StatementMovement(val date: LocalDate, val signed: BigDecimal, val balance: BigDecimal?, val description: String)

/** What a statement proved about itself. [card]: a credit card's statement; [opening] and [closing] are then what is owed on it. */
data class StatementReading(val card: Boolean, val movements: List<StatementMovement>, val opening: BigDecimal, val closing: BigDecimal,
    val periodStart: LocalDate, val periodEnd: LocalDate,
    /** What is printed above the first movement: the part that says whose statement this is. */
    val heading: String = "", internal val firstRow: Int? = null)

/**
 * Reads the movement table of a statement from where its dates and amounts stand, whatever the bank's layout.
 *
 * Nothing is taken from the layout alone. Every way of reading the columns is tried, and one is accepted only when the
 * statement's own figures prove it to the halala:
 * - an account: the balance before, and every movement up to the next printed balance, give that balance;
 * - a card: the amount brought forward and the movements give each amount brought forward after it, or the summary line
 *   (previous, purchases, payments, fees, tax, new) equals both itself and the movements.
 *
 * A figure printed outside the table that should agree and does not, rejects the whole statement: part of a statement
 * is never applied.
 */
object StatementTableReader {
    sealed interface Result {
        data class Read(val reading: StatementReading) : Result
        data class Refused(val reason: StatementRejection) : Result
    }

    private class Entry(val row: StatementRow, val day: DayInYear, val amounts: List<PrintedMoney>)

    private data class Column(val from: Float, val to: Float) {
        fun holds(money: PrintedMoney) = money.x < to && money.endX > from
        fun holds(date: PrintedDate) = date.x < to && date.endX > from
    }

    fun read(pages: StatementPages): Result {
        val rows = pages.rows
        val printedDates = rows.flatMap { row -> row.dates.mapNotNull { it.date.full } }
        val latest = printedDates.maxOrNull()
        val found = accounts(rows, latest) ?: cards(rows, latest) ?: empty(rows)
        if (found is Result.Refused) return found
        if (found is Result.Read) return Result.Read(found.reading.copy(heading = heading(rows, found.reading)))
        val movementLike = rows.count { it.dates.isNotEmpty() && it.money.isNotEmpty() }
        return Result.Refused(if (movementLike >= MOVEMENT_LIKE_ROWS) StatementRejection.DOES_NOT_ADD_UP else StatementRejection.UNRECOGNIZED)
    }

    private fun heading(rows: List<StatementRow>, reading: StatementReading): String {
        val first = reading.firstRow ?: return rows.joinToString("\n") { it.text }
        return rows.filter { it.index < first }.joinToString("\n") { it.text }
    }

    // region an account, proved by its balances

    private fun accounts(rows: List<StatementRow>, latest: LocalDate?): Result? {
        val dateColumn = dateColumn(rows.filter { it.money.isNotEmpty() || it.dates.isNotEmpty() }) ?: return null
        val tableRows = rows.filter { row -> row.money.isNotEmpty() && dateNear(rows, row, dateColumn) }
        val columns = columns(tableRows.flatMap { it.money })
        if (columns.size < 2) return null
        var refused: Result? = null
        for (balance in listOf(columns.first(), columns.last()) + columns.drop(1).dropLast(1)) {
            val others = columns - balance
            val choices = others.map { listOf(it) } + others.flatMap { a -> others.filter { it != a }.map { b -> listOf(a, b) } }
            for (amounts in choices.sortedBy { it.size }) {
                if (amounts.size == 2 && mislabelled(rows, amounts)) continue
                when (val result = accountOf(rows, dateColumn, balance, amounts, latest)) {
                    is Result.Read -> {
                        // Money in and the same money out between two printed balances prove both ways round: without the
                        // columns' own names the side of every line would be a guess.
                        val turned = if (amounts.size == 2 && !labelled(rows, amounts)) accountOf(rows, dateColumn, balance, amounts.reversed(), latest) else null
                        return if (turned is Result.Read) Result.Refused(StatementRejection.UNRECOGNIZED) else result
                    }
                    is Result.Refused -> refused = result
                    null -> Unit
                }
            }
        }
        return refused
    }

    /** What a column's own heading calls it: true for money out, false for money in, null when nothing over it says. */
    private fun out(rows: List<StatementRow>, column: Column): Boolean? {
        val over = rows.filter { it.money.isEmpty() }.flatMap { it.words }.filter { it.x < column.to + LABEL_REACH && it.endX > column.from - LABEL_REACH }
            .map { com.baraa.masroof.core.text.ArabicTextFolding.foldForComparison(java.text.Normalizer.normalize(it.text, java.text.Normalizer.Form.NFKC)) }
        val debit = over.any(DEBIT_LABEL::containsMatchIn)
        val credit = over.any(CREDIT_LABEL::containsMatchIn)
        return if (debit == credit) null else debit
    }

    private fun mislabelled(rows: List<StatementRow>, amounts: List<Column>) = out(rows, amounts[0]) == false || out(rows, amounts[1]) == true

    private fun labelled(rows: List<StatementRow>, amounts: List<Column>) = out(rows, amounts[0]) == true || out(rows, amounts[1]) == false

    /** A step of the table: a movement, or a balance printed alone (brought or carried forward). */
    private class Step(val row: StatementRow, val day: DayInYear?, val signed: BigDecimal?, val size: BigDecimal?, val balance: BigDecimal?)

    private fun accountOf(rows: List<StatementRow>, dates: Column, balance: Column, amounts: List<Column>, latest: LocalDate?): Result? {
        val steps = ArrayList<Step>()
        var pending: Pair<Int, DayInYear>? = null
        val explicit = rows.any { row -> row.money.any { m -> amounts.any { it.holds(m) } && m.minus } }
        for (row in rows) {
            // A date set above its amount belongs to it only within the same block: the period in the heading is no movement's day.
            if (pending != null && pending.first.let { rows[it].page != row.page || row.index - it > BLOCK_ROWS }) pending = null
            val own = row.dates.firstOrNull(dates::holds)?.date
            if (own != null && pending == null) pending = row.index to own
            val stated = row.money.singleOrNull(balance::holds)
            val moved = amounts.mapIndexedNotNull { i, column -> row.money.singleOrNull { column.holds(it) && it.value.signum() != 0 }?.let { i to it } }
            if (moved.size > 1) { if (pending == null) continue else return null }
            val move = moved.singleOrNull()
            if (move == null) {
                // An amount under a date of the table, in neither column, is a movement this reading would lose.
                if (pending != null && row.money.any { it.value.signum() != 0 && !balance.holds(it) }) return null
                if (stated == null) continue
                if (row.dates.none(dates::holds) && row.money.size > 1) continue
                // A balance printed alone is one brought or carried forward; beside a date of the table it is a movement this reading misses.
                if (BROUGHT_FORWARD.containsMatchIn(row.text) || OPENING.containsMatchIn(row.text.lowercase()) || CLOSING.containsMatchIn(row.text.lowercase()))
                    steps += Step(row, null, null, null, stated.signed)
                else if (row.dates.any(dates::holds)) return null
                continue
            }
            val day = own ?: pending?.second ?: continue
            val signed = when {
                amounts.size == 2 -> if (move.first == 0) move.second.value.negate() else move.second.value
                explicit || move.second.credit || move.second.debit -> move.second.signed
                else -> null
            }
            steps += Step(row, day, signed, move.second.value, stated?.signed)
            pending = null
        }
        if (steps.none { it.size != null }) return null
        for (ordered in listOf(steps, steps.asReversed())) {
            val chain = chain(ordered) ?: continue
            return proved(rows, chain, steps, latest)
        }
        return null
    }

    /** [opening] is null when the first movement's side is not settled by the table itself; its size is then in [moves]. */
    private class Chain(val steps: List<Step>, val moves: MutableList<BigDecimal>, val opening: BigDecimal?, val closing: BigDecimal, val proofs: Int)

    private fun chain(steps: List<Step>): Chain? {
        var opening: BigDecimal? = null
        var running: BigDecimal? = null
        var since = BigDecimal.ZERO
        var proofs = 0
        val moves = ArrayList<BigDecimal>()
        for (step in steps) {
            val before = running
            val stated = step.balance
            if (step.size == null) {
                if (before == null) opening = requireNotNull(stated) - since
            } else {
                // In one unsigned column only the balances before and after tell the side.
                val signed = step.signed ?: when {
                    stated == null -> return null
                    before == null && moves.isEmpty() -> null
                    else -> (stated - (before ?: return null)).takeIf { it.abs().compareTo(step.size) == 0 } ?: return null
                }
                moves += signed ?: step.size
                if (signed != null) since += signed
                if (stated == null) continue
                if (before == null) opening = if (signed == null) null else stated - since
            }
            if (before != null) { if ((before + since).compareTo(stated) != 0) return null else proofs++ }
            running = stated
            since = BigDecimal.ZERO
        }
        val end = running ?: return null
        if (since.signum() != 0 || proofs == 0 && moves.size > 1) return null
        return Chain(steps.filter { it.size != null }, moves, opening, end, proofs)
    }

    private fun proved(rows: List<StatementRow>, chain: Chain, steps: List<Step>, latest: LocalDate?): Result? {
        val dates = days(chain.steps.map { requireNotNull(it.day) }, latest) ?: return null
        // The balances run in order of days. A day out of place was read from somewhere else on the page.
        if (dates.zipWithNext().any { (a, b) -> b.isBefore(a) }) return null
        val inTable = steps.mapTo(hashSetOf()) { it.row.index }
        val lines = descriptions(rows, chain.steps.map { it.row })
        val outside = rows.filter { it.index !in inTable && lines.none { line -> it in line } }
        fun figures(row: StatementRow) = row.money.map { it.signed }.ifEmpty {
            row.text.lowercase().let { text -> if ((OPENING.containsMatchIn(text) || CLOSING.containsMatchIn(text) || TOTAL.containsMatchIn(text)) && !COUNT.containsMatchIn(text)) row.shortFigures else emptyList() }
        }
        val stated = outside.flatMap(::figures)
        fun says(value: BigDecimal) = stated.any { it.compareTo(value) == 0 }
        val opening = chain.opening ?: run {
            // The opening printed elsewhere settles the side of the first movement.
            val after = requireNotNull(chain.steps.first().balance)
            val size = chain.moves[0]
            chain.moves[0] = listOf(size, size.negate()).singleOrNull { says(after - it) } ?: return null
            after - chain.moves[0]
        }
        val named = outside.any { row -> figures(row).isNotEmpty() && row.text.lowercase().let { OPENING.containsMatchIn(it) || CLOSING.containsMatchIn(it) } }
        val summed = named || stated.count { it.signum() != 0 } >= SUMMARY_FIGURES
        val carried = steps.first().size == null && steps.last().size == null
        // A summary that does not end where the movements end belongs to more, or other, movements than these.
        if (summed && !carried && !(says(chain.closing) && says(opening)) && !totalsAgree(chain, ::says)) return Result.Refused(StatementRejection.TRUNCATED)
        if (!summed && !carried && chain.proofs < 1 && !(says(chain.closing) && says(opening))) return null
        val movements = chain.steps.indices.map { i ->
            StatementMovement(dates[i], chain.moves[i], chain.steps[i].balance, lines[i].joinToString(" ") { it.text })
        }
        val days = outside.flatMap { row -> row.dates.mapNotNull { it.date.full } }
        val first = dates.min()
        val last = dates.max()
        // The printed period holds only when the figures of the whole statement were checked.
        val start = days.filter { summed && !it.isAfter(first) }.maxOrNull() ?: first
        val end = days.filter { summed && !it.isBefore(last) }.minOrNull() ?: last
        return Result.Read(StatementReading(false, movements, opening, chain.closing, start, end, firstRow = lines.minOf { line -> line.first().index }))
    }

    private fun totalsAgree(chain: Chain, says: (BigDecimal) -> Boolean): Boolean {
        val out = chain.moves.filter { it.signum() < 0 }.fold(BigDecimal.ZERO, BigDecimal::add).abs()
        val into = chain.moves.filter { it.signum() > 0 }.fold(BigDecimal.ZERO, BigDecimal::add)
        return says(chain.closing) && listOf(out, into).filter { it.signum() != 0 }.all(says)
    }

    // endregion
    // region a card, proved by what is brought forward or by its summary line

    private fun cards(rows: List<StatementRow>, latest: LocalDate?): Result? {
        val dated = rows.filter { it.dates.isNotEmpty() && it.money.isNotEmpty() }
        if (dated.isEmpty()) return null
        val dateColumn = dateColumn(dated) ?: return null
        val amounts = columns(dated.filter { row -> row.dates.any(dateColumn::holds) }.map { it.money.last() }).maxByOrNull { column ->
            dated.count { row -> column.holds(row.money.last()) }
        } ?: return null
        // Some rows print their date a line apart from the amount.
        val spare = rows.filter { row -> row.money.isEmpty() && row.dates.any(dateColumn::holds) }.toMutableList()
        val width = dated.minOf { it.money.size }
        val entries = rows.mapNotNull { row ->
            val money = row.money.lastOrNull()?.takeIf { amounts.holds(it) && it.value.signum() != 0 } ?: return@mapNotNull null
            val day = row.dates.firstOrNull(dateColumn::holds)?.date
                ?: spare.firstOrNull { row.money.size >= maxOf(width, 3) && it.page == row.page && abs(it.index - row.index) <= 2 }?.also(spare::remove)
                    ?.dates?.first(dateColumn::holds)?.date
                ?: return@mapNotNull null
            Entry(row, day, listOf(money))
        }
        if (entries.isEmpty()) return null
        fun owed(entry: Entry) = entry.amounts.single().let { if (it.minus || it.credit) it.value.negate() else it.value }
        val balances = byBroughtForward(rows, entries, amounts, ::owed) ?: bySummaryLine(rows, entries, ::owed) ?: return null
        val dates = days(entries.map { it.day }, latest) ?: return null
        val lines = descriptions(rows, entries.map { it.row })
        val printed = rows.filter { row -> lines.none { row in it } }.flatMap { row -> row.dates.mapNotNull { it.date.full } }
        val movements = entries.indices.map { i -> StatementMovement(dates[i], owed(entries[i]).negate(), null, lines[i].joinToString(" ") { it.text }) }
        val last = dates.max()
        val end = printed.filter { !it.isBefore(last) }.minOrNull()?.takeIf { it <= last.plusDays(CARD_CYCLE_DAYS) } ?: last
        // A purchase that reached the bank late is printed in the next cycle; it does not make this statement cover the one before.
        val start = maxOf(dates.min(), end.minusMonths(1))
        return Result.Read(StatementReading(true, movements, balances.first, balances.second, start, end,
            firstRow = entries.minOf { it.row.index }))
    }

    private fun byBroughtForward(rows: List<StatementRow>, entries: List<Entry>, column: Column, owed: (Entry) -> BigDecimal): Pair<BigDecimal, BigDecimal>? {
        val byRow = entries.associateBy { it.row.index }
        var opening: BigDecimal? = null
        var running: BigDecimal? = null
        var since = BigDecimal.ZERO
        for (row in rows) {
            val entry = byRow[row.index]
            if (entry != null) {
                since += owed(entry)
                continue
            }
            if (!BROUGHT_FORWARD.containsMatchIn(row.text)) continue
            val money = row.money.lastOrNull(column::holds) ?: continue
            val stated = if (money.minus || money.credit) money.value.negate() else money.value
            val before = running
            if (before == null) {
                if (since.signum() != 0) return null
                opening = stated
            } else if ((before + since).compareTo(stated) != 0) return null
            running = stated
            since = BigDecimal.ZERO
        }
        val start = opening ?: return null
        val end = requireNotNull(running) + since
        // The last figure brought forward closes the table; without one, the closing must be printed on its own.
        val closed = since.signum() == 0 || rows.any { row -> row.index !in byRow && row.money.any { it.value.compareTo(end.abs()) == 0 } }
        return if (closed) start to end else null
    }

    private fun bySummaryLine(rows: List<StatementRow>, entries: List<Entry>, owed: (Entry) -> BigDecimal): Pair<BigDecimal, BigDecimal>? {
        val sums = entries.map(owed)
        val charged = sums.filter { it.signum() > 0 }.fold(BigDecimal.ZERO, BigDecimal::add)
        val repaid = sums.filter { it.signum() < 0 }.fold(BigDecimal.ZERO, BigDecimal::add).negate()
        val used = entries.mapTo(hashSetOf()) { it.row.index }
        for (row in rows) {
            if (row.index in used || row.money.size < SUMMARY_FIGURES) continue
            val figures = row.money.map { if (it.minus || it.credit) it.value.negate() else it.value }
            for (end in 3 until figures.size) for (included in listOf(null) + (1 until end)) {
                // One figure may repeat what another already holds (the tax inside the fees).
                val parts = (1 until end).filter { it != included }.map(figures::get)
                if ((figures[0] + parts.fold(BigDecimal.ZERO, BigDecimal::add)).compareTo(figures[end]) != 0) continue
                if (parts.filter { it.signum() < 0 }.fold(BigDecimal.ZERO, BigDecimal::add).negate().compareTo(repaid) != 0) continue
                val apart = charged - parts.filter { it.signum() > 0 }.fold(BigDecimal.ZERO, BigDecimal::add)
                // An installment of an earlier plan is billed beside the balance: the line prints it on its own after the new balance.
                val plans = entries.filter { PLAN.containsMatchIn(it.row.text) && owed(it).signum() > 0 }.fold(BigDecimal.ZERO) { sum, it -> sum + owed(it) }
                if (apart.signum() != 0 && (apart.compareTo(plans) != 0 || figures.drop(end + 1).none { it.compareTo(apart) == 0 })) continue
                return figures[0] to figures[end]
            }
        }
        return null
    }

    // endregion

    /** A period in which nothing moved: the statement says so itself, with the same balance at both ends. */
    private fun empty(rows: List<StatementRow>): Result? {
        if (rows.any { row -> row.money.any { it.value.signum() != 0 } && row.dates.isNotEmpty() }) return null
        val text = rows.joinToString(" ") { it.text }.lowercase()
        if (!OPENING.containsMatchIn(text) || !CLOSING.containsMatchIn(text)) return null
        val figures = rows.flatMap { it.money }
        val moved = figures.filter { it.value.signum() != 0 }
        val balance = when {
            figures.isEmpty() -> return null
            moved.isEmpty() -> BigDecimal.ZERO.setScale(2)
            moved.size == 2 && moved[0].signed.compareTo(moved[1].signed) == 0 -> moved[0].signed
            else -> return null
        }
        val days = rows.flatMap { row -> row.dates.mapNotNull { it.date.full } }
        val (start, end) = (days.minOrNull() ?: return null) to days.max()
        return Result.Read(StatementReading(false, emptyList(), balance, balance, start, end))
    }

    /** The column most dates of the table stand in. */
    private fun dateColumn(rows: List<StatementRow>): Column? {
        val dates = rows.flatMap { it.dates }
        val columns = columnsOf(dates.map { it.x to it.endX })
        return columns.maxWithOrNull(compareBy<Column> { column -> rows.count { row -> row.dates.any(column::holds) } }.thenByDescending { it.from })
    }

    private fun dateNear(rows: List<StatementRow>, row: StatementRow, column: Column): Boolean {
        if (row.dates.any(column::holds)) return true
        for (i in row.index - 1 downTo maxOf(0, row.index - BLOCK_ROWS)) {
            if (rows[i].page != row.page) return false
            if (rows[i].dates.any(column::holds)) return rows[i].money.isEmpty()
            if (rows[i].money.isNotEmpty()) return false
        }
        return false
    }

    private fun columns(money: List<PrintedMoney>): List<Column> = columnsOf(money.map { it.x to it.endX })

    private fun columnsOf(spans: List<Pair<Float, Float>>): List<Column> {
        val out = ArrayList<Column>()
        for ((from, to) in spans.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && from < last.to) out[out.lastIndex] = last.copy(to = maxOf(last.to, to)) else out += Column(from, to)
        }
        return out
    }

    /**
     * A day printed without its year falls in the year that puts it last before the newest full date of the statement.
     * When day and month could be either, the order that keeps the whole table in sequence is the one the bank uses.
     */
    private fun days(printed: List<DayInYear>, latest: LocalDate?): List<LocalDate>? {
        fun read(order: List<DayInYear>): List<LocalDate>? = order.map { day ->
            day.full ?: latest?.let { end -> listOf(end.year, end.year - 1).firstNotNullOfOrNull { year -> day.on(year)?.takeIf { !it.isAfter(end) } } } ?: return null
        }
        val ways = listOfNotNull(read(printed), read(printed.map { it.swapped() }).takeIf { printed.any { it.either } })
        val inSequence = ways.filter { days -> days.zipWithNext().all { (a, b) -> !b.isBefore(a) } }
        return (inSequence.ifEmpty { ways }).minByOrNull { ChronoUnit.DAYS.between(it.min(), latest ?: it.max()) }
    }

    /**
     * The printed lines of each movement. Lines between two movements belong to the one they are set closer to: the
     * widest gap among them is the border. When every gap is equal, the lines go with the movement they start under,
     * or with the one they lead to when the table begins with such lines.
     */
    private fun descriptions(rows: List<StatementRow>, anchors: List<StatementRow>): List<List<StatementRow>> {
        if (anchors.isEmpty()) return emptyList()
        val order = anchors.indices.sortedBy { anchors[it].index }
        val out = Array(anchors.size) { mutableListOf(anchors[it]) }
        val gaps = order.map { anchors[it] }.zipWithNext().filter { (a, b) -> a.page == b.page && b.index > a.index + 1 }
            .flatMap { (a, b) -> (a.index until b.index).map { rows[it + 1].y - rows[it].y } }.sorted()
        val pitch = gaps.getOrNull(gaps.size / 3) ?: DEFAULT_PITCH
        val near = pitch * NEAR
        for ((position, at) in order.withIndex()) {
            val anchor = anchors[at]
            val before = order.getOrNull(position - 1)?.let { anchors[it] }?.takeIf { it.page == anchor.page }
            val between = (before?.index?.plus(1) ?: firstNear(rows, anchor, near)) until anchor.index
            if (before == null) {
                out[at].addAll(0, between.map { rows[it] })
            } else if (!between.isEmpty()) {
                val steps = (before.index until anchor.index).map { rows[it + 1].y - rows[it].y }
                val widest = steps.indices.maxBy { steps[it] }
                val even = steps.max() - steps.min() < EVEN
                val border = if (even) (if (out[order[0]].size > 1 && out[order[0]].first() !== anchors[order[0]]) before.index else anchor.index - 1) else before.index + widest
                out[order[position - 1]].addAll((before.index + 1..border).map { rows[it] })
                out[at].addAll(0, (border + 1 until anchor.index).map { rows[it] })
            }
            val after = order.getOrNull(position + 1)?.let { anchors[it] }?.takeIf { it.page == anchor.page }
            if (after == null) {
                var i = anchor.index
                while (i + 1 < rows.size && rows[i + 1].page == anchor.page && rows[i + 1].y - rows[i].y <= near) { i++; out[at] += rows[i] }
            }
        }
        return out.toList()
    }

    private fun firstNear(rows: List<StatementRow>, anchor: StatementRow, near: Float): Int {
        var i = anchor.index
        while (i - 1 >= 0 && rows[i - 1].page == anchor.page && rows[i].y - rows[i - 1].y <= near && rows[i - 1].money.isEmpty() && !HEADER.containsMatchIn(rows[i - 1].text.lowercase())) i--
        return i
    }

    private const val MOVEMENT_LIKE_ROWS = 3
    /** A heading may stand a little to the side of the figures under it. */
    private const val LABEL_REACH = 12f
    private val DEBIT_LABEL = Regex("^\\W*(?:debit|dr\\.?|withdrawals?)\\W*$|مدين|سحب|سحوبات")
    private val CREDIT_LABEL = Regex("^\\W*(?:credit|cr\\.?|deposits?)\\W*$|دائن|ايداع")
    private const val SUMMARY_FIGURES = 3
    private const val BLOCK_ROWS = 14
    private const val CARD_CYCLE_DAYS = 35L
    private const val DEFAULT_PITCH = 12f
    private const val NEAR = 1.35f
    private const val EVEN = 1f
    private val BROUGHT_FORWARD = Regex("(?i)B/F|C/F|BROUGHT FORWARD|CARRIED FORWARD|PREVIOUS (?:PAGE|BALANCE)")
    private val PLAN = Regex("(?i)\\bDEAL\\b|\\bEPP\\b|INSTALL?MENT|قسط")
    private val OPENING = Regex("opening balance|starting balance|الرصيد الافتتاحي|رصيد الحساب الافتتاحي")
    private val CLOSING = Regex("closing balance|end balance|ending balance|الرصيد الختامي|الرصيد النهائي")
    private val TOTAL = Regex("\\btotals?\\b|إجمالي|اجمالي|مجموع")
    private val COUNT = Regex("\\bnumber\\b|\\bcount\\b|عدد")
    private val HEADER = Regex("\\bdate\\b|\\bbalance\\b|\\bdescription\\b|التاريخ|تاريخ العملية|الرصيد|الوصف|التفاصيل|تفاصيل")
}
