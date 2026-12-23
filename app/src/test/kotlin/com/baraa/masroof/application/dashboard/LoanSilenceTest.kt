package com.baraa.masroof.application.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset

/** When a financing whose messages stopped is no longer a running commitment. Invented dates. */
class LoanSilenceTest {
    private fun at(day: String) = LocalDate.parse(day).atStartOfDay().toInstant(ZoneOffset.UTC)

    private fun silent(vararg paid: String, today: String, left: String? = null, stillPaid: Boolean = false): String? {
        val life = LoanLife().apply { moments += paid.map { LoanMoment(at(it), paid = BigDecimal("400")) }; this.left = left?.let(::BigDecimal) }
        return LoanSilence.since(life, LocalDate.parse(today), { stillPaid }) { it.atZone(ZoneOffset.UTC).toLocalDate() }?.atZone(ZoneOffset.UTC)?.toLocalDate()?.toString()
    }

    @Test fun oneThatWroteOftenAndStoppedForMonthsIsSilentSinceItsLastWord() {
        assertEquals("2025-05-12", silent("2025-01-10", "2025-03-11", "2025-04-10", "2025-05-12", today = "2025-10-20"))
        assertEquals("three months are not enough", null, silent("2024-05-05", "2024-06-05", "2024-07-05", "2024-08-05", "2024-09-22", today = "2024-12-22"))
    }

    @Test fun aRunningLoanIsNeverTakenForSilent() {
        // Its bank states what is left, so its quiet months are messages that did not come.
        assertEquals(null, silent("2024-01-05", "2024-02-05", "2024-03-05", "2024-04-05", today = "2024-12-22", left = "9000"))
        // It was quiet as long as this before.
        assertEquals(null, silent("2023-06-11", "2023-12-11", "2024-01-11", "2024-02-05", "2024-07-30", today = "2024-12-22"))
        // Heard of twice: nothing says it writes every month.
        assertEquals(null, silent("2024-01-05", "2024-02-05", today = "2024-12-22"))
        // Its messages changed and no longer read, but the statement still shows its installments.
        assertEquals(null, silent("2025-01-10", "2025-03-11", "2025-04-10", "2025-05-12", today = "2025-10-20", stillPaid = true))
    }
}
