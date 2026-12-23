package com.baraa.masroof.engine.bank.interpretation

import com.baraa.masroof.engine.bank.*
import com.baraa.masroof.finance.value.Money
import java.time.LocalDateTime

/** Primary role-bound fields and their source evidence; family and execution checks stay in the interpreter. */
internal class PrimaryFieldExtractor(
    private val source: SourceText,
    private val labels: (ExtractionField) -> List<String>,
    private val currency: String?,
    private val secondaryRanges: List<IntRange>,
    private val evidence: MutableList<Evidence>,
    private val problem: (String, Blocker) -> Unit,
    private val fallbackCurrency: String? = null,
    private val allowNegativeBalance: Boolean = false,
    /** Rules declaring `label.suffix` also read `value : label` lines. */
    private val suffixLabels: Boolean = false,
    /** Amount roles also read inside a line (`تم شراء بقيمة100ريال`); a currency is always required. */
    private val inlineAmountRoles: List<String> = emptyList(),
    /** The day the message arrived, used only to tell 12-05 day-first from month-first ([DateGrammar.time]). */
    private val receivedOn: java.time.LocalDate? = null,
) {
    var usedAccountCurrencyForAmount: Boolean = false
        private set
    private data class Hit<T>(val value: T, val range: IntRange)
    private fun overlaps(range: IntRange) = secondaryRanges.any { range.first <= it.last && it.first <= range.last }
    // Compact bank roles can touch digits (بـ25 / مبلغ25), but never consume a longer word.
    private fun role(label: String) = source.phrase(label).pattern
        .removeSuffix("(?![\\p{L}\\p{N}_])") + "(?![\\p{L}_])"
    private val negativeBalances by lazy {
        (if (allowNegativeBalance) labels(ExtractionField.AVAILABLE_BALANCE) else emptyList()).flatMap { label ->
            KnownExpressions.of("(?m)^ *" + role(label) + "[ \\t]*:?[ \\t]*" + MoneyGrammar.NEGATIVE_BALANCE)
                .findAll(source.text).mapNotNull { match -> MoneyGrammar.read(match)?.let { Hit(it, match.range) } }.toList()
        }
    }
    fun negativeBalance(): Money? {
        negativeBalances.forEach { evidence += source.evidence("extract.money.negative-balance", "AVAILABLE_BALANCE", it.range) }
        if (negativeBalances.map { it.value }.distinct().size > 1) { problem("CONFLICTING_AVAILABLE_BALANCE", Blocker.CONFLICTING_FACTS); return null }
        return negativeBalances.firstOrNull()?.value
    }

    fun money(field: ExtractionField, allowStandalone: Boolean = false, titlePrefixes: List<String> = emptyList()): Money? {
        // A short amount role such as `بـ` also opens place lines (`بـ TEST ATM MAKKAH`). A digit-free line
        // with that role is only malformed when no other line gives the principal.
        val wordOnlyAmountMentions = mutableListOf<IntRange>()
        val hits = labels(field).flatMap { label ->
            val pattern = KnownExpressions.of("(?m)^ *" + role(label) + "[ \\t]*:?[ \\t]*" + MoneyGrammar.VALUE)
            val reverse = KnownExpressions.of("(?m)^ *" + MoneyGrammar.VALUE + "[ \\t]*:[ \\t]*" + source.phrase(label).pattern + " *$")
            val matches = pattern.findAll(source.text).toList() + reverse.findAll(source.text).toList()
            val bareCurrency = currency ?: fallbackCurrency
            val separate = if (field == ExtractionField.AMOUNT && bareCurrency != null) {
                val prefix = KnownExpressions.of("(?m)^ *" + role(label) + "[ \\t]*:?[ \\t]*([^\\n\\r]+)$")
                    .findAll(source.text).mapNotNull { row ->
                        MoneyGrammar.withCurrency(row.groupValues[1].trim(), bareCurrency)?.let {
                            if (currency == null) usedAccountCurrencyForAmount = true
                            Hit(it, row.range)
                        }
                    }.filterNot { overlaps(it.range) }.toList()
                val suffix = KnownExpressions.of("(?m)^ *([^\\n\\r:]+?) *: *" + source.phrase(label).pattern + " *$")
                    .findAll(source.text).mapNotNull { row ->
                        MoneyGrammar.withCurrency(row.groupValues[1].trim(), bareCurrency)?.let {
                            if (currency == null) usedAccountCurrencyForAmount = true
                            Hit(it, row.range)
                        }
                    }.filterNot { overlaps(it.range) }.toList()
                prefix + suffix
            } else emptyList()
            KnownExpressions.of("(?m)^ *" + role(label)).findAll(source.text).forEach { mention ->
                val longerRole = ExtractionField.entries.flatMap(labels).any { other -> SourceText(other).text.length > SourceText(label).text.length &&
                    KnownExpressions.of("(?m)^ *" + source.phrase(other).pattern).find(source.text, mention.range.first)?.range?.first == mention.range.first }
                if (!longerRole && (field != ExtractionField.AMOUNT || !overlaps(mention.range)) && matches.none { it.range.first == mention.range.first } && separate.none { it.range.first == mention.range.first } &&
                    !(field == ExtractionField.AVAILABLE_BALANCE && negativeBalances.any { it.range.first == mention.range.first })) {
                    val rest = source.text.substring(mention.range.last + 1).substringBefore('\n')
                    if (field == ExtractionField.AMOUNT && rest.isNotBlank() && (rest.none(Char::isDigit) || isPlace(label, rest)))
                        wordOnlyAmountMentions += mention.range
                    else problem("MALFORMED_${field.name}", Blocker.VALIDATION_ERROR)
                }
            }
            separate + matches.mapNotNull { match ->
                if (field == ExtractionField.AMOUNT && overlaps(match.range)) return@mapNotNull null
                val value = MoneyGrammar.read(match)
                if (value == null) { problem("INVALID_MONEY", Blocker.VALIDATION_ERROR); null }
                else Hit(value, match.range)
            }
        } + (if (allowStandalone && field == ExtractionField.AMOUNT) KnownExpressions.of("(?m)^ *" + MoneyGrammar.VALUE + " *$")
            .findAll(source.text).mapNotNull { match -> MoneyGrammar.read(match)?.let { Hit(it, match.range) } }.toList() else emptyList()) +
            titlePrefixes.flatMap { prefix ->
                KnownExpressions.of("(?m)^ *" + source.phrase(prefix).pattern + "(?::[ \\t]*|[ \\t]+)(?:ب *|بمبلغ *)?" + MoneyGrammar.VALUE)
                    .findAll(source.text).filter { source.text.substring(0, it.range.first).isBlank() }
                    .mapNotNull { match -> MoneyGrammar.read(match)?.let { Hit(it, match.range) } }.toList()
            }
        val inline = if (field != ExtractionField.AMOUNT || inlineAmountRoles.isEmpty()) emptyList() else
            KnownExpressions.of("(?<![\\p{L}\\p{N}_])و?(?:" + inlineAmountRoles.joinToString("|") { Regex.escape(SourceText(it).text) } + ")[ \\t]*" + MoneyGrammar.VALUE)
                .findAll(source.text).filterNot { match -> overlaps(match.range) || hits.any { it.range.last >= match.range.first && match.range.last >= it.range.first } }
                .mapNotNull { match -> MoneyGrammar.read(match)?.let { Hit(it, match.range) } }.toList()
        val allHits = hits + inline
        if (allHits.isEmpty() && wordOnlyAmountMentions.isNotEmpty()) problem("MALFORMED_${field.name}", Blocker.VALIDATION_ERROR)
        allHits.forEach { evidence += source.evidence("extract.money", field.name, it.range) }
        if (field == ExtractionField.AMOUNT && currency != null && allHits.any { it.value.currency != MoneyGrammar.withCurrency("1", currency)?.currency })
            problem("CONFLICTING_PRINCIPAL_CURRENCY", Blocker.CONFLICTING_FACTS)
        if (allHits.map { it.value }.distinct().size > 1) { problem("CONFLICTING_${field.name}", Blocker.CONFLICTING_FACTS); return null }
        return allHits.firstOrNull()?.value
    }

    /** `بـ BANKX1234 CITY`: the short role opens a place whose code carries digits. A currency word there is still a broken amount. */
    private fun isPlace(label: String, rest: String): Boolean = SourceText(label).text == PLACE_ROLE &&
        PLACE.containsMatchIn(rest) && !KnownExpressions.of("^[ \\t]*:?[ \\t]*${MoneyGrammar.CURRENCY}(?![\\p{L}])").containsMatchIn(rest)

    fun identifier(field: ExtractionField): String? {
        val hits = labels(field).flatMap { label ->
            referencePattern(label).findAll(source.text).mapNotNull {
                val value = it.groupValues[1].trimEnd('*', 'x')
                value.takeLast(4).takeIf { suffix -> suffix.matches(KnownExpressions.of("[0-9]{4}")) }
                    ?.let { suffix -> Hit(suffix, it.groups[1]!!.range) }
            }.toList()
        }
        val identifiers = hits.filterNot { hit ->
            val span = source.evidence("extract.identifier", field.name, hit.range)
            evidence.any { it.field == "AMOUNT" && span.start < it.end && it.start < span.end }
        }
        identifiers.forEach { evidence += source.evidence("extract.identifier", field.name, it.range) }
        if (identifiers.map { it.value }.distinct().size > 1) { problem("CONFLICTING_${field.name}", Blocker.CONFLICTING_FACTS); return null }
        return identifiers.firstOrNull()?.value
    }

    private fun referencePattern(label: String) = KnownExpressions.of("(?m)^ *" + role(label) +
        "[ \\t]*:?[ \\t]*\\(?((?:[a-z]{2})?[*x0-9]{1,34})(?![\\p{L}\\p{N}_])")

    private fun madaCardMatches(): List<MatchResult> =
        if (labels(ExtractionField.CARD).any { SourceText(it).text == "مدي" }) {
            KnownExpressions.of("(?m)^ *(?:مدي-ابل|شراء +pos-مدي) *[*x]*([0-9]{4})[*x]*(?![\\p{L}\\p{N}_])")
                .findAll(source.text).toList()
        } else emptyList()

    /** A purchase titled only by its masked card (`شراء ***1234`). A labelled card line always wins. */
    private fun titleCardMatch(): MatchResult? = TITLE_CARD.find(source.text)?.takeIf { labels(ExtractionField.CARD).isNotEmpty() }

    fun hasCardReferenceRole(): Boolean = madaCardMatches().isNotEmpty() || titleCardMatch() != null || labels(ExtractionField.CARD).any { label ->
        referencePattern(label).findAll(source.text).any { match ->
            val span = source.evidence("extract.identifier", "CARD", match.groups[1]!!.range)
            evidence.none { it.field == "AMOUNT" && span.start < it.end && it.start < span.end }
        }
    }

    fun account(field: ExtractionField, fallback: String?, observedValue: String? = null): String? {
        identifier(field)?.let { return it }
        if (fallback == null) return null
        val references = labels(field).flatMap { label -> referencePattern(label).findAll(source.text)
            .map { it.groupValues[1] }.toList() }
        // An explicit partial reference is exact; preserve every visible prefix digit.
        val observed = references.map { reference -> observedValue?.let { ownEnding(reference, it) }
            ?: if (observedValue?.all(Char::isDigit) == true) reference.trim('*', 'x') else reference }.distinct()
        // A message paid by the card it names, with no account line at all, is not about the linked account.
        if (observedValue != null && references.isEmpty() && hasCardReferenceRole()) return null
        if (observedValue != null && observed != listOf(observedValue)) {
            problem("CONFIRMED_ACCOUNT_REFERENCE_MISMATCH", Blocker.CONFLICTING_FACTS)
            return null
        }
        val suffixes = references.map { ownEnding(it, fallback) ?: it.trimEnd('*', 'x').takeLastWhile(Char::isDigit) }.filter { it.isNotEmpty() }
        if (observedValue == null && suffixes.any { !fallback.endsWith(it) }) {
            problem("CONFIRMED_ACCOUNT_SUFFIX_CONFLICT", Blocker.CONFLICTING_FACTS)
            return null
        }
        return fallback
    }

    /**
     * An account masked in the middle and written right to left (`345*067` for 067…345): the bank's Arabic line shows the
     * ending first. It names the known account only when the first group is that account's ending and the last is not.
     */
    private fun ownEnding(reference: String, known: String): String? = MIDDLE_MASK.matchEntire(reference)?.let { match ->
        match.groupValues[1].takeIf { known.endsWith(it) && !known.endsWith(match.groupValues[2]) }
    }

    fun card(): String? {
        val titled = titleCardMatch()
        val labeledCard = identifier(ExtractionField.CARD) ?: titled?.groupValues?.get(1)?.also {
            evidence += source.evidence("extract.card.title", "CARD", titled.groups[1]!!.range)
        }
        // Explicit Mada roles may be part of the purchase title or name a wallet token.
        // Retain the observed reference; this never aliases it to a physical card.
        val mada = madaCardMatches()
        val pattern = KnownExpressions.of("(?m)^ *(?:بطاقة|card) *: *(?:credit|debit|ائتمانية|مدى)(?: +| *\\n+ *)(?:رقم|number) *: *([*x]*[0-9]{4})[*x]*(?![\\p{L}\\p{N}_*])")
        val hits = pattern.findAll(source.text).toList()
        val values = (listOfNotNull(labeledCard) + hits.map { it.groupValues[1].takeLast(4) } + mada.map { it.groupValues[1] }).distinct()
        if (values.size > 1) problem("CONFLICTING_CARD", Blocker.CONFLICTING_FACTS)
        hits.forEach { evidence += source.evidence("extract.card.number-role", "CARD", it.groups[1]!!.range) }
        mada.forEach { evidence += source.evidence("extract.card.mada-role", "CARD", it.groups[1]!!.range) }
        return values.singleOrNull()
    }

    fun merchant(): String? {
        val merchants = labels(ExtractionField.MERCHANT).flatMap { label ->
            // An Arabic label may touch a name written in Latin letters (`منSHOP`): the change of script ends the word.
            val touching = if (label.any { it in 'A'..'z' }) "" else "|" + source.phrase(label).pattern.removeSuffix("(?![\\p{L}\\p{N}_])") + "(?=[A-Za-z])"
            KnownExpressions.of("(?m)^ *(?:" + source.phrase(label).pattern + "(?:[ \\t]*:[ \\t]*|[ \\t]+)" + touching + ")([^\\n\\r]+)").findAll(source.text).map { match ->
                val range = match.groups[1]!!.range
                // A masked card/account suffix is a reference, not a merchant name.
                if (source.text.substring(range).trim().matches(KnownExpressions.of("[*x]*[0-9]{4}[*x]*"))) return@map null
                evidence += source.evidence("extract.merchant", "MERCHANT", range)
                source.original(range).trim()
            }.filterNotNull().toList()
        }.distinct()
        if (merchants.size > 1) problem("CONFLICTING_MERCHANT", Blocker.CONFLICTING_FACTS)
        return merchants.singleOrNull()
    }

    /** [ignoreUnbound] is for informational messages, whose dates (reminders, statements) are not transaction times. */
    fun transactionTimes(ignoreUnbound: Boolean = false): List<LocalDateTime> {
        val times = DateGrammar.timestamp.findAll(source.text).mapNotNull { match ->
            val lineStart = source.text.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
            val prefix = source.text.substring(lineStart, match.range.first).trim().removeSuffix(":").trim()
            if (prefix !in TIME_LABELS) {
                if (!ignoreUnbound) problem("UNBOUND_TIME_ROLE", Blocker.VALIDATION_ERROR)
                return@mapNotNull null
            }
            evidence += source.evidence("extract.time", "occurredAtLocal", match.range)
            DateGrammar.time(match.value, receivedOn).also { if (it == null) problem("INVALID_TIME", Blocker.VALIDATION_ERROR) }
        }.distinct().toList()
        if (times.size > 1) problem("CONFLICTING_TIME", Blocker.CONFLICTING_FACTS)
        return times
    }

    private companion object {
        private val PLACE_ROLE = SourceText("ب").text
        private val PLACE = Regex("^[ \\t]*:?[ \\t]*\\p{L}")
        private val MIDDLE_MASK = Regex("([0-9]{3,4})[*x]+([0-9]{3})")
        private val TITLE_CARD = Regex("\\A[ \\n]*شراء +[*x]+([0-9]{4})[*x]* *(?=\\n|$)")
        private val TIME_LABELS = setOf("", "في", "on", "date", "time", "transaction time", "تاريخ العملية", "تاريخ", "التاريخ", "بتاريخ")
    }
}
