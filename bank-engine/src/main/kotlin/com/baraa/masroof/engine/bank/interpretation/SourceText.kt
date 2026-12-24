package com.baraa.masroof.engine.bank.interpretation

import com.baraa.masroof.engine.bank.Evidence
import java.text.Normalizer
import java.util.Locale

/** Comparison text with a lossless map to the caller's original UTF-16 offsets. */
internal class SourceText(private val original: String) {
    private val starts = mutableListOf<Int>()
    private val ends = mutableListOf<Int>()
    var text: String = buildString {
        var offset = 0
        while (offset < original.length) {
            val codePoint = original.codePointAt(offset)
            val end = offset + Character.charCount(codePoint)
            val source = String(Character.toChars(codePoint))
            Normalizer.normalize(source, Normalizer.Form.NFKD).lowercase(Locale.ROOT).forEach { c ->
                val mapped = when {
                    Character.getType(c) == Character.NON_SPACING_MARK.toInt() || Character.getType(c) == Character.FORMAT.toInt() || c == '\u0640' -> null
                    c in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                    c in '\u06f0'..'\u06f9' -> '0' + (c - '\u06f0')
                    c == '\u066b' -> '.'
                    c == '\u066c' -> ','
                    c == '\u0649' -> '\u064a'
                    c == '\r' -> '\n'
                    c == '\u00a0' || c == '\t' -> ' '
                    else -> c
                }
                if (mapped != null) { append(mapped); starts += offset; ends += end }
            }
            offset = end
        }
    }
        private set

    /** Segment explicit English and Arabic purchase clauses without changing any original evidence offset. */
    fun segmentInlinePurchase(): SourceText {
        val english = KnownExpressions.of("^ *(?:online|internet) purchase(?: apple pay)? +(?:credit card|debit card|card) *:?").containsMatchIn(text)
        val arabic = KnownExpressions.of("^ *شراء عبر (?:نقاط البيع|الانترنت) *\\n+ *باستخدام بطاقة[^\\n]+(?:لدي|بمبلغ)").containsMatchIn(text)
        if (!english && !arabic) return this
        val terms = if (arabic) listOf("لدى", "بمبلغ", "في") else
            listOf("available balance is", "available balance", "credit card", "debit card", "due amount", "of", "at", "on")
        val pattern = KnownExpressions.of(terms.joinToString("|") { phrase(it).pattern })
        return breakBefore(pattern.findAll(text).map { it.range.first }.filter { it > 0 && text[it - 1] != '\n' }.toSet())
    }

    /** Both sides of an incoming transfer on one line (`لـ1111 من2222;NAME`): the sender starts a line of its own. */
    fun segmentTransferParties(): SourceText =
        breakBefore(TRANSFER_PARTIES.findAll(text).map { it.groups[1]!!.range.first }.toSet())

    private fun breakBefore(boundaries: Set<Int>): SourceText {
        if (boundaries.isEmpty()) return this
        val oldText = text; val oldStarts = starts.toList(); val oldEnds = ends.toList()
        starts.clear(); ends.clear()
        text = buildString { oldText.forEachIndexed { index, char ->
            if (index in boundaries) { append('\n'); starts += oldStarts[index]; ends += oldStarts[index] }
            append(char); starts += oldStarts[index]; ends += oldEnds[index]
        } }
        return this
    }

    fun phrase(value: String): Regex = KnownExpressions.phrase(value)

    private companion object {
        private val TRANSFER_PARTIES = Regex("(?m)^ *ل *[*x]*[0-9]{4}[*x]* +(من *[*x]*[0-9]{4}[*x]* *;)")
    }

    /** A role label may touch the digits of its value (`بمبلغ120`), but never a longer word. */
    fun role(value: String): Regex = KnownExpressions.of(phrase(value).pattern.removeSuffix("(?![\\p{L}\\p{N}_])") + "(?![\\p{L}_])")

    fun evidence(rule: String, field: String, range: IntRange): Evidence =
        Evidence(rule, field, starts[range.first], ends[range.last])

    fun original(range: IntRange): String = original.substring(starts[range.first], ends[range.last])
}

/** Comparison key for an entire role value, shared by observations and bank aliases. */
internal fun roleValueKey(value: String): String =
    SourceText(value).text.trim().replace(KnownExpressions.of("[ \\t]+"), " ")

/**
 * The expressions of the rules' own words, compiled once. A bank's rules have hundreds, and compiling all of them again
 * for every message was most of the time a phone spent reading its history, and most of the garbage it collected.
 * Bounded: a word taken from a message can land here too, so a full cache starts over instead of growing.
 */
internal object KnownExpressions {
    private const val MOST = 8_192
    private val compiled = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private val phrases = java.util.concurrent.ConcurrentHashMap<String, Regex>()
    private val SPACES = Regex("[ \\t]+")

    fun of(pattern: String): Regex = compiled[pattern] ?: Regex(pattern).also { keep(compiled, pattern, it) }

    fun phrase(value: String): Regex = phrases[value] ?: Regex("(?<![\\p{L}\\p{N}_])" +
        SourceText(value).text.split(SPACES).joinToString("[ \\t]+") { Regex.escape(it) } + "(?![\\p{L}\\p{N}_])").also { keep(phrases, value, it) }

    val size: Int get() = compiled.size + phrases.size

    fun forget() {
        compiled.clear()
        phrases.clear()
    }

    private fun keep(cache: java.util.concurrent.ConcurrentHashMap<String, Regex>, key: String, value: Regex) {
        if (cache.size >= MOST) cache.clear()
        cache[key] = value
    }
}

/** What reading many messages in a row keeps in memory, given back when the pass is over. */
object ReadingMemory {
    val kept: Int get() = KnownExpressions.size
    fun release() = KnownExpressions.forget()
}
