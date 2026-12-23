package com.baraa.masroof.ui.glance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.baraa.masroof.ui.theme.MasroofGlance

/** The word "noon" in the heavy round letters of the card's plastic. Drawn, so the font size of the phone never makes it crowd the row. */
@Composable
internal fun GlanceNoonWord(ink: Color, modifier: Modifier = Modifier) {
    val word = remember { noonPath() }
    Canvas(modifier.width(MasroofGlance.noonWidth).aspectRatio(WORD_WIDTH / LETTER_HEIGHT).semantics { contentDescription = "Noon" }) {
        scale(size.width / WORD_WIDTH, pivot = Offset.Zero) { drawPath(word, ink) }
    }
}

// Measured on a picture of the card, in its own units.
private const val LETTER_HEIGHT = 310f
private const val N_WIDTH = 265f
private const val O_WIDTH = 295f
private const val STEM = 73f
private const val GAP = 15f
private const val WORD_WIDTH = N_WIDTH * 2 + O_WIDTH * 2 + GAP * 3

private fun noonPath() = Path().apply {
    fillType = PathFillType.EvenOdd
    n(0f)
    o(N_WIDTH + GAP)
    o(N_WIDTH + O_WIDTH + GAP * 2)
    n(N_WIDTH + O_WIDTH * 2 + GAP * 3)
}

private fun Path.o(x: Float) {
    addOval(Rect(x, 0f, x + O_WIDTH, LETTER_HEIGHT))
    addOval(Rect(x + STEM, STEM, x + O_WIDTH - STEM, LETTER_HEIGHT - STEM))
}

private fun Path.n(x: Float) {
    val leg = N_WIDTH - STEM
    moveTo(x, 7f)
    lineTo(x + 51f, 7f)
    lineTo(x + 58f, 30f)
    cubicTo(x + 82f, 10f, x + 108f, 0f, x + 142f, 0f)
    cubicTo(x + 217f, 0f, x + N_WIDTH, 50f, x + N_WIDTH, 130f)
    lineTo(x + N_WIDTH, LETTER_HEIGHT)
    lineTo(x + leg, LETTER_HEIGHT)
    lineTo(x + leg, 137f)
    cubicTo(x + leg, 96f, x + 170f, STEM, x + 133f, STEM)
    cubicTo(x + 96f, STEM, x + STEM, 98f, x + STEM, 137f)
    lineTo(x + STEM, LETTER_HEIGHT)
    lineTo(x, LETTER_HEIGHT)
    close()
}
