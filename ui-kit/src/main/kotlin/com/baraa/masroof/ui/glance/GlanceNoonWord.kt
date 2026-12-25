package com.baraa.masroof.ui.glance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.baraa.masroof.ui.theme.MasroofGlance

/** The word "noon" in the heavy round letters of the card's plastic. Drawn, so the font size of the phone never makes it crowd the row. */
@Composable
internal fun GlanceNoonWord(ink: Color, modifier: Modifier = Modifier) {
    val word = remember { noonPath() }
    Canvas(modifier.widthIn(max = MasroofGlance.noonWidth).fillMaxWidth().aspectRatio(WORD_WIDTH / LETTER_HEIGHT).semantics { contentDescription = "Noon" }) {
        scale(size.width / WORD_WIDTH, pivot = Offset.Zero) { drawPath(word, ink) }
    }
}

private const val WORD_WIDTH = 1171f
private const val LETTER_HEIGHT = 308f

// Drawn after a picture of the card, in units of its own.
private fun noonPath() = PathParser().parsePathString(
    "M0 7H57L64 30C88 10 118 0 150 0C219 0 268 49 268 122V302H195V137C195 96 174 73 138 73C99 73 74 99 74 139V302H0Z" +
    "M430 0C513 0 578 66 578 154C578 241 513 308 430 308C347 308 282 241 282 154C282 66 347 0 430 0ZM430 73C388 73 357 107 357 154C357 201 388 235 430 235C472 235 503 201 503 154C503 107 472 73 430 73Z" +
    "M741 0C824 0 889 66 889 154C889 241 824 308 741 308C658 308 593 241 593 154C593 66 658 0 741 0ZM741 73C699 73 668 107 668 154C668 201 699 235 741 235C783 235 814 201 814 154C814 107 783 73 741 73Z" +
    "M903 7H960L967 30C991 10 1021 0 1053 0C1122 0 1171 49 1171 122V302H1098V137C1098 96 1077 73 1041 73C1002 73 977 99 977 139V302H903Z",
).toPath().apply { fillType = PathFillType.EvenOdd }
