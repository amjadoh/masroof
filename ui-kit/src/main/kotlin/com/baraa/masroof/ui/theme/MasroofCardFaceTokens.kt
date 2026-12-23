package com.baraa.masroof.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Physical-card face used by the credit card companion. The face itself is [MasroofGlance.bankFace], the same colour the card
 * has on the home page, so a card never changes colour when it is opened. The rest is theme-independent.
 */
object MasroofCardFace {
    val gold = Color(0xFFE8BB72)
    val onInk = MasroofGlance.onFace
    val onInkMuted = MasroofGlance.onFaceMuted
    val onInkFaint = Color(0x26FFFFFF)
    /** Darkens the used share: a lighter band would take the text under 4.5:1 on the brighter bank colours. */
    val usedEdge = Color(0x66FFFFFF)
    val usedShade = Color(0x33000000)

    const val aspectRatio = 1.586f
    val corner = 22.dp
    val padding = 20.dp
    val chipWidth = 34.dp
    val chipHeight = 26.dp
    val dot = 7.dp
    val dotGap = 4.dp
    val monthCell = 10.dp
    val monthBorder = 2.dp
    val compositionBar = 10.dp
    val legendDot = 8.dp
}
