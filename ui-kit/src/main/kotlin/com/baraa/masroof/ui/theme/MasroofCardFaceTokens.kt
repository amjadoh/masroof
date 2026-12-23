package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** What the credit card page draws on and under the card face. The face itself is [MasroofGlance.bankFace]. Theme-independent. */
object MasroofCardFace {
    val gold = Color(0xFFE8BB72)
    /** Darkens the used share: a lighter band would take the text under 4.5:1 on the brighter bank colours. */
    val usedShade = Color(0x33000000)
    const val usedEdgeAlpha = 0.4f

    val dotGap = 4.dp
    val monthCell = 10.dp
    val monthBorder = 2.dp
    val compositionBar = 10.dp
    val legendDot = 8.dp
}
