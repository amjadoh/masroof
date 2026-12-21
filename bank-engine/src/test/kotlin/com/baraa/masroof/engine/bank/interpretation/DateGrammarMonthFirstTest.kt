package com.baraa.masroof.engine.bank.interpretation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** A bank switched to month-first dates (12-21-2026); day-first stays the rule. Invented dates. */
class DateGrammarMonthFirstTest {
    @Test fun dayFirstIsUnchanged() {
        assertEquals(LocalDateTime.of(2026, 11, 28, 13, 15), DateGrammar.time("28-11-2026 13:15", LocalDate.of(2026, 11, 28)))
        assertEquals(LocalDateTime.of(2026, 11, 28, 13, 15), DateGrammar.time("28-11-2026 13:15"))
    }

    @Test fun monthFirstIsReadWhenDayFirstIsImpossible() {
        assertEquals(LocalDateTime.of(2026, 12, 21, 17, 55), DateGrammar.time("12-21-2026 17:55"))
        assertEquals(LocalDateTime.of(2026, 12, 13, 17, 51), DateGrammar.time("17:51 12-13-2026"))
    }

    @Test fun bothValidTheArrivalDayChoosesAndWithoutItDayFirstWins() {
        assertEquals(LocalDate.of(2026, 12, 5), DateGrammar.time("12-05-2026 10:00", LocalDate.of(2026, 12, 5))?.toLocalDate())
        assertEquals(LocalDate.of(2026, 5, 12), DateGrammar.time("12-05-2026 10:00", LocalDate.of(2026, 5, 12))?.toLocalDate())
        assertEquals(LocalDate.of(2026, 5, 12), DateGrammar.time("12-05-2026 10:00")?.toLocalDate())
    }

    @Test fun impossibleEitherWayStaysInvalid() {
        assertNull(DateGrammar.time("13-13-2026 10:00", LocalDate.of(2026, 12, 5)))
    }
}
