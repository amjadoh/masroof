package com.baraa.masroof.ui.glance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlanceSpacingTest {
    private fun due(share: Float, tone: GlanceTone = GlanceTone.Calm, confirmed: Boolean = true) =
        GlanceDue("$share$tone", "1", "", "", "", "", confirmed, "", tone, position = share)

    /** Regression: dots of neighbouring days were drawn over each other. */
    @Test fun dotsNeverTouchAndStayOnTheRuler() {
        for (days in listOf(listOf(0, 3, 4, 4, 5, 6, 10, 11, 14, 19, 23, 25, 28, 30), listOf(28, 29, 30), listOf(0, 1, 2), (0..30).toList(), listOf(7), emptyList())) {
            for (apart in listOf(0.02f, 0.055f, 0.2f)) {
                val dots = spreadMarks(rulerMarks(days.map { due(it / 30f) }), apart).map { it.share }
                assertEquals(dots.sorted(), dots)
                assertTrue("$days $apart $dots", dots.zipWithNext().all { (a, b) -> b - a >= apart - 0.0001f })
                assertTrue("$dots", dots.all { it in 0f..1f })
                if (days.isNotEmpty()) assertTrue(dots.isNotEmpty())
            }
        }
    }

    @Test fun dotsWithRoomDoNotMoveAndOneDayIsOneDotAsLoudAsItsLoudest() {
        assertEquals(listOf(0f, 0.5f, 1f), spreadMarks(rulerMarks(listOf(due(0f), due(0.5f), due(1f))), 0.05f).map { it.share })
        val sameDay = rulerMarks(listOf(due(0.1f), due(0.1f, GlanceTone.Late, confirmed = false))).single()
        assertEquals(GlanceTone.Late, sameDay.tone)
        assertEquals(false, sameDay.confirmed)
    }

    @Test fun aStripRestsOnAStartOrAtItsEnd() {
        val starts = intArrayOf(0, 500, 1000, 1500)
        assertEquals(500, stripRest(420, 1200, starts, 0f))
        assertEquals(500, stripRest(20, 1200, starts, 900f))
        assertEquals(0, stripRest(480, 1200, starts, -900f))
        assertEquals(1200, stripRest(1150, 1200, starts, 0f))
        assertEquals(0, stripRest(0, 0, starts, 0f))
    }
}
