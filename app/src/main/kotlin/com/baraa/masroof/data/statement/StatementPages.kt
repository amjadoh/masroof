package com.baraa.masroof.data.statement

import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate

/** One printed piece of text and where it stands on its page, in points from the page's left and top. */
data class StatementWord(val text: String, val x: Float, val endX: Float, val y: Float) {
    fun overlaps(from: Float, to: Float): Boolean = x < to && endX > from
}

/** The printed text of a statement, page by page. It lives in memory only while the statement is read. */
class StatementPages(val pages: List<List<StatementWord>>) {
    val isBlank: Boolean get() = pages.all { page -> page.all { it.text.isBlank() } }
    val text: String by lazy { pages.joinToString("\n") { page -> rowsOf(page).joinToString("\n") { it.text } } }

    /** Rows of every page, top to bottom. */
    internal val rows: List<StatementRow> by lazy {
        pages.flatMapIndexed { page, words -> rowsOf(words).map { it.copy(page = page) } }.mapIndexed { index, row -> row.copy(index = index) }
    }

    private companion object {
        const val SAME_ROW = 2.5f

        fun rowsOf(words: List<StatementWord>): List<StatementRow> {
            val rows = ArrayList<MutableList<StatementWord>>()
            for (word in words.sortedBy { it.y }) {
                val row = rows.lastOrNull()
                if (row != null && word.y - row.first().y < SAME_ROW) row += word else rows += mutableListOf(word)
            }
            return rows.map { row -> StatementRow(0, 0, row.first().y, row.sortedBy { it.x }) }
        }
    }
}

/** An amount as printed: its size, and what the print says about its side. */
internal data class PrintedMoney(val value: BigDecimal, val minus: Boolean, val credit: Boolean, val debit: Boolean, val x: Float, val endX: Float) {
    val signed: BigDecimal get() = if (minus || debit) value.negate() else value
}

internal data class PrintedDate(val date: DayInYear, val x: Float, val endX: Float)

/** A printed day; [year] is null when the statement prints the day and the month only. [either]: which of the two is the month is not said. */
internal data class DayInYear(val day: Int, val month: Int, val year: Int?, val either: Boolean = false) {
    fun on(year: Int): LocalDate? = runCatching { LocalDate.of(year, month, day) }.getOrNull()
    fun swapped() = if (either) copy(day = month, month = day) else this
    val full: LocalDate? get() = year?.let(::on)
}

internal data class StatementRow(val page: Int, val index: Int, val y: Float, val words: List<StatementWord>) {
    val money: List<PrintedMoney> by lazy {
        words.mapIndexedNotNull { i, word ->
            val match = MONEY.matchEntire(latinDigits(word.text)) ?: return@mapIndexedNotNull null
            val side = match.groupValues[4].ifEmpty {
                words.getOrNull(i + 1)?.takeIf { it.x - word.endX < NEXT_WORD }?.text?.takeIf { SIDE.matches(it) }.orEmpty()
            }.uppercase()
            PrintedMoney(match.groupValues[2].replace(",", "").toBigDecimal(), match.groupValues[1] == "-" || match.groupValues[3] == "-",
                side == "CR", side == "DR", word.x, word.endX)
        }
    }

    /** Amounts a summary prints without their empty decimals («1,250» or «99.5»). Only worth reading beside a label that names an amount. */
    val shortFigures: List<BigDecimal> by lazy { words.mapNotNull { word -> SHORT.matchEntire(latinDigits(word.text))?.value?.replace(",", "")?.toBigDecimal() } }

    val dates: List<PrintedDate> by lazy {
        phrases().flatMap { phrase ->
            val line = latinDigits(phrase.joinToString(" ") { it.text })
            DATES.flatMap { (pattern, read) ->
                pattern.findAll(line).mapNotNull { match ->
                    val day = read(match.groupValues) ?: return@mapNotNull null
                    val (first, last) = wordsAt(phrase, match.range)
                    PrintedDate(day, first.x, last.endX)
                }.toList()
            }
        }.sortedBy { it.x }
    }

    /** What the row says, in reading order whichever way it runs. */
    val text: String by lazy {
        val arabic = words.count { ARABIC.containsMatchIn(it.text) }
        val ordered = if (arabic * 2 > words.count { word -> word.text.any(Char::isLetter) }) rightToLeft(words) else words
        Normalizer.normalize(ordered.joinToString(" ") { it.text.trim() }, Normalizer.Form.NFKC).replace(MARKS, "").replace(SPACES, " ").trim()
    }

    /** Words set close together, as one line of print. */
    private fun phrases(): List<List<StatementWord>> {
        val out = ArrayList<MutableList<StatementWord>>()
        for (word in words) {
            val last = out.lastOrNull()?.last()
            if (last != null && word.x - last.endX < PHRASE_GAP) out.last() += word else out += mutableListOf(word)
        }
        return out
    }

    companion object {
        private const val PHRASE_GAP = 9f
        private const val NEXT_WORD = 9f
        private val MONEY = Regex("([-+]?)((?:\\d{1,3}(?:,\\d{3})+|\\d+)\\.\\d{2})(-?)(Cr|Dr|CR|DR|cr|dr)?")
        private val SHORT = Regex("-?(?:\\d{1,3}(?:,\\d{3})+|\\d{1,9})(?:\\.\\d)?")
        private val SIDE = Regex("Cr|Dr|CR|DR")
        private val ARABIC = Regex("[\\u0600-\\u06ff\\ufb50-\\ufdff\\ufe70-\\ufeff]")
        private val MARKS = Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
        private val SPACES = Regex("\\s+")
        private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
        private const val NAMES = "(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)"

        private fun day(d: String, m: String, y: String?): DayInYear? {
            val month = m.toIntOrNull() ?: (MONTHS.indexOf(m.uppercase()) + 1)
            val year = y?.toIntOrNull()?.let { if (it < 100) 2000 + it else it }
            // Hijri years (14xx) printed beside the Gregorian ones are not these dates.
            if (y != null && (year == null || year !in 2000..2100)) return null
            return DayInYear(d.toInt(), month, year).takeIf { it.on(year ?: LEAP) != null }
        }

        private const val LEAP = 2000

        /** Every way a bank prints a date. The ones without a year come last and never inside a longer date or number. */
        private val DATES: List<Pair<Regex, (List<String>) -> DayInYear?>> = listOf(
            Regex("(?<![\\d/-])(\\d{2})[/-](\\d{2})[/-](20\\d{2})(?!\\d)") to { g -> day(g[1], g[2], g[3]) },
            Regex("(?<![\\d/-])(20\\d{2})[/-](\\d{2})[/-](\\d{2})(?!\\d)") to { g -> day(g[3], g[2], g[1]) },
            Regex("(?<![\\d/-])(\\d{2})/(\\d{2})/(\\d{2})(?![\\d/])") to { g -> day(g[1], g[2], g[3]) },
            Regex("(?i)(?<![\\w/-])(\\d{1,2})[- ]?$NAMES[a-z]*[-, ]{0,2}(20\\d{2}|\\d{2})(?![\\d.:])") to { g -> day(g[1], g[2], g[3]) },
            Regex("(?i)(?<![\\w/-])(\\d{1,2}) $NAMES(?![a-z])(?![-, ]{0,2}\\d{2})") to { g -> day(g[1], g[2], null) },
            Regex("(?<![\\d/-])(\\d{2})/(\\d{2})(?![\\d/])") to { g ->
                DayInYear(g[1].toInt(), g[2].toInt(), null, either = true).takeIf { it.on(LEAP) != null || it.swapped().on(LEAP) != null }
            },
        )

        private fun latinDigits(text: String): String = buildString(text.length) {
            text.forEach { char ->
                append(when (char) {
                    in '٠'..'٩' -> '0' + (char - '٠')
                    in '۰'..'۹' -> '0' + (char - '۰')
                    '٫' -> '.'
                    '٬' -> ','
                    '−', '–' -> '-'
                    else -> char
                })
            }
        }

        private fun wordsAt(phrase: List<StatementWord>, range: IntRange): Pair<StatementWord, StatementWord> {
            var at = 0
            var first = phrase.first()
            var last = phrase.last()
            for (word in phrase) {
                val end = at + word.text.length
                if (range.first in at..end) first = word
                if (range.last in at until end) { last = word; break }
                at = end + 1
            }
            return first to last
        }

        /** Arabic words run from the right; the Latin words and numbers among them keep their own order. */
        private fun rightToLeft(words: List<StatementWord>): List<StatementWord> {
            val out = ArrayList<StatementWord>(words.size)
            val latin = ArrayDeque<StatementWord>()
            for (word in words.asReversed()) {
                if (ARABIC.containsMatchIn(word.text)) { out += latin; latin.clear(); out += word } else latin.addFirst(word)
            }
            return out + latin
        }
    }
}
