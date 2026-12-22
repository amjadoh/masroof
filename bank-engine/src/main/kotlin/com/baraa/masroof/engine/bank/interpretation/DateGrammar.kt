package com.baraa.masroof.engine.bank.interpretation

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** Explicit source wall clocks only, never receipt time or guessed year/timezone. */
internal object DateGrammar {
    private val dates = listOf("uuuu-MM-dd", "dd/MM/uuuu", "dd-MM-uuuu").map {
        DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT)
    }
    private const val CLOCK = "[0-9]{2}:[0-9]{2}(?::[0-9]{2})?"
    private const val DAY_FIRST = "[0-9]{2}[-/][0-9]{2}[-/][0-9]{4}"
    val timestamp = Regex("(?<![0-9])(?:[0-9]{4}-[0-9]{2}-[0-9]{2}[t ]$CLOCK|$DAY_FIRST +$CLOCK|$CLOCK +$DAY_FIRST)(?![0-9:])")
    fun date(value: String): LocalDate? = dates.firstNotNullOfOrNull { runCatching { LocalDate.parse(value, it) }.getOrNull() }
    private const val NEAR_DAYS = 2L
    private const val FAR_DAYS = 7L
    private val monthFirst = listOf("MM/dd/uuuu", "MM-dd-uuuu").map {
        DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT)
    }

    /**
     * A two-part day/month date as written. Day first is the rule; a bank that writes month first (12-21-2026) is read
     * that way only when day first is impossible, or when both readings are valid and [near] (the day the SMS arrived)
     * is within two days of the month-first one and farther from the day-first one. [near] only chooses between two literal readings; it never supplies a date.
     */
    private fun dayMonth(value: String, near: LocalDate?): LocalDate? {
        val dayFirst = date(value)
        val monthFirstDate = monthFirst.firstNotNullOfOrNull { runCatching { LocalDate.parse(value, it) }.getOrNull() }
        if (dayFirst == null || monthFirstDate == null || dayFirst == monthFirstDate) return dayFirst ?: monthFirstDate
        if (near == null) return dayFirst
        val dayGap = kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(near, dayFirst))
        val monthGap = kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(near, monthFirstDate))
        // Month first only when it lands within two days of arrival and day first does not: an SMS reports today.
        if (monthGap <= NEAR_DAYS && monthGap < dayGap) return monthFirstDate
        // A message that arrived late still reports its own week: a day-first reading more than a week from arrival
        // is refused when the month-first one is inside that week. With both that far, the rule (day first) stands.
        return if (dayGap > FAR_DAYS && monthGap <= FAR_DAYS) monthFirstDate else dayFirst
    }

    fun time(value: String, near: LocalDate? = null): LocalDateTime? = runCatching {
        val parts = value.trim().split(Regex(" +"))
        when {
            value[2] == ':' -> LocalDateTime.of(requireNotNull(dayMonth(parts[1], near)), java.time.LocalTime.parse(parts[0]))
            value[2] in "-/" -> LocalDateTime.of(requireNotNull(dayMonth(parts[0], near)), java.time.LocalTime.parse(parts[1]))
            else -> LocalDateTime.parse(value.replace(' ', 'T').replace('t', 'T'))
        }
    }.getOrNull()
}
